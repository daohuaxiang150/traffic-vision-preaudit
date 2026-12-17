<script setup lang="ts">
import { computed, nextTick, onUnmounted, ref, watch } from 'vue'
import { reverseGeocodeApi, searchCitizenLocationApi } from '@/api/citizen'
import { ApiError } from '@/api/http'
import type { GeocodeSource, LocationSearchItem, ReverseGeocodeResponse } from '@/types/api'
import {
  hasAmapJsKey,
  loadAmapJsApi,
  type AMapMapInstance,
  type AMapMarkerInstance
} from '@/utils/amapLoader'
import { gcj02ToWgs84, wgs84ToGcj02 } from '@/utils/coord'
import { useAdminRegions } from '@/utils/regions'

export interface ExifGpsHint {
  lng: number
  lat: number
  fileName: string
}

export interface LocationConfirmPayload {
  lng: number
  lat: number
  locationText: string
  districtCode: string
  districtName: string
  city: string
  province: string
  source: GeocodeSource
}

const DEFAULT_LNG = 116.304228
const DEFAULT_LAT = 39.954805

const props = defineProps<{
  modelValue: boolean
  initialLng: number | null
  initialLat: number | null
  initialDistrictCode: string
  exifGps: ExifGpsHint | null
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
  (e: 'confirm', payload: LocationConfirmPayload): void
}>()

const { regionTree, ensureLoaded, getNode, getPathCodes, formatDistrictLabel } = useAdminRegions()

const visible = computed({
  get: () => props.modelValue,
  set: (val: boolean) => emit('update:modelValue', val)
})

const mapContainerRef = ref<HTMLElement | null>(null)
const offlineCanvasRef = ref<HTMLElement | null>(null)

const mapMode = ref<'amap' | 'offline'>('offline')
const mapLoading = ref(false)
const mapModeNotice = ref('')

const searchKeyword = ref('')
const searching = ref(false)
const searchResults = ref<LocationSearchItem[]>([])
const searchSource = ref<GeocodeSource | null>(null)
const searchEmpty = ref(false)

const quickRegionPath = ref<string[]>([])
const pinLng = ref<number>(DEFAULT_LNG)
const pinLat = ref<number>(DEFAULT_LAT)
const anchorLng = ref<number>(DEFAULT_LNG)
const anchorLat = ref<number>(DEFAULT_LAT)
const offlineSpanDeg = ref<number>(0.02)

const locatingBrowser = ref(false)
const resolving = ref(false)
const confirming = ref(false)
const resolved = ref<ReverseGeocodeResponse | null>(null)

let amapInstance: AMapMapInstance | null = null
let amapMarker: AMapMarkerInstance | null = null
let reverseSeq = 0
let reverseTimer: number | null = null
let resolvedCoord: { lng: number; lat: number } | null = null
let draggingOffline = false

const cascaderProps = {
  value: 'code',
  label: 'name',
  children: 'children',
  emitPath: true,
  expandTrigger: 'hover' as const
}

const spanOptions = [
  { label: '街区 (±500m)', value: 0.005 },
  { label: '商圈 (±2km)', value: 0.02 },
  { label: '城区 (±10km)', value: 0.1 },
  { label: '省市 (±50km)', value: 0.5 }
]

const offlinePinPercent = computed(() => {
  const half = offlineSpanDeg.value
  const dx = (pinLng.value - anchorLng.value) / (2 * half)
  const dy = (anchorLat.value - pinLat.value) / (2 * half)
  const left = Math.max(2, Math.min(98, 50 + dx * 100))
  const top = Math.max(2, Math.min(98, 50 + dy * 100))
  return { left, top }
})

const approxScaleText = computed(() => {
  const km = offlineSpanDeg.value * 111
  return km < 1 ? `约 ${Math.round(km * 1000)} 米` : `约 ${km.toFixed(1)} 公里`
})

function round6(val: number): number {
  return Number(val.toFixed(6))
}

function clampLng(val: number): number {
  return Math.max(-180, Math.min(180, round6(val)))
}

function clampLat(val: number): number {
  return Math.max(-90, Math.min(90, round6(val)))
}

function clearReverseTimer() {
  if (reverseTimer != null) {
    window.clearTimeout(reverseTimer)
    reverseTimer = null
  }
}

function destroyAmap() {
  if (amapInstance) {
    try {
      amapInstance.destroy()
    } catch {
      amapInstance = null
    }
    amapInstance = null
    amapMarker = null
  }
}

function syncAmapPin(lng: number, lat: number, recenter = false, zoom?: number) {
  if (!amapInstance || !amapMarker) {
    return
  }
  const gcj = wgs84ToGcj02(lng, lat)
  const pos: [number, number] = [gcj.lng, gcj.lat]
  amapMarker.setPosition(pos)
  if (recenter) {
    if (zoom != null) {
      amapInstance.setZoomAndCenter(zoom, pos)
    } else {
      amapInstance.setCenter(pos)
    }
  }
}

async function resolveCurrentPin(lng: number, lat: number) {
  const seq = ++reverseSeq
  resolving.value = true
  try {
    const res = await reverseGeocodeApi(lng, lat)
    if (seq !== reverseSeq || !visible.value) {
      return
    }
    resolved.value = res
    resolvedCoord = { lng, lat }
    if (res.districtCode && res.districtCode !== '000000') {
      const path = getPathCodes(res.districtCode)
      if (path.length > 0) {
        quickRegionPath.value = path
      }
    }
  } catch {
    if (seq !== reverseSeq || !visible.value) {
      return
    }
    resolved.value = {
      locationText: `坐标位置(${lng.toFixed(6)}, ${lat.toFixed(6)})`,
      districtCode: props.initialDistrictCode || '000000',
      districtName: '未知辖区',
      city: '',
      province: '',
      source: 'FALLBACK'
    }
    resolvedCoord = { lng, lat }
  } finally {
    if (seq === reverseSeq) {
      resolving.value = false
    }
  }
}

function scheduleResolve(lng: number, lat: number, immediate = false) {
  clearReverseTimer()
  if (immediate) {
    void resolveCurrentPin(lng, lat)
    return
  }
  reverseTimer = window.setTimeout(() => {
    reverseTimer = null
    void resolveCurrentPin(lng, lat)
  }, 260)
}

function movePin(lng: number, lat: number, options: { recenter?: boolean; zoom?: number; immediate?: boolean } = {}) {
  const safeLng = clampLng(lng)
  const safeLat = clampLat(lat)
  pinLng.value = safeLng
  pinLat.value = safeLat
  if (options.recenter) {
    anchorLng.value = safeLng
    anchorLat.value = safeLat
  }
  syncAmapPin(safeLng, safeLat, Boolean(options.recenter), options.zoom)
  scheduleResolve(safeLng, safeLat, Boolean(options.immediate))
}

async function initMapEngine() {
  destroyAmap()
  if (!hasAmapJsKey()) {
    mapMode.value = 'offline'
    mapModeNotice.value =
      '当前未配置前端高德 JS API Key（VITE_AMAP_JS_KEY），已自动切换为离线交互选点模式；仍支持关键词搜索、全国省市区跳转、画布点击选点与坐标微调。'
    return
  }

  mapLoading.value = true
  try {
    const AMap = await loadAmapJsApi(15000)
    if (!visible.value) {
      return
    }
    mapMode.value = 'amap'
    mapModeNotice.value = '已加载高德地图 JS API 2.0，点击地图或拖动图钉选点，确认后自动将 GCJ-02 坐标转回 WGS-84。'
    await nextTick()
    if (!mapContainerRef.value) {
      mapMode.value = 'offline'
      mapModeNotice.value = '地图容器尚未就绪，已自动降级为内置离线交互选点模式。'
      return
    }
    const gcj = wgs84ToGcj02(pinLng.value, pinLat.value)
    const center: [number, number] = [gcj.lng, gcj.lat]
    const map = new AMap.Map(mapContainerRef.value, {
      zoom: 15,
      center,
      viewMode: '2D'
    })
    if (AMap.Scale) {
      map.addControl(new AMap.Scale())
    }
    if (AMap.ToolBar) {
      map.addControl(new AMap.ToolBar())
    }
    const marker = new AMap.Marker({
      position: center,
      draggable: true
    })
    map.add(marker)

    map.on('click', (ev) => {
      if (!ev.lnglat) {
        return
      }
      const wgs = gcj02ToWgs84(ev.lnglat.getLng(), ev.lnglat.getLat())
      movePin(wgs.lng, wgs.lat, { recenter: false, immediate: false })
    })
    marker.on('dragend', (ev) => {
      if (!ev.lnglat) {
        return
      }
      const wgs = gcj02ToWgs84(ev.lnglat.getLng(), ev.lnglat.getLat())
      movePin(wgs.lng, wgs.lat, { recenter: false, immediate: false })
    })

    amapInstance = map
    amapMarker = marker
  } catch {
    mapMode.value = 'offline'
    mapModeNotice.value =
      '高德在线地图脚本加载失败（请检查网络或高德控制台域名白名单是否放行 localhost / 127.0.0.1），已自动降级为内置离线交互选点模式。'
  } finally {
    mapLoading.value = false
  }
}

async function handleSearch() {
  const kw = searchKeyword.value.trim()
  if (!kw) {
    ElMessage.info('请输入路段、地标或区县名称关键词')
    return
  }
  searching.value = true
  searchEmpty.value = false
  try {
    const res = await searchCitizenLocationApi(kw, undefined, 10)
    searchResults.value = res.items
    searchSource.value = res.source
    searchEmpty.value = res.items.length === 0
  } catch (err) {
    searchResults.value = []
    searchEmpty.value = true
    ElMessage.warning(err instanceof ApiError ? err.message : '地点搜索请求失败，请直接在地图选点')
  } finally {
    searching.value = false
  }
}

function selectSearchItem(item: LocationSearchItem) {
  const safeLng = clampLng(item.lng)
  const safeLat = clampLat(item.lat)
  clearReverseTimer()
  reverseSeq += 1
  resolving.value = false
  pinLng.value = safeLng
  pinLat.value = safeLat
  anchorLng.value = safeLng
  anchorLat.value = safeLat
  syncAmapPin(safeLng, safeLat, true, 16)
  resolved.value = {
    locationText: item.address || item.name,
    districtCode: item.districtCode,
    districtName: item.districtName,
    city: item.city,
    province: item.province,
    source: searchSource.value ?? 'MOCK'
  }
  resolvedCoord = { lng: safeLng, lat: safeLat }
  if (item.districtCode && item.districtCode !== '000000') {
    const path = getPathCodes(item.districtCode)
    if (path.length > 0) {
      quickRegionPath.value = path
    }
  }
  searchResults.value = []
}

function handleQuickRegionChange(val: unknown) {
  if (!Array.isArray(val) || val.length === 0) {
    return
  }
  const leafCode = String(val[val.length - 1] ?? '')
  const node = getNode(leafCode)
  if (!node) {
    return
  }
  movePin(node.centerLng, node.centerLat, { recenter: true, zoom: 13, immediate: true })
}

function jumpToExifGps() {
  if (!props.exifGps) {
    return
  }
  movePin(props.exifGps.lng, props.exifGps.lat, { recenter: true, zoom: 16, immediate: true })
}

async function handleLocateBrowser() {
  if (typeof navigator === 'undefined' || !navigator.geolocation) {
    ElMessage.warning('当前浏览器不支持地理定位，请直接搜索或点击地图选点')
    return
  }
  if (typeof window !== 'undefined' && window.isSecureContext === false) {
    ElMessage.warning('当前为非安全上下文，浏览器可能限制定位，请直接搜索或点击地图选点')
    return
  }
  locatingBrowser.value = true
  try {
    const pos = await new Promise<GeolocationPosition>((resolve, reject) => {
      navigator.geolocation.getCurrentPosition(resolve, reject, {
        enableHighAccuracy: true,
        timeout: 8000,
        maximumAge: 60000
      })
    })
    movePin(pos.coords.longitude, pos.coords.latitude, { recenter: true, zoom: 16, immediate: true })
  } catch {
    ElMessage.warning('获取浏览器定位失败或已拒绝授权，请直接搜索或点击地图选点')
  } finally {
    locatingBrowser.value = false
  }
}

function pickFromOfflineEvent(event: MouseEvent) {
  const el = offlineCanvasRef.value
  if (!el) {
    return
  }
  const rect = el.getBoundingClientRect()
  if (rect.width <= 0 || rect.height <= 0) {
    return
  }
  const rx = Math.max(0, Math.min(1, (event.clientX - rect.left) / rect.width))
  const ry = Math.max(0, Math.min(1, (event.clientY - rect.top) / rect.height))
  const half = offlineSpanDeg.value
  const nextLng = anchorLng.value + (rx - 0.5) * 2 * half
  const nextLat = anchorLat.value + (0.5 - ry) * 2 * half
  movePin(nextLng, nextLat, { recenter: false, immediate: false })
}

function handleOfflineMouseDown(event: MouseEvent) {
  draggingOffline = true
  pickFromOfflineEvent(event)
}

function handleOfflineMouseMove(event: MouseEvent) {
  if (!draggingOffline) {
    return
  }
  pickFromOfflineEvent(event)
}

function handleOfflineMouseUp() {
  draggingOffline = false
}

function recenterOfflineAnchor() {
  anchorLng.value = pinLng.value
  anchorLat.value = pinLat.value
}

function handleManualCoordChange() {
  if (Number.isFinite(pinLng.value) && Number.isFinite(pinLat.value)) {
    syncAmapPin(pinLng.value, pinLat.value, true)
    scheduleResolve(pinLng.value, pinLat.value, false)
  }
}

async function handleConfirm() {
  if (confirming.value) {
    return
  }
  const lng = clampLng(pinLng.value)
  const lat = clampLat(pinLat.value)
  const needsFreshResolve =
    reverseTimer != null ||
    resolved.value == null ||
    resolvedCoord == null ||
    Math.abs(resolvedCoord.lng - lng) > 1e-6 ||
    Math.abs(resolvedCoord.lat - lat) > 1e-6
  if (needsFreshResolve) {
    confirming.value = true
    clearReverseTimer()
    try {
      await resolveCurrentPin(lng, lat)
    } finally {
      confirming.value = false
    }
    if (!visible.value || clampLng(pinLng.value) !== lng || clampLat(pinLat.value) !== lat) {
      return
    }
  }
  const current = resolved.value
  const districtCode =
    current?.districtCode && current.districtCode !== '000000'
      ? current.districtCode
      : props.initialDistrictCode || ''
  emit('confirm', {
    lng,
    lat,
    locationText: current?.locationText || `坐标位置(${lng.toFixed(6)}, ${lat.toFixed(6)})`,
    districtCode,
    districtName: current?.districtName || '',
    city: current?.city || '',
    province: current?.province || '',
    source: current?.source || 'FALLBACK'
  })
  visible.value = false
}

watch(
  () => props.modelValue,
  async (open) => {
    if (!open) {
      clearReverseTimer()
      reverseSeq += 1
      resolving.value = false
      confirming.value = false
      resolvedCoord = null
      draggingOffline = false
      destroyAmap()
      return
    }
    searchResults.value = []
    searchEmpty.value = false
    resolved.value = null
    resolvedCoord = null
    await ensureLoaded()

    let startLng = DEFAULT_LNG
    let startLat = DEFAULT_LAT
    if (props.initialLng != null && props.initialLat != null) {
      startLng = clampLng(props.initialLng)
      startLat = clampLat(props.initialLat)
    } else if (props.exifGps) {
      startLng = clampLng(props.exifGps.lng)
      startLat = clampLat(props.exifGps.lat)
    } else if (props.initialDistrictCode) {
      const region = getNode(props.initialDistrictCode)
      if (region) {
        startLng = clampLng(region.centerLng)
        startLat = clampLat(region.centerLat)
      }
    }

    pinLng.value = startLng
    pinLat.value = startLat
    anchorLng.value = startLng
    anchorLat.value = startLat
    quickRegionPath.value = props.initialDistrictCode ? getPathCodes(props.initialDistrictCode) : []

    scheduleResolve(startLng, startLat, true)
    await initMapEngine()
  }
)

onUnmounted(() => {
  clearReverseTimer()
  draggingOffline = false
  destroyAmap()
})
</script>

<template>
  <el-dialog
    v-model="visible"
    title="地图选点（高德地图 / 离线交互兜底）"
    width="820px"
    destroy-on-close
    data-testid="location-picker-dialog"
  >
    <div class="flex flex-col gap-3">
      <div class="flex flex-wrap items-center gap-2">
        <el-input
          v-model="searchKeyword"
          data-testid="map-search-input"
          placeholder="搜索路段、地标或省市区（如：中关村大街、南山区）"
          clearable
          class="flex-1 min-w-[240px]"
          @keyup.enter="handleSearch"
        />
        <el-button
          type="primary"
          data-testid="map-search-btn"
          :loading="searching"
          @click="handleSearch"
        >
          搜索地点
        </el-button>
      </div>

      <div
        v-if="searchResults.length > 0"
        data-testid="map-search-results"
        class="max-h-40 overflow-y-auto rounded-lg border border-border divide-y divide-border-subtle bg-card"
      >
        <button
          v-for="(item, idx) in searchResults"
          :key="`${item.name}-${item.lng}-${item.lat}-${idx}`"
          type="button"
          :data-testid="`map-search-item-${idx}`"
          class="ui-press w-full px-3 py-2 text-left hover:bg-primary-muted flex items-center justify-between gap-3 cursor-pointer"
          @click="selectSearchItem(item)"
        >
          <div class="min-w-0">
            <div class="text-sm font-medium text-foreground truncate">{{ item.name }}</div>
            <div class="text-xs text-muted-foreground truncate">{{ item.address }}</div>
          </div>
          <div class="shrink-0 flex items-center gap-2">
            <el-tag size="small" type="info" class="ui-tabular">{{ item.districtCode }}</el-tag>
            <span class="text-[11px] font-mono text-muted-foreground ui-tabular">
              {{ item.lng.toFixed(4) }}, {{ item.lat.toFixed(4) }}
            </span>
          </div>
        </button>
      </div>
      <div v-else-if="searchEmpty" class="text-xs text-muted-foreground px-1">
        未找到匹配地点，可更换关键词或直接在下方地图点击选点。
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <el-cascader
          v-model="quickRegionPath"
          :options="regionTree"
          :props="cascaderProps"
          filterable
          clearable
          placeholder="快速跳转全国省 / 市 / 区"
          size="small"
          class="w-64"
          @change="handleQuickRegionChange"
        />
        <el-button size="small" :loading="locatingBrowser" @click="handleLocateBrowser">
          定位当前位置
        </el-button>
        <el-button v-if="exifGps" size="small" type="success" plain @click="jumpToExifGps">
          跳至照片 EXIF 位置
        </el-button>
        <div v-if="mapMode === 'offline'" class="ml-auto flex items-center gap-1.5">
          <span class="text-xs text-muted-foreground">视野</span>
          <el-select v-model="offlineSpanDeg" size="small" class="!w-32">
            <el-option
              v-for="opt in spanOptions"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
          <el-button size="small" text @click="recenterOfflineAnchor">居中</el-button>
        </div>
      </div>

      <el-alert
        v-if="mapModeNotice"
        :type="mapMode === 'amap' ? 'success' : 'info'"
        :title="mapModeNotice"
        show-icon
        :closable="false"
      />

      <div v-loading="mapLoading" class="rounded-lg border border-border overflow-hidden bg-muted">
        <div v-if="mapMode === 'amap'" ref="mapContainerRef" class="w-full h-72" />
        <div
          v-else
          ref="offlineCanvasRef"
          data-testid="offline-map-canvas"
          class="relative w-full h-72 select-none cursor-crosshair bg-canvas"
          style="
            background-image:
              linear-gradient(to right, oklch(0.6 0.01 260 / 0.16) 1px, transparent 1px),
              linear-gradient(to bottom, oklch(0.6 0.01 260 / 0.16) 1px, transparent 1px);
            background-size: 36px 36px;
          "
          @mousedown="handleOfflineMouseDown"
          @mousemove="handleOfflineMouseMove"
          @mouseup="handleOfflineMouseUp"
          @mouseleave="handleOfflineMouseUp"
        >
          <div class="absolute left-1/2 top-0 bottom-0 w-px bg-signal/40 pointer-events-none" />
          <div class="absolute top-1/2 left-0 right-0 h-px bg-signal/40 pointer-events-none" />

          <div class="absolute top-2.5 left-2.5 px-2.5 py-1 rounded-md bg-popover/95 border border-border text-[11px] text-secondary-foreground pointer-events-none ui-tabular">
            点击或拖动落点 · 中心 {{ anchorLng.toFixed(4) }}, {{ anchorLat.toFixed(4) }}
          </div>
          <div class="absolute top-2.5 right-2.5 size-7 rounded-full bg-popover/95 border border-border flex items-center justify-center text-xs font-semibold text-foreground pointer-events-none">
            N
          </div>
          <div class="absolute bottom-2.5 left-2.5 px-2.5 py-1 rounded-md bg-popover/95 border border-border text-[11px] text-secondary-foreground pointer-events-none ui-tabular">
            半幅跨度：{{ approxScaleText }}
          </div>

          <div
            class="absolute -translate-x-1/2 -translate-y-full pointer-events-none"
            :style="{ left: `${offlinePinPercent.left}%`, top: `${offlinePinPercent.top}%` }"
          >
            <div class="px-2 py-0.5 mb-1 rounded-md bg-primary text-primary-foreground text-[11px] font-mono font-medium whitespace-nowrap ui-tabular">
              {{ resolved?.districtName || '已选点' }} · {{ pinLng.toFixed(5) }}, {{ pinLat.toFixed(5) }}
            </div>
            <div class="mx-auto size-3.5 rounded-full bg-destructive border-2 border-primary" />
            <div class="mx-auto w-0.5 h-2.5 bg-destructive" />
          </div>
        </div>
      </div>

      <div class="grid grid-cols-1 sm:grid-cols-2 gap-3">
        <div class="flex items-center gap-2">
          <span class="text-xs text-muted-foreground shrink-0">经度 WGS-84</span>
          <el-input-number
            v-model="pinLng"
            size="small"
            :precision="6"
            :step="0.0005"
            :min="-180"
            :max="180"
            controls-position="right"
            class="!w-full"
            @change="handleManualCoordChange"
          />
        </div>
        <div class="flex items-center gap-2">
          <span class="text-xs text-muted-foreground shrink-0">纬度 WGS-84</span>
          <el-input-number
            v-model="pinLat"
            size="small"
            :precision="6"
            :step="0.0005"
            :min="-90"
            :max="90"
            controls-position="right"
            class="!w-full"
            @change="handleManualCoordChange"
          />
        </div>
      </div>

      <div
        v-loading="resolving"
        data-testid="map-resolved-preview"
        class="p-3 rounded-lg bg-muted border border-border flex flex-col gap-1 text-xs"
      >
        <div class="flex items-center justify-between flex-wrap gap-2">
          <span class="font-semibold text-foreground text-sm">
            {{ resolved?.locationText || '正在解析当前坐标位置...' }}
          </span>
          <el-tag v-if="resolved" size="small" :type="resolved.source === 'AMAP' ? 'success' : 'info'">
            来源：{{ resolved.source }}
          </el-tag>
        </div>
        <div class="text-muted-foreground flex flex-wrap items-center gap-3">
          <span>
            行政区划：<strong class="text-foreground">{{ formatDistrictLabel(resolved?.districtCode) }}</strong>
          </span>
          <span class="font-mono text-muted-foreground ui-tabular">
            WGS-84：{{ pinLng.toFixed(6) }}, {{ pinLat.toFixed(6) }}
          </span>
        </div>
      </div>
    </div>

    <template #footer>
      <div class="flex items-center justify-end gap-2">
        <el-button @click="visible = false">取消</el-button>
        <el-button
          type="primary"
          data-testid="map-confirm-btn"
          :loading="confirming"
          :disabled="resolving || confirming"
          @click="handleConfirm"
        >
          确认使用该位置
        </el-button>
      </div>
    </template>
  </el-dialog>
</template>
