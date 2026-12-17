<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import * as echarts from 'echarts/core'
import { BarChart, LineChart, PieChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import {
  getAnalyticsDefectsApi,
  getAnalyticsHeatmapApi,
  getAnalyticsOverviewApi,
  getAnalyticsTrendApi,
  getOrchestratorHealthApi
} from '@/api/admin'
import { ApiError } from '@/api/http'
import { formatScore } from '@/utils/format'
import { useAdminRegions } from '@/utils/regions'
import { useTheme } from '@/utils/theme'
import type {
  AnalyticsOverview,
  DailyTrendItem,
  DefectDistributionItem,
  DistrictHeatmapItem,
  OrchestratorHealthResponse
} from '@/types/api'

echarts.use([BarChart, LineChart, PieChart, GridComponent, LegendComponent, TooltipComponent, CanvasRenderer])

const { theme } = useTheme()
const days = ref(30)
const { regionTree, ensureLoaded, formatDistrictShort } = useAdminRegions()
const loading = ref(false)
const overview = ref<AnalyticsOverview | null>(null)
const defects = ref<DefectDistributionItem[]>([])
const heatmap = ref<DistrictHeatmapItem[]>([])
const trend = ref<DailyTrendItem[]>([])
const health = ref<OrchestratorHealthResponse | null>(null)

const trendChartEl = ref<HTMLDivElement | null>(null)
const tierChartEl = ref<HTMLDivElement | null>(null)
const defectChartEl = ref<HTMLDivElement | null>(null)
const heatmapChartEl = ref<HTMLDivElement | null>(null)

const charts: echarts.ECharts[] = []
let loadSeq = 0
let isUnmounted = false
let resizeTimer: number | null = null

const tierTotal = computed(() => {
  if (!overview.value) {
    return 0
  }
  return (
    overview.value.highPriorityCount +
    overview.value.minorDefectCount +
    overview.value.proposedRejectCount
  )
})

const tierBreakdown = computed(() => {
  const ov = overview.value
  const sum = tierTotal.value
  const pct = (val: number) => (sum > 0 ? `${Math.round((val / sum) * 100)}%` : '0%')
  return [
    { key: 'high', label: '高优复核', count: ov?.highPriorityCount ?? 0, pct: pct(ov?.highPriorityCount ?? 0), dotClass: 'bg-success' },
    { key: 'minor', label: '瑕疵重点核验', count: ov?.minorDefectCount ?? 0, pct: pct(ov?.minorDefectCount ?? 0), dotClass: 'bg-warning' },
    { key: 'reject', label: '建议退回', count: ov?.proposedRejectCount ?? 0, pct: pct(ov?.proposedRejectCount ?? 0), dotClass: 'bg-destructive' }
  ]
})

function getChartPalette() {
  const isLight = theme.value === 'light'
  if (isLight) {
    return {
      ink: '#18181b',
      muted: '#71717a',
      split: 'rgba(24, 24, 27, 0.07)',
      axis: 'rgba(24, 24, 27, 0.1)',
      track: 'rgba(24, 24, 27, 0.045)',
      neutralBar: 'rgba(24, 24, 27, 0.14)',
      primary: '#2563eb',
      primaryFadeTop: 'rgba(37, 99, 235, 0.18)',
      primaryFadeBottom: 'rgba(37, 99, 235, 0.0)',
      success: '#10b981',
      successFadeTop: 'rgba(16, 185, 129, 0.12)',
      successFadeBottom: 'rgba(16, 185, 129, 0.0)',
      warning: '#d97706',
      destructive: '#e11d48',
      cardBg: '#ffffff',
      tooltipBg: 'rgba(255, 255, 255, 0.96)',
      tooltipBorder: '#e4e4e7',
      pillBg: '#ffffff',
      pillBorder: '#e4c890',
      pillText: '#92400e',
      pointer: 'rgba(24, 24, 27, 0.18)'
    }
  }
  return {
    ink: '#f4f4f6',
    muted: '#9b9ba6',
    split: 'rgba(255, 255, 255, 0.055)',
    axis: 'rgba(255, 255, 255, 0.09)',
    track: 'rgba(255, 255, 255, 0.035)',
    neutralBar: 'rgba(255, 255, 255, 0.11)',
    primary: '#6ca4ee',
    primaryFadeTop: 'rgba(108, 164, 238, 0.24)',
    primaryFadeBottom: 'rgba(108, 164, 238, 0.0)',
    success: '#45d19e',
    successFadeTop: 'rgba(69, 209, 158, 0.16)',
    successFadeBottom: 'rgba(69, 209, 158, 0.0)',
    warning: '#e5b557',
    destructive: '#e86f68',
    cardBg: '#131317',
    tooltipBg: 'rgba(22, 22, 27, 0.96)',
    tooltipBorder: 'rgba(255, 255, 255, 0.12)',
    pillBg: '#191920',
    pillBorder: 'rgba(229, 181, 87, 0.45)',
    pillText: '#f3ca75',
    pointer: 'rgba(255, 255, 255, 0.2)'
  }
}

function prefersReducedMotion(): boolean {
  if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') {
    return false
  }
  return window.matchMedia('(prefers-reduced-motion: reduce)').matches
}

function disposeCharts() {
  while (charts.length > 0) {
    charts.pop()?.dispose()
  }
}

function getOrCreateChart(el: HTMLDivElement | null): echarts.ECharts | null {
  if (!el) {
    return null
  }
  const existing = echarts.getInstanceByDom(el)
  if (existing) {
    return existing
  }
  const instance = echarts.init(el)
  charts.push(instance)
  return instance
}

const DEFAULT_CHART_FONT_FAMILY =
  '"TeX Gyre Termes", "TeXGyreTermes", "Noto Serif CJK SC", "Noto Serif SC", "Source Han Serif SC", "Source Han Serif CN", "Songti SC", "STSong", "SimSun", serif'

function getChartFontFamily(): string {
  if (typeof window === 'undefined' || typeof document === 'undefined') {
    return DEFAULT_CHART_FONT_FAMILY
  }
  const value = window.getComputedStyle(document.documentElement).getPropertyValue('--font-sans').trim()
  return value || DEFAULT_CHART_FONT_FAMILY
}

function renderCharts() {
  const enableAnim = !prefersReducedMotion()
  const p = getChartPalette()
  const chartFont = getChartFontFamily()
  const baseTooltip = {
    backgroundColor: p.tooltipBg,
    borderColor: p.tooltipBorder,
    borderWidth: 1,
    padding: [9, 12],
    textStyle: { color: p.ink, fontSize: 12, fontFamily: chartFont },
    extraCssText: 'box-shadow: 0 4px 8px rgba(0, 0, 0, 0.28); border-radius: 8px;'
  }
  const baseLegend = {
    top: 0,
    right: 0,
    itemWidth: 8,
    itemHeight: 8,
    itemGap: 14,
    icon: 'circle',
    textStyle: { color: p.muted, fontSize: 11, fontFamily: chartFont }
  }

  const trendChart = getOrCreateChart(trendChartEl.value)
  if (trendChart) {
    const sparse = trend.value.length <= 3
    trendChart.setOption({
      textStyle: { fontFamily: chartFont },
      animation: enableAnim,
      animationDuration: 320,
      animationEasing: 'cubicOut',
      tooltip: {
        ...baseTooltip,
        trigger: 'axis',
        axisPointer: { type: 'line', lineStyle: { color: p.pointer, width: 1, type: 'dashed' } }
      },
      legend: { ...baseLegend, data: ['上报量', '入队量', '已终审', '采信通过'] },
      grid: { top: 36, left: 36, right: 14, bottom: 28 },
      xAxis: {
        type: 'category',
        data: trend.value.map((t) => t.date),
        axisLine: { lineStyle: { color: p.axis } },
        axisTick: { show: false },
        axisLabel: { color: p.muted, fontSize: 11, margin: 12 }
      },
      yAxis: {
        type: 'value',
        minInterval: 1,
        axisLabel: { color: p.muted, fontSize: 11 },
        splitLine: { lineStyle: { color: p.split } }
      },
      series: [
        {
          name: '上报量',
          type: 'bar',
          barMaxWidth: 26,
          data: trend.value.map((t) => t.uploadedCount),
          itemStyle: { color: p.neutralBar, borderRadius: [5, 5, 0, 0] }
        },
        {
          name: '入队量',
          type: 'line',
          smooth: 0.35,
          showSymbol: sparse,
          symbol: 'circle',
          symbolSize: 5,
          lineStyle: { width: 2, color: p.primary },
          itemStyle: { color: p.primary },
          areaStyle: {
            color: {
              type: 'linear',
              x: 0,
              y: 0,
              x2: 0,
              y2: 1,
              colorStops: [
                { offset: 0, color: p.primaryFadeTop },
                { offset: 1, color: p.primaryFadeBottom }
              ]
            }
          },
          data: trend.value.map((t) => t.queuedCount)
        },
        {
          name: '已终审',
          type: 'line',
          smooth: 0.35,
          showSymbol: sparse,
          symbol: 'circle',
          symbolSize: 5,
          lineStyle: { width: 1.75, color: p.warning },
          itemStyle: { color: p.warning },
          data: trend.value.map((t) => t.signedCount)
        },
        {
          name: '采信通过',
          type: 'line',
          smooth: 0.35,
          showSymbol: sparse,
          symbol: 'circle',
          symbolSize: 5,
          lineStyle: { width: 2, color: p.success },
          itemStyle: { color: p.success },
          areaStyle: {
            color: {
              type: 'linear',
              x: 0,
              y: 0,
              x2: 0,
              y2: 1,
              colorStops: [
                { offset: 0, color: p.successFadeTop },
                { offset: 1, color: p.successFadeBottom }
              ]
            }
          },
          data: trend.value.map((t) => t.adoptedCount)
        }
      ]
    }, { notMerge: true })
  }

  const tierChart = getOrCreateChart(tierChartEl.value)
  if (tierChart && overview.value) {
    tierChart.setOption({
      textStyle: { fontFamily: chartFont },
      animation: enableAnim,
      animationDuration: 320,
      animationEasing: 'cubicOut',
      tooltip: { ...baseTooltip, trigger: 'item', formatter: '{b}：{c} 件 ({d}%)' },
      series: [
        {
          name: '队列分级',
          type: 'pie',
          radius: ['69%', '85%'],
          center: ['50%', '50%'],
          padAngle: 3,
          itemStyle: { borderRadius: 4, borderColor: p.cardBg, borderWidth: 1 },
          label: { show: false },
          labelLine: { show: false },
          emphasis: { scale: true, scaleSize: 3 },
          data: [
            { value: overview.value.highPriorityCount, name: '高优复核', itemStyle: { color: p.success } },
            { value: overview.value.minorDefectCount, name: '瑕疵重点核验', itemStyle: { color: p.warning } },
            { value: overview.value.proposedRejectCount, name: '建议退回', itemStyle: { color: p.destructive } }
          ]
        }
      ]
    }, { notMerge: true })
  }

  const defectChart = getOrCreateChart(defectChartEl.value)
  if (defectChart) {
    const topDefects = defects.value.slice(0, 8)
    defectChart.setOption({
      textStyle: { fontFamily: chartFont },
      animation: enableAnim,
      animationDuration: 320,
      animationEasing: 'cubicOut',
      tooltip: { ...baseTooltip, trigger: 'axis', axisPointer: { type: 'none' } },
      grid: { top: 8, left: 112, right: 34, bottom: 20 },
      xAxis: {
        type: 'value',
        minInterval: 1,
        axisLabel: { color: p.muted, fontSize: 11 },
        splitLine: { lineStyle: { color: p.split } }
      },
      yAxis: {
        type: 'category',
        inverse: true,
        axisLine: { show: false },
        axisTick: { show: false },
        axisLabel: { color: p.ink, fontSize: 12, width: 100, overflow: 'truncate' },
        data: topDefects.map((d) => d.defectName)
      },
      series: [
        {
          name: '命中次数',
          type: 'bar',
          barMaxWidth: 12,
          showBackground: true,
          backgroundStyle: { color: p.track, borderRadius: 999 },
          label: { show: true, position: 'right', distance: 8, color: p.muted, fontSize: 11 },
          data: topDefects.map((d) => ({
            value: d.count,
            itemStyle: {
              borderRadius: 999,
              color:
                d.severity === 'HARD'
                  ? p.destructive
                  : d.severity === 'RISK'
                    ? p.warning
                    : p.primary
            }
          }))
        }
      ]
    }, { notMerge: true })
  }

  const heatmapChart = getOrCreateChart(heatmapChartEl.value)
  if (heatmapChart) {
    const singleDistrict = heatmap.value.length === 1
    heatmapChart.setOption({
      textStyle: { fontFamily: chartFont },
      animation: enableAnim,
      animationDuration: 320,
      animationEasing: 'cubicOut',
      tooltip: {
        ...baseTooltip,
        trigger: 'axis',
        axisPointer: { type: 'shadow', shadowStyle: { color: p.track } }
      },
      legend: { ...baseLegend, data: ['证据包总数', '高优案件数', '平均复核分'] },
      grid: { top: 38, left: 36, right: 38, bottom: 28 },
      xAxis: {
        type: 'category',
        data: heatmap.value.map((h) => formatDistrictShort(h.districtCode)),
        axisLine: { lineStyle: { color: p.axis } },
        axisTick: { show: false },
        axisLabel: { color: p.muted, fontSize: 11, margin: 12 }
      },
      yAxis: [
        {
          type: 'value',
          minInterval: 1,
          axisLabel: { color: p.muted, fontSize: 11 },
          splitLine: { lineStyle: { color: p.split } }
        },
        {
          type: 'value',
          min: 0,
          max: 100,
          axisLabel: { color: p.muted, fontSize: 11, formatter: '{value}' },
          splitLine: { show: false }
        }
      ],
      series: [
        {
          name: '证据包总数',
          type: 'bar',
          barMaxWidth: 22,
          barGap: '24%',
          data: heatmap.value.map((h) => h.packageCount),
          itemStyle: { color: p.primary, borderRadius: [5, 5, 0, 0] }
        },
        {
          name: '高优案件数',
          type: 'bar',
          barMaxWidth: 22,
          data: heatmap.value.map((h) => h.highPriorityCount),
          itemStyle: { color: p.success, borderRadius: [5, 5, 0, 0] }
        },
        {
          name: '平均复核分',
          type: 'line',
          yAxisIndex: 1,
          symbol: 'circle',
          symbolSize: singleDistrict ? 7 : 5,
          lineStyle: { width: 2, color: p.warning },
          label: {
            show: singleDistrict,
            position: 'top',
            distance: 10,
            color: p.pillText,
            backgroundColor: p.pillBg,
            borderColor: p.pillBorder,
            borderWidth: 1,
            borderRadius: 6,
            padding: [3, 7],
            fontSize: 11,
            fontWeight: 600,
            formatter: '{c} 分'
          },
          data: heatmap.value.map((h) => Number((h.avgScore ?? 0).toFixed(2))),
          itemStyle: { color: p.warning }
        }
      ]
    }, { notMerge: true })
  }
}

async function fetchDashboard() {
  const seq = ++loadSeq
  loading.value = true
  try {
    const trendDays = Math.min(days.value, 90)
    const [ov, df, hm, tr, hl] = await Promise.all([
      getAnalyticsOverviewApi(days.value),
      getAnalyticsDefectsApi(days.value),
      getAnalyticsHeatmapApi(days.value),
      getAnalyticsTrendApi(trendDays),
      getOrchestratorHealthApi().catch(() => null)
    ])
    if (seq !== loadSeq || isUnmounted) {
      return
    }
    overview.value = ov
    defects.value = df
    heatmap.value = hm
    trend.value = tr
    health.value = hl
    await nextTick()
    if (seq !== loadSeq || isUnmounted) {
      return
    }
    renderCharts()
  } catch (err) {
    if (seq !== loadSeq || isUnmounted) {
      return
    }
    ElMessage.error(err instanceof ApiError ? err.message : '加载看板统计数据失败')
  } finally {
    if (seq === loadSeq) {
      loading.value = false
    }
  }
}

function handleResize() {
  if (resizeTimer != null) {
    window.clearTimeout(resizeTimer)
  }
  resizeTimer = window.setTimeout(() => {
    resizeTimer = null
    for (const chart of charts) {
      chart.resize()
    }
  }, 150)
}

watch(
  () => regionTree.value.length,
  () => {
    if (heatmap.value.length > 0 && !isUnmounted) {
      renderCharts()
    }
  }
)

watch(theme, () => {
  if (!isUnmounted && overview.value) {
    renderCharts()
  }
})

onMounted(() => {
  void ensureLoaded()
  void fetchDashboard()
  window.addEventListener('resize', handleResize)
})

onUnmounted(() => {
  isUnmounted = true
  loadSeq += 1
  if (resizeTimer != null) {
    window.clearTimeout(resizeTimer)
    resizeTimer = null
  }
  window.removeEventListener('resize', handleResize)
  disposeCharts()
})
</script>

<template>
  <div v-loading="loading" class="flex flex-col gap-6">
    <div class="flex flex-wrap items-end justify-between gap-4">
      <div class="flex flex-col gap-2 min-w-0">
        <h2 class="ui-page-title">效能与瑕疵总览</h2>
        <div v-if="health" class="flex flex-wrap items-center gap-x-4 gap-y-1 text-xs font-mono text-muted-foreground">
          <span class="inline-flex items-center gap-1.5">
            <span class="ui-status-dot" :class="health.backendStatus === 'UP' ? 'bg-success' : 'bg-destructive'" aria-hidden="true" />
            Backend: {{ health.backendStatus }}
          </span>
          <span class="inline-flex items-center gap-1.5">
            <span class="ui-status-dot" :class="health.databaseStatus === 'UP' ? 'bg-success' : 'bg-destructive'" aria-hidden="true" />
            MySQL: {{ health.databaseStatus }}
          </span>
          <span class="inline-flex items-center gap-1.5">
            <span class="ui-status-dot" :class="health.redisStatus === 'UP' ? 'bg-success' : 'bg-warning'" aria-hidden="true" />
            Valkey: {{ health.redisStatus }}
          </span>
          <span class="inline-flex items-center gap-1.5">
            <span class="ui-status-dot" :class="health.aiServiceStatus === 'UP' ? 'bg-success' : 'bg-warning'" aria-hidden="true" />
            AI ({{ health.detectorEngine }}/{{ health.ocrEngine }}): {{ health.aiServiceStatus }}
          </span>
        </div>
        <p v-else class="ui-page-subtitle">实时聚合预审流水线吞吐、队列分级与高频瑕疵分布</p>
      </div>

      <div class="flex items-center gap-2 shrink-0">
        <el-radio-group v-model="days" size="small" @change="fetchDashboard">
          <el-radio-button :value="7">近 7 天</el-radio-button>
          <el-radio-button :value="14">近 14 天</el-radio-button>
          <el-radio-button :value="30">近 30 天</el-radio-button>
          <el-radio-button :value="90">近 90 天</el-radio-button>
        </el-radio-group>
        <el-button size="small" @click="fetchDashboard">刷新</el-button>
      </div>
    </div>

    <div
      v-if="overview"
      data-testid="admin-kpi-grid"
      class="grid grid-cols-2 md:grid-cols-3 xl:grid-cols-6 gap-px bg-border-subtle border border-border rounded-xl overflow-hidden ui-tabular"
    >
      <div class="bg-card px-5 py-4 flex flex-col justify-between gap-2">
        <span class="text-xs text-muted-foreground">证据包总量</span>
        <span class="text-[28px] font-semibold text-foreground leading-none tracking-[-0.03em]">
          {{ overview.totalPackages }}
        </span>
        <span class="text-[11px] text-muted-foreground">
          查重 {{ overview.duplicateCount }} · 异常 {{ overview.failedCount }}
        </span>
      </div>
      <div class="bg-card px-5 py-4 flex flex-col justify-between gap-2">
        <span class="text-xs text-muted-foreground inline-flex items-center gap-1.5">
          <span class="ui-status-dot bg-signal" aria-hidden="true" />
          待审 / 复核中
        </span>
        <span class="text-[28px] font-semibold text-foreground leading-none tracking-[-0.03em]">
          {{ overview.queuedCount }}<span class="text-muted-foreground font-normal mx-1">/</span>{{ overview.reviewingCount }}
        </span>
        <span class="text-[11px] text-muted-foreground">三级队列实时积压</span>
      </div>
      <div class="bg-card px-5 py-4 flex flex-col justify-between gap-2">
        <span class="text-xs text-muted-foreground inline-flex items-center gap-1.5">
          <span class="ui-status-dot bg-success" aria-hidden="true" />
          人工终审签发
        </span>
        <span class="text-[28px] font-semibold text-foreground leading-none tracking-[-0.03em]">
          {{ overview.signedCount }}
        </span>
        <span class="text-[11px] text-muted-foreground">
          采信 {{ overview.adoptedCount }} · 退回 {{ overview.returnedCount }} · 拒 {{ overview.rejectedCount }}
        </span>
      </div>
      <div class="bg-card px-5 py-4 flex flex-col justify-between gap-2">
        <span class="text-xs text-muted-foreground">人工采信率</span>
        <span class="text-[28px] font-semibold text-foreground leading-none tracking-[-0.03em]">
          {{ overview.adoptRate != null ? `${formatScore(overview.adoptRate)}%` : '-' }}
        </span>
        <span class="text-[11px] text-muted-foreground">已人工终审案件</span>
      </div>
      <div class="bg-card px-5 py-4 flex flex-col justify-between gap-2">
        <span class="text-xs text-muted-foreground">平均复核价值分</span>
        <span class="text-[28px] font-semibold text-foreground leading-none tracking-[-0.03em]">
          {{ formatScore(overview.avgReviewValueScore) }}
        </span>
        <span class="text-[11px] text-muted-foreground">四维加权综合均值</span>
      </div>
      <div class="bg-card px-5 py-4 flex flex-col justify-between gap-2">
        <span class="text-xs text-muted-foreground inline-flex items-center gap-1.5">
          <span class="ui-status-dot" :class="overview.aiDegradedCount > 0 ? 'bg-warning' : 'bg-muted-foreground/45'" aria-hidden="true" />
          AI 视觉降级件
        </span>
        <span class="text-[28px] font-semibold text-foreground leading-none tracking-[-0.03em]">
          {{ overview.aiDegradedCount }}
        </span>
        <span class="text-[11px] text-muted-foreground">兜底安全入队统计</span>
      </div>
    </div>

    <div class="grid grid-cols-1 lg:grid-cols-12 gap-4">
      <section class="lg:col-span-8 ui-surface rounded-xl p-5 flex flex-col gap-3">
        <div class="flex items-start justify-between gap-2">
          <div>
            <h3 class="text-sm font-medium text-foreground">每日上报、入队与终审趋势</h3>
            <p class="text-xs text-muted-foreground mt-0.5 ui-tabular">统计窗口：近 {{ Math.min(days, 90) }} 天流水线吞吐</p>
          </div>
        </div>
        <div ref="trendChartEl" data-testid="chart-trend" class="h-72 w-full" />
      </section>

      <section class="lg:col-span-4 ui-surface rounded-xl p-5 flex flex-col justify-between gap-3">
        <div>
          <h3 class="text-sm font-medium text-foreground">三级优先级队列分布</h3>
          <p class="text-xs text-muted-foreground mt-0.5">按复核价值与瑕疵严重度自动分流</p>
        </div>

        <div class="relative h-48 w-full my-auto">
          <div ref="tierChartEl" data-testid="chart-tier" class="size-full" />
          <div
            v-if="overview"
            aria-hidden="true"
            class="pointer-events-none absolute inset-0 flex flex-col items-center justify-center"
          >
            <span class="text-[26px] font-semibold text-foreground leading-none tracking-[-0.03em] ui-tabular">
              {{ tierTotal }}
            </span>
            <span class="text-[11px] text-muted-foreground mt-1">入队总计</span>
          </div>
        </div>

        <div class="flex flex-col gap-2 pt-2 border-t border-border-subtle text-xs ui-tabular">
          <div v-for="row in tierBreakdown" :key="row.key" class="flex items-center justify-between gap-2">
            <span class="inline-flex items-center gap-2 text-secondary-foreground">
              <span class="ui-status-dot" :class="row.dotClass" aria-hidden="true" />
              {{ row.label }}
            </span>
            <span class="flex items-center gap-2.5">
              <span class="font-medium text-foreground">{{ row.count }} 件</span>
              <span class="text-muted-foreground w-9 text-right font-mono">{{ row.pct }}</span>
            </span>
          </div>
        </div>
      </section>

      <section class="lg:col-span-6 ui-surface rounded-xl p-5 flex flex-col gap-3">
        <div class="flex items-start justify-between gap-2">
          <div>
            <h3 class="text-sm font-medium text-foreground">高频瑕疵类型分布 (Top 8)</h3>
            <p class="text-xs text-muted-foreground mt-0.5">珊瑚红为硬性瑕疵 · 琥珀黄为风险预警 · 钢蓝为一般瑕疵</p>
          </div>
        </div>
        <div ref="defectChartEl" data-testid="chart-defects" class="h-60 w-full" />
      </section>

      <section class="lg:col-span-6 ui-surface rounded-xl p-5 flex flex-col gap-3">
        <div class="flex items-start justify-between gap-2">
          <div>
            <h3 class="text-sm font-medium text-foreground">行政区划上报密度与复核均分</h3>
            <p class="text-xs text-muted-foreground mt-0.5">左轴案件数 · 右轴四维复核均分（0–100）</p>
          </div>
        </div>
        <div ref="heatmapChartEl" data-testid="chart-heatmap" class="h-60 w-full" />
      </section>
    </div>
  </div>
</template>
