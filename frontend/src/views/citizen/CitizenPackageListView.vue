<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { listCitizenPackagesApi } from '@/api/citizen'
import { ApiError } from '@/api/http'
import type { CitizenPackageSummary, PackageStatus } from '@/types/api'
import { formatDateTime, getStatusMeta } from '@/utils/format'

const router = useRouter()
const loading = ref(false)
const records = ref<CitizenPackageSummary[]>([])
const total = ref(0)

const query = reactive({
  page: 1,
  size: 10,
  status: '' as PackageStatus | '',
  reportedPlate: ''
})

const statusOptions: { value: PackageStatus; label: string }[] = [
  { value: 'UPLOADED', label: '已上传' },
  { value: 'METADATA_PARSED', label: '元数据已解析' },
  { value: 'RULE_CHECKED', label: '规则校验完成' },
  { value: 'PREAUDIT_COMPLETED', label: '预审已完成' },
  { value: 'QUEUED', label: '待人工复核' },
  { value: 'REVIEWING', label: '民警复核中' },
  { value: 'ADOPTED', label: '已采信通过' },
  { value: 'RETURNED_FOR_CORRECTION', label: '已退回补正' },
  { value: 'REJECTED', label: '不予采纳' },
  { value: 'DUPLICATE_BLOCKED', label: '重复拦截' },
  { value: 'PREAUDIT_FAILED', label: '预审异常' }
]

const statusLegend: {
  value: PackageStatus
  label: string
  dotClass: string
  bgVar: string
  borderVar: string
}[] = [
  {
    value: 'ADOPTED',
    label: '已采信',
    dotClass: 'bg-success',
    bgVar: 'var(--row-success-bg)',
    borderVar: 'var(--row-success-border)'
  },
  {
    value: 'QUEUED',
    label: '待复核',
    dotClass: 'bg-signal',
    bgVar: 'var(--row-signal-bg)',
    borderVar: 'var(--row-signal-border)'
  },
  {
    value: 'RETURNED_FOR_CORRECTION',
    label: '退回补正',
    dotClass: 'bg-warning',
    bgVar: 'var(--row-warning-bg)',
    borderVar: 'var(--row-warning-border)'
  },
  {
    value: 'DUPLICATE_BLOCKED',
    label: '重复拦截',
    dotClass: 'bg-amber-500',
    bgVar: 'var(--row-duplicate-bg)',
    borderVar: 'var(--row-duplicate-border)'
  },
  {
    value: 'REJECTED',
    label: '不予采纳',
    dotClass: 'bg-destructive',
    bgVar: 'var(--row-danger-bg)',
    borderVar: 'var(--row-danger-border)'
  }
]

function getRowClassName({ row }: { row: CitizenPackageSummary }): string {
  switch (row.status) {
    case 'ADOPTED':
      return 'ui-row-tint ui-row-tint--success'
    case 'QUEUED':
    case 'PREAUDIT_COMPLETED':
      return 'ui-row-tint ui-row-tint--signal'
    case 'RETURNED_FOR_CORRECTION':
    case 'REVIEWING':
      return 'ui-row-tint ui-row-tint--warning'
    case 'DUPLICATE_BLOCKED':
      return 'ui-row-tint ui-row-tint--duplicate'
    case 'REJECTED':
    case 'PREAUDIT_FAILED':
      return 'ui-row-tint ui-row-tint--danger'
    default:
      return 'ui-row-tint ui-row-tint--info'
  }
}

async function fetchList() {
  loading.value = true
  try {
    const res = await listCitizenPackagesApi(query)
    records.value = res.records
    total.value = res.total
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '加载举报列表失败')
  } finally {
    loading.value = false
  }
}

function handleSearch() {
  query.page = 1
  void fetchList()
}

function toggleQuickStatus(status: PackageStatus) {
  query.status = query.status === status ? '' : status
  query.page = 1
  void fetchList()
}

function handleReset() {
  query.status = ''
  query.reportedPlate = ''
  query.page = 1
  void fetchList()
}

function handlePageChange(page: number) {
  query.page = page
  void fetchList()
}

onMounted(() => {
  void fetchList()
})
</script>

<template>
  <div class="flex flex-col gap-5">
    <div class="flex flex-wrap items-end justify-between gap-3">
      <div class="flex flex-col gap-1">
        <h2 class="ui-page-title">我的举报记录</h2>
        <p class="ui-page-subtitle">实时跟踪证据包形式预检、AI 视觉检测与审核民警人工终审状态，行背景按状态着色便于快速识别</p>
      </div>
      <el-button type="primary" @click="router.push('/citizen/upload')">新建证据上报</el-button>
    </div>

    <div class="ui-surface rounded-xl overflow-hidden">
      <div class="px-4 py-3 border-b border-border-subtle flex flex-wrap items-center justify-between gap-3">
        <div class="flex flex-wrap items-center gap-2">
          <el-input
            v-model="query.reportedPlate"
            placeholder="按申报车牌检索"
            clearable
            class="!w-44"
            @keyup.enter="handleSearch"
          />
          <el-select v-model="query.status" placeholder="全部状态" clearable class="!w-40">
            <el-option v-for="opt in statusOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
          </el-select>
          <el-button @click="handleSearch">查询</el-button>
          <el-button text @click="handleReset">重置</el-button>
        </div>

        <div class="flex flex-wrap items-center gap-1.5" role="group" aria-label="状态色阶快捷筛选">
          <button
            v-for="item in statusLegend"
            :key="item.value"
            type="button"
            class="ui-tint-chip"
            :class="{ 'is-active': query.status === item.value }"
            :style="{ '--chip-bg': item.bgVar, '--chip-border': item.borderVar }"
            :aria-pressed="query.status === item.value"
            @click="toggleQuickStatus(item.value)"
          >
            <span class="ui-status-dot" :class="item.dotClass" aria-hidden="true" />
            <span>{{ item.label }}</span>
          </button>
        </div>
      </div>

      <el-table v-loading="loading" :data="records" :row-class-name="getRowClassName" class="w-full">
        <template #empty>
          <el-empty description="暂无符合条件的举报记录，上传取证照片或短视频后可在此跟踪进度" :image-size="60">
            <el-button type="primary" size="small" @click="router.push('/citizen/upload')">立即上传证据</el-button>
          </el-empty>
        </template>
        <el-table-column prop="packageNo" label="证据包编号" min-width="208">
          <template #default="{ row }">
            <span class="font-mono text-xs font-medium text-foreground ui-tabular">{{ row.packageNo }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="reportedPlate" label="申报车牌" width="118">
          <template #default="{ row }">
            <span class="ui-plate-badge text-xs">{{ row.reportedPlate }}</span>
          </template>
        </el-table-column>
        <el-table-column label="识别车牌" width="108">
          <template #default="{ row }">
            <span class="font-mono text-xs ui-row-secondary ui-tabular">{{ row.detectedPlate || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="locationText" label="事发路段" min-width="180" show-overflow-tooltip />
        <el-table-column prop="mediaCount" label="媒体数" width="72" align="center" />
        <el-table-column label="当前状态" width="124">
          <template #default="{ row }">
            <el-tag :type="getStatusMeta(row.status).type" size="small">
              {{ getStatusMeta(row.status).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="提交时间" width="170">
          <template #default="{ row }">
            <span class="text-xs font-mono ui-row-secondary ui-tabular">{{ formatDateTime(row.createdAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="96" fixed="right">
          <template #default="{ row }">
            <el-button
              type="primary"
              link
              @click="router.push(`/citizen/packages/${row.packageId}`)"
            >
              查看详情
            </el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="px-4 py-3 border-t border-border-subtle flex justify-end">
        <el-pagination
          background
          layout="total, prev, pager, next"
          :total="total"
          :page-size="query.size"
          :current-page="query.page"
          @current-change="handlePageChange"
        />
      </div>
    </div>
  </div>
</template>
