<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import type { FormInstance, FormRules } from 'element-plus'
import {
  precheckCitizenPackageApi,
  recognizeCitizenPlateApi,
  reverseGeocodeApi,
  submitCitizenPackageApi
} from '@/api/citizen'
import { ApiError } from '@/api/http'
import LocationPickerDialog, {
  type ExifGpsHint,
  type LocationConfirmPayload
} from '@/components/LocationPickerDialog.vue'
import PlateRecognizeDialog, {
  type PhotoPreviewEntry,
  type PlateConfirmPayload
} from '@/components/PlateRecognizeDialog.vue'
import type {
  MediaType,
  PackageSubmitResponse,
  PlateRecognizeResponse,
  PrecheckMediaItem,
  PrecheckResponse
} from '@/types/api'
import { extractJpegExifMetadata, type ExifGpsCoord } from '@/utils/exif'
import { formatDateTime, formatFileSize, getSeverityMeta } from '@/utils/format'
import { useAdminRegions } from '@/utils/regions'

const MAX_FILES = 10
const MAX_PHOTO_BYTES = 10 * 1024 * 1024
const MAX_VIDEO_BYTES = 50 * 1024 * 1024
const ALLOWED_MIME_TYPES = new Set([
  'image/jpeg',
  'image/png',
  'image/webp',
  'video/mp4',
  'video/quicktime'
])
const ALLOWED_EXT_RE = /\.(jpe?g|png|webp|mp4|mov)$/i

interface SelectedMediaFile {
  uid: string
  file: File
  mediaType: MediaType
  previewUrl: string
  durationSec: number | null
  exifCaptureTime?: string
  exifGps?: ExifGpsCoord
}

interface PlateConfirmState {
  originalDetectedPlate: string | null
  manuallyEdited: boolean
  confidence: number
}

const router = useRouter()
const formRef = ref<FormInstance>()
const fileInputRef = ref<HTMLInputElement | null>(null)
const dragOver = ref(false)

const { regionTree, regionLoading, ensureLoaded, getPathCodes, formatDistrictLabel } = useAdminRegions()

const selectedFiles = ref<SelectedMediaFile[]>([])
const precheckLoading = ref(false)
const precheckResult = ref<PrecheckResponse | null>(null)
let precheckSeq = 0
let isUnmounted = false

const recognizingPlate = ref(false)
const recognizingUid = ref<string | null>(null)
const recognizeDialogVisible = ref(false)
const recognizeResult = ref<PlateRecognizeResponse | null>(null)
const recognizePhotoPreviews = ref<PhotoPreviewEntry[]>([])
const plateConfirmState = ref<PlateConfirmState | null>(null)
const plateStale = ref(false)

const locating = ref(false)
const applyingExifGps = ref(false)
const exifGpsDismissed = ref(false)
const mapPickerVisible = ref(false)
const districtPath = ref<string[]>([])
const locationNotice = ref<{ type: 'success' | 'warning' | 'info'; message: string } | null>(null)

const submitting = ref(false)
const submitResult = ref<PackageSubmitResponse | null>(null)

const form = reactive({
  reportedPlate: '',
  locationText: '',
  districtCode: '',
  gpsLng: null as number | null,
  gpsLat: null as number | null,
  description: ''
})

const cascaderProps = {
  value: 'code',
  label: 'name',
  children: 'children',
  emitPath: true,
  expandTrigger: 'hover' as const
}

const rules: FormRules = {
  reportedPlate: [
    { required: true, message: '请输入涉事车辆号牌', trigger: 'blur' },
    { max: 32, message: '号牌长度不超过 32 字符', trigger: 'blur' }
  ],
  locationText: [
    { required: true, message: '请输入事发路段或点击一键自动定位', trigger: 'blur' },
    { max: 255, message: '路段描述不超过 255 字符', trigger: 'blur' }
  ]
}

const isDuplicateSubmit = computed(
  () => Boolean(submitResult.value && (submitResult.value.isDuplicate || submitResult.value.status === 'DUPLICATE_BLOCKED'))
)

const hasSelectedMedia = computed(() => selectedFiles.value.length > 0)

const photoCount = computed(
  () => selectedFiles.value.filter((item) => item.mediaType === 'PHOTO').length
)

const videoCount = computed(
  () => selectedFiles.value.filter((item) => item.mediaType === 'VIDEO').length
)

const remainingSlots = computed(() => Math.max(0, MAX_FILES - selectedFiles.value.length))

const hasRequiredFormInfo = computed(
  () => Boolean(form.reportedPlate.trim() && form.locationText.trim())
)

const isReadyToSubmit = computed(() => hasSelectedMedia.value && hasRequiredFormInfo.value)

const firstExifGps = computed<ExifGpsHint | null>(() => {
  for (const item of selectedFiles.value) {
    if (item.mediaType === 'PHOTO' && item.exifGps) {
      return {
        lng: item.exifGps.lng,
        lat: item.exifGps.lat,
        fileName: item.file.name
      }
    }
  }
  return null
})

const showExifGpsBanner = computed(
  () => Boolean(firstExifGps.value && !exifGpsDismissed.value && form.gpsLng == null && form.gpsLat == null)
)

const resolvedDistrictDisplay = computed(() => {
  const code = form.districtCode.trim()
  if (!code) {
    return ''
  }
  return formatDistrictLabel(code)
})

function normalizePlateText(raw: string): string {
  return raw.replace(/[\s·.\-\u2022\u30fb\uff0e\uff0d_]+/g, '').toUpperCase()
}

function syncCascaderFromCode(code: string) {
  const trimmed = code.trim()
  if (!trimmed || trimmed === '000000') {
    districtPath.value = []
    return
  }
  const path = getPathCodes(trimmed)
  if (path.length > 0) {
    districtPath.value = path
  } else {
    districtPath.value = []
  }
}

watch(
  () => form.districtCode,
  (code) => {
    syncCascaderFromCode(code || '')
  }
)

watch(
  () => regionTree.value.length,
  () => {
    if (form.districtCode.trim()) {
      syncCascaderFromCode(form.districtCode)
    }
  }
)

watch(
  () => form.reportedPlate,
  (val) => {
    const state = plateConfirmState.value
    if (!state) {
      return
    }
    const norm = normalizePlateText(val || '')
    if (!norm) {
      plateConfirmState.value = null
      plateStale.value = false
      return
    }
    if (state.originalDetectedPlate) {
      state.manuallyEdited = norm !== normalizePlateText(state.originalDetectedPlate)
    }
  }
)

function handleDistrictCascaderChange(val: unknown) {
  if (!Array.isArray(val) || val.length === 0) {
    form.districtCode = ''
    return
  }
  const leaf = String(val[val.length - 1] ?? '').trim()
  form.districtCode = leaf
}

function inferMediaType(file: File): MediaType {
  if (file.type.startsWith('video/') || /\.(mp4|mov)$/i.test(file.name)) {
    return 'VIDEO'
  }
  return 'PHOTO'
}

function probeVideoDuration(file: File): Promise<number | null> {
  return new Promise((resolve) => {
    if (typeof document === 'undefined' || typeof URL.createObjectURL !== 'function') {
      resolve(null)
      return
    }
    const video = document.createElement('video')
    const url = URL.createObjectURL(file)
    const cleanup = () => {
      URL.revokeObjectURL(url)
      video.removeAttribute('src')
    }
    const timer = window.setTimeout(() => {
      cleanup()
      resolve(null)
    }, 2500)
    video.preload = 'metadata'
    video.onloadedmetadata = () => {
      window.clearTimeout(timer)
      const dur = Number.isFinite(video.duration) ? Number(video.duration.toFixed(2)) : null
      cleanup()
      resolve(dur)
    }
    video.onerror = () => {
      window.clearTimeout(timer)
      cleanup()
      resolve(null)
    }
    video.src = url
  })
}

function isSupportedMediaFile(file: File): boolean {
  const mime = (file.type || '').trim().toLowerCase()
  const hasExt = /\.[^./\\]+$/.test(file.name)
  const extOk = ALLOWED_EXT_RE.test(file.name)
  if (mime) {
    return ALLOWED_MIME_TYPES.has(mime) && (!hasExt || extOk)
  }
  return extOk
}

function revokePreviewUrl(url: string) {
  if (url && typeof URL.revokeObjectURL === 'function') {
    URL.revokeObjectURL(url)
  }
}

async function addFiles(fileList: FileList | File[]) {
  const incoming = Array.from(fileList)
  if (incoming.length === 0 || isUnmounted) {
    return
  }
  if (selectedFiles.value.length >= MAX_FILES) {
    ElMessage.warning(`单个证据包最多上传 ${MAX_FILES} 个媒体文件`)
    return
  }

  let addedCount = 0
  let hitLimit = false
  const rejectedReasons: string[] = []

  for (const file of incoming) {
    if (isUnmounted) {
      return
    }
    if (selectedFiles.value.length >= MAX_FILES) {
      hitLimit = true
      break
    }
    if (!isSupportedMediaFile(file)) {
      rejectedReasons.push(`${file.name}（仅支持 JPEG/PNG/WEBP/MP4/MOV）`)
      continue
    }
    const mediaType = inferMediaType(file)
    const maxBytes = mediaType === 'VIDEO' ? MAX_VIDEO_BYTES : MAX_PHOTO_BYTES
    if (file.size > maxBytes) {
      rejectedReasons.push(`${file.name}（超过单${mediaType === 'VIDEO' ? '视频 50MB' : '图 10MB'}上限）`)
      continue
    }

    const previewUrl =
      mediaType === 'PHOTO' && typeof URL.createObjectURL === 'function' ? URL.createObjectURL(file) : ''
    const durationSec = mediaType === 'VIDEO' ? await probeVideoDuration(file) : null
    const exifMeta = mediaType === 'PHOTO' ? await extractJpegExifMetadata(file) : {}

    if (isUnmounted) {
      revokePreviewUrl(previewUrl)
      return
    }
    if (selectedFiles.value.length >= MAX_FILES) {
      revokePreviewUrl(previewUrl)
      hitLimit = true
      break
    }

    selectedFiles.value.push({
      uid: `${Date.now()}-${Math.random().toString(36).slice(2, 8)}`,
      file,
      mediaType,
      previewUrl,
      durationSec,
      exifCaptureTime: exifMeta.captureTime,
      exifGps: exifMeta.gps
    })
    addedCount += 1
  }

  if (rejectedReasons.length > 0) {
    ElMessage.warning(`已忽略不支持或超限文件：${rejectedReasons.slice(0, 3).join('、')}${rejectedReasons.length > 3 ? ` 等 ${rejectedReasons.length} 项` : ''}`)
  }
  if (hitLimit) {
    ElMessage.warning(`超出单包 ${MAX_FILES} 件上限，其余文件已跳过`)
  }
  if (addedCount > 0 && !isUnmounted) {
    submitResult.value = null
    exifGpsDismissed.value = false
    if (plateConfirmState.value) {
      plateStale.value = true
    }
    await runPrecheck()
  }
}

function handleFileInputChange(event: Event) {
  const input = event.target as HTMLInputElement
  if (input.files) {
    void addFiles(input.files)
    input.value = ''
  }
}

function handleDrop(event: DragEvent) {
  dragOver.value = false
  if (event.dataTransfer?.files) {
    void addFiles(event.dataTransfer.files)
  }
}

function removeFile(uid: string) {
  const idx = selectedFiles.value.findIndex((item) => item.uid === uid)
  if (idx !== -1) {
    const [removed] = selectedFiles.value.splice(idx, 1)
    revokePreviewUrl(removed.previewUrl)
  }
  if (plateConfirmState.value) {
    plateStale.value = true
  }
  if (selectedFiles.value.length === 0) {
    precheckSeq += 1
    precheckLoading.value = false
    precheckResult.value = null
  } else {
    void runPrecheck()
  }
}

async function runPrecheck() {
  if (selectedFiles.value.length === 0) {
    precheckSeq += 1
    precheckLoading.value = false
    precheckResult.value = null
    return
  }
  const seq = ++precheckSeq
  precheckLoading.value = true
  try {
    const mediaItems: PrecheckMediaItem[] = selectedFiles.value.map((item) => {
      const payload: PrecheckMediaItem = {
        mediaType: item.mediaType,
        fileSizeBytes: Math.max(1, item.file.size),
        mimeType: item.file.type || (item.mediaType === 'VIDEO' ? 'video/mp4' : 'image/jpeg'),
        durationSec: item.durationSec
      }
      if (item.exifCaptureTime) {
        payload.captureTime = item.exifCaptureTime
      }
      return payload
    })
    const res = await precheckCitizenPackageApi({ mediaItems })
    if (seq !== precheckSeq || isUnmounted) {
      return
    }
    precheckResult.value = res
  } catch (err) {
    if (seq !== precheckSeq || isUnmounted) {
      return
    }
    precheckResult.value = null
    ElMessage.warning(err instanceof ApiError ? err.message : '轻量预检请求失败，仍可继续提交由服务端完整校验')
  } finally {
    if (seq === precheckSeq) {
      precheckLoading.value = false
    }
  }
}

async function recognizePlateItems(items: SelectedMediaFile[], singleUid: string | null = null) {
  if (items.length === 0 || recognizingPlate.value) {
    return
  }
  recognizingPlate.value = true
  recognizingUid.value = singleUid
  try {
    const res = await recognizeCitizenPlateApi(items.map((item) => item.file))
    if (isUnmounted) {
      return
    }
    recognizePhotoPreviews.value = items.map((item) => ({
      name: item.file.name,
      previewUrl: item.previewUrl
    }))
    recognizeResult.value = res
    recognizeDialogVisible.value = true
  } catch (err) {
    ElMessage.warning(err instanceof ApiError ? err.message : '车牌识别请求失败，请手动输入涉事车辆号牌')
  } finally {
    recognizingPlate.value = false
    recognizingUid.value = null
  }
}

function handleRecognizeAllPlates() {
  void recognizePlateItems(selectedFiles.value, null)
}

function handleRecognizeSinglePlate(item: SelectedMediaFile) {
  void recognizePlateItems([item], item.uid)
}

function handlePlateConfirmed(payload: PlateConfirmPayload) {
  form.reportedPlate = payload.plate
  plateConfirmState.value = {
    originalDetectedPlate: payload.originalDetectedPlate,
    manuallyEdited: payload.manuallyEdited,
    confidence: payload.confidence
  }
  plateStale.value = false
  formRef.value?.clearValidate('reportedPlate')
  ElMessage.success(
    payload.manuallyEdited
      ? `已确认并填入修正后的号牌：${payload.plate}`
      : `已二次确认并填入识别号牌：${payload.plate}`
  )
}

async function fillAddressByReverseGeocode(lng: number, lat: number, originLabel: string) {
  form.gpsLng = lng
  form.gpsLat = lat
  const res = await reverseGeocodeApi(lng, lat)
  form.locationText = res.locationText
  const nextCode = res.districtCode && res.districtCode !== '000000' ? res.districtCode : ''
  form.districtCode = nextCode || res.districtCode
  syncCascaderFromCode(form.districtCode)
  const regionLabel = nextCode ? formatDistrictLabel(nextCode) : res.districtName || '未知辖区'
  locationNotice.value = {
    type: 'success',
    message: `${originLabel}成功（来源：${res.source}），已自动回填事发路段与行政区划：${regionLabel}。`
  }
}

async function handleAutoLocate() {
  locationNotice.value = null

  if (typeof navigator === 'undefined' || !navigator.geolocation) {
    locationNotice.value = {
      type: 'warning',
      message: '当前浏览器不支持地理定位，请直接手动输入事发路段或使用“地图选点”，提交时系统也会自动读取照片 EXIF GPS。'
    }
    return
  }

  if (typeof window !== 'undefined' && window.isSecureContext === false) {
    locationNotice.value = {
      type: 'warning',
      message: '当前页面处于非安全上下文（非 HTTPS/localhost），浏览器可能限制定位；请直接手动填写或使用“地图选点”。'
    }
    return
  }

  locating.value = true
  try {
    const position = await new Promise<GeolocationPosition>((resolve, reject) => {
      navigator.geolocation.getCurrentPosition(resolve, reject, {
        enableHighAccuracy: true,
        timeout: 8000,
        maximumAge: 60000
      })
    })
    const lng = Number(position.coords.longitude.toFixed(6))
    const lat = Number(position.coords.latitude.toFixed(6))
    await fillAddressByReverseGeocode(lng, lat, '定位')
  } catch (err) {
    if (err instanceof ApiError) {
      locationNotice.value = {
        type: 'warning',
        message: `逆地理编码服务暂时不可用（${err.message}），已保留坐标，请手动补充路段描述。`
      }
    } else {
      const geoErr = err as { code?: number } | undefined
      if (geoErr?.code === 1) {
        locationNotice.value = {
          type: 'warning',
          message: '您已拒绝浏览器定位授权，不影响手动填报；可继续手动输入、点击“地图选点”或依赖照片 EXIF GPS 自动回填。'
        }
      } else {
        locationNotice.value = {
          type: 'warning',
          message: '自动定位超时或无法获取信号，不影响正常填报，请手动填写事发路段或点击“地图选点”。'
        }
      }
    }
  } finally {
    locating.value = false
  }
}

async function handleApplyExifGps() {
  const hint = firstExifGps.value
  if (!hint || applyingExifGps.value) {
    return
  }
  applyingExifGps.value = true
  try {
    await fillAddressByReverseGeocode(hint.lng, hint.lat, `照片 EXIF (${hint.fileName}) 定位`)
  } catch (err) {
    locationNotice.value = {
      type: 'warning',
      message:
        err instanceof ApiError
          ? `已填入照片 EXIF 坐标，但逆地理编码失败（${err.message}），请手动补充路段与区划。`
          : '已填入照片 EXIF 坐标，请手动补充路段描述。'
    }
  } finally {
    applyingExifGps.value = false
  }
}

function handleMapLocationConfirmed(payload: LocationConfirmPayload) {
  form.gpsLng = payload.lng
  form.gpsLat = payload.lat
  form.locationText = payload.locationText
  if (payload.districtCode) {
    form.districtCode = payload.districtCode
    syncCascaderFromCode(payload.districtCode)
  }
  const regionLabel = payload.districtCode ? formatDistrictLabel(payload.districtCode) : '未匹配区划'
  locationNotice.value = {
    type: 'success',
    message: `地图选点已确认（来源：${payload.source}，已转 WGS-84），行政区划：${regionLabel}。`
  }
  formRef.value?.clearValidate('locationText')
}

async function handleSubmit() {
  if (submitting.value) {
    return
  }
  if (selectedFiles.value.length === 0) {
    ElMessage.warning('请至少选择 1 个照片或短视频文件')
    return
  }
  if (!formRef.value) {
    return
  }
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) {
    return
  }

  submitting.value = true
  try {
    const res = await submitCitizenPackageApi({
      files: selectedFiles.value.map((item) => item.file),
      reportedPlate: form.reportedPlate,
      locationText: form.locationText,
      districtCode: form.districtCode || null,
      gpsLng: form.gpsLng,
      gpsLat: form.gpsLat,
      description: form.description || null
    })
    submitResult.value = res
    if (res.isDuplicate || res.status === 'DUPLICATE_BLOCKED') {
      ElMessage.warning('系统检测到疑似重复证据包，已拦截并为您展示关联记录')
    } else {
      ElMessage.success('证据包上传成功，已进入智能预审流水线')
    }
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '证据包上传失败，请稍后重试')
  } finally {
    submitting.value = false
  }
}

function resetUpload() {
  for (const item of selectedFiles.value) {
    revokePreviewUrl(item.previewUrl)
  }
  precheckSeq += 1
  precheckLoading.value = false
  selectedFiles.value = []
  precheckResult.value = null
  submitResult.value = null
  locationNotice.value = null
  recognizeDialogVisible.value = false
  recognizeResult.value = null
  recognizePhotoPreviews.value = []
  plateConfirmState.value = null
  plateStale.value = false
  mapPickerVisible.value = false
  exifGpsDismissed.value = false
  districtPath.value = []
  form.reportedPlate = ''
  form.locationText = ''
  form.districtCode = ''
  form.gpsLng = null
  form.gpsLat = null
  form.description = ''
  formRef.value?.clearValidate()
}

function goDetail(id: string) {
  router.push(`/citizen/packages/${id}`)
}

onMounted(() => {
  void ensureLoaded()
})

onUnmounted(() => {
  isUnmounted = true
  precheckSeq += 1
  for (const item of selectedFiles.value) {
    revokePreviewUrl(item.previewUrl)
  }
})
</script>

<template>
  <div class="max-w-[1440px] mx-auto flex flex-col gap-5">
    <div class="flex flex-wrap items-end justify-between gap-4 pb-1">
      <div class="flex flex-col gap-1">
        <h2 class="ui-page-title">证据上传与预检</h2>
        <p class="ui-page-subtitle">左侧上传取证媒体并实时预检，右侧同步核验号牌与事发位置，入库即生成 SHA-256 只读指纹</p>
      </div>
      <ol
        aria-label="证据上报步骤"
        class="flex flex-wrap items-center gap-x-3 gap-y-1.5 text-xs px-3 py-1.5 rounded-lg bg-muted/60 border border-border-subtle"
      >
        <li class="inline-flex items-center gap-1.5">
          <span
            class="size-5 rounded-full inline-flex items-center justify-center font-mono text-[11px] font-semibold ui-tabular border"
            :class="
              hasSelectedMedia
                ? 'bg-success-muted text-success-muted-foreground border-success-border'
                : 'bg-primary text-primary-foreground border-primary'
            "
          >
            1
          </span>
          <span class="font-medium text-foreground">选择媒体</span>
          <span v-if="hasSelectedMedia" class="text-success font-mono text-[11px] ui-tabular">
            {{ selectedFiles.length }}/{{ MAX_FILES }}
          </span>
        </li>
        <li aria-hidden="true" class="text-muted-foreground/45">→</li>
        <li class="inline-flex items-center gap-1.5">
          <span
            class="size-5 rounded-full inline-flex items-center justify-center font-mono text-[11px] font-semibold ui-tabular border"
            :class="
              hasRequiredFormInfo
                ? 'bg-success-muted text-success-muted-foreground border-success-border'
                : hasSelectedMedia
                  ? 'bg-primary text-primary-foreground border-primary'
                  : 'bg-card text-muted-foreground border-border'
            "
          >
            2
          </span>
          <span :class="hasSelectedMedia || hasRequiredFormInfo ? 'font-medium text-foreground' : 'text-muted-foreground'">
            核验位置与号牌
          </span>
        </li>
        <li aria-hidden="true" class="text-muted-foreground/45">→</li>
        <li class="inline-flex items-center gap-1.5">
          <span
            class="size-5 rounded-full inline-flex items-center justify-center font-mono text-[11px] font-semibold ui-tabular border"
            :class="
              submitResult
                ? isDuplicateSubmit
                  ? 'bg-warning-muted text-warning-muted-foreground border-warning-border'
                  : 'bg-success-muted text-success-muted-foreground border-success-border'
                : 'bg-card text-muted-foreground border-border'
            "
          >
            3
          </span>
          <span :class="submitResult ? 'font-medium text-foreground' : 'text-muted-foreground'">
            进入预审
          </span>
        </li>
      </ol>
    </div>

    <div
      v-if="submitResult && isDuplicateSubmit"
      data-testid="duplicate-result-card"
      class="p-4 rounded-xl bg-warning-muted border border-warning-border flex flex-col gap-3"
    >
      <div class="flex items-center justify-between flex-wrap gap-2">
        <div class="flex items-center gap-2 flex-wrap">
          <el-tag type="warning" effect="dark">重复证据拦截</el-tag>
          <span class="font-semibold text-warning-muted-foreground">该证据与历史记录高度重复，未重复入队</span>
        </div>
        <span class="text-xs font-mono text-warning-muted-foreground ui-tabular">编号：{{ submitResult.packageNo }}</span>
      </div>
      <p class="text-sm text-warning-muted-foreground">
        {{ submitResult.statusRemark || '系统依据媒体哈希或时空车牌查重规则识别到重复上报记录。' }}
      </p>
      <div class="flex items-center gap-2.5 flex-wrap">
        <el-button
          type="primary"
          data-testid="duplicate-jump-detail"
          @click="goDetail(submitResult.duplicateOfId || submitResult.packageId)"
        >
          查看原证据包详情
        </el-button>
        <el-button @click="goDetail(submitResult.packageId)">查看本次拦截记录</el-button>
        <el-button @click="router.push('/citizen/packages')">前往我的举报</el-button>
        <el-button text @click="resetUpload">继续上报新证据</el-button>
      </div>
    </div>

    <div
      v-else-if="submitResult"
      data-testid="upload-success-card"
      class="p-4 rounded-xl bg-success-muted border border-success-border flex flex-col gap-3"
    >
      <div class="flex items-center justify-between flex-wrap gap-2">
        <div class="flex items-center gap-2 flex-wrap">
          <el-tag type="success" effect="dark">提交成功</el-tag>
          <span class="font-semibold text-success-muted-foreground">证据包已进入智能合规预审队列</span>
        </div>
        <span class="text-xs font-mono text-success-muted-foreground ui-tabular">编号：{{ submitResult.packageNo }}</span>
      </div>
      <p class="text-sm text-success-muted-foreground">
        系统正在后台完成形式规则校验、视觉要素检测与复核价值评分，最终由审核民警人工复核签发。
      </p>
      <div class="flex items-center gap-2.5 flex-wrap">
        <el-button type="primary" data-testid="upload-jump-detail" @click="goDetail(submitResult.packageId)">
          查看证据包进度
        </el-button>
        <el-button @click="router.push('/citizen/packages')">我的举报列表</el-button>
        <el-button text @click="resetUpload">继续上传下一组</el-button>
      </div>
    </div>

    <div
      class="grid grid-cols-1 xl:grid-cols-12 gap-5"
      :class="hasSelectedMedia ? 'items-start' : 'items-stretch'"
    >
      <section
        class="xl:col-span-7 ui-surface rounded-xl overflow-hidden flex flex-col min-w-0"
        :class="hasSelectedMedia ? 'xl:sticky xl:top-19' : ''"
      >
        <div class="px-5 py-4 border-b border-border-subtle flex items-center justify-between gap-3 flex-wrap">
          <div class="flex items-center gap-2.5 min-w-0">
            <h3 class="text-sm font-semibold text-foreground">取证媒体与预检</h3>
            <span
              class="px-2 py-0.5 rounded-full text-[11px] font-mono ui-tabular border"
              :class="
                hasSelectedMedia
                  ? 'bg-success-muted text-success-muted-foreground border-success-border'
                  : 'bg-muted text-muted-foreground border-border-subtle'
              "
            >
              {{ selectedFiles.length }} / {{ MAX_FILES }}
            </span>
            <span v-if="hasSelectedMedia" class="hidden sm:inline text-xs text-muted-foreground ui-tabular">
              <template v-if="photoCount > 0">{{ photoCount }} 张照片</template>
              <template v-if="photoCount > 0 && videoCount > 0"> · </template>
              <template v-if="videoCount > 0">{{ videoCount }} 段视频</template>
            </span>
          </div>
          <div class="flex items-center gap-2 shrink-0">
            <el-button
              type="primary"
              plain
              size="small"
              data-testid="recognize-plate-btn"
              :disabled="selectedFiles.length === 0"
              :loading="recognizingPlate && recognizingUid === null"
              @click="handleRecognizeAllPlates"
            >
              一键识别车牌
            </el-button>
            <el-button size="small" :disabled="selectedFiles.length === 0" :loading="precheckLoading" @click="runPrecheck">
              重新执行预检
            </el-button>
          </div>
        </div>

        <div class="flex-1 p-5 flex flex-col gap-4">
          <div
            data-testid="upload-dropzone"
            role="button"
            tabindex="0"
            class="ui-press border border-dashed rounded-xl cursor-pointer"
            :class="[
              dragOver
                ? 'border-signal bg-signal-muted text-signal-muted-foreground'
                : 'border-input bg-canvas hover:border-border-hover hover:bg-card-elevated/60',
              hasSelectedMedia
                ? 'px-4 py-3 flex items-center justify-between gap-3 text-left'
                : 'flex-1 min-h-72 px-6 py-10 flex flex-col items-center justify-center text-center gap-3'
            ]"
            @dragover.prevent="dragOver = true"
            @dragleave.prevent="dragOver = false"
            @drop.prevent="handleDrop"
            @click="fileInputRef?.click()"
            @keydown.enter.prevent="fileInputRef?.click()"
            @keydown.space.prevent="fileInputRef?.click()"
          >
            <input
              ref="fileInputRef"
              data-testid="upload-file-input"
              type="file"
              multiple
              accept="image/jpeg,image/png,image/webp,video/mp4,video/quicktime"
              class="hidden"
              @change="handleFileInputChange"
            />
            <template v-if="!hasSelectedMedia">
              <div
                class="size-12 rounded-xl border flex items-center justify-center"
                :class="
                  dragOver
                    ? 'bg-signal text-primary-foreground border-signal'
                    : 'bg-secondary text-foreground border-border'
                "
              >
                <svg aria-hidden="true" viewBox="0 0 24 24" class="size-5" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round">
                  <path d="M12 16V4m0 0l-4 4m4-4l4 4" />
                  <path d="M4 17v2a1 1 0 001 1h14a1 1 0 001-1v-2" />
                </svg>
              </div>
              <div class="flex flex-col gap-1.5 max-w-md">
                <div class="text-sm font-medium text-foreground">点击选择文件，或将取证照片 / 短视频拖拽至此处</div>
                <div class="text-xs text-muted-foreground leading-relaxed">
                  支持 JPEG / PNG / WEBP（单图 ≤ 10MB）与 MP4 / MOV（单视频 ≤ 50MB），上传后自动执行轻量合规预检
                </div>
              </div>
              <span class="mt-1 inline-flex items-center px-3.5 py-1.5 rounded-md text-xs font-medium bg-secondary text-foreground border border-border">
                浏览本地文件
              </span>
            </template>
            <template v-else>
              <div class="flex items-center gap-3 min-w-0">
                <div
                  class="size-8 rounded-lg border flex items-center justify-center shrink-0"
                  :class="
                    dragOver
                      ? 'bg-signal text-primary-foreground border-signal'
                      : 'bg-secondary text-foreground border-border'
                  "
                >
                  <svg aria-hidden="true" viewBox="0 0 24 24" class="size-4" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round">
                    <path d="M12 5v14M5 12h14" />
                  </svg>
                </div>
                <div class="min-w-0">
                  <div class="text-xs font-medium text-foreground truncate">
                    {{ remainingSlots > 0 ? '继续拖拽或点击补充取证文件' : '已达到单包 10 件数量上限' }}
                  </div>
                  <div class="text-[11px] text-muted-foreground ui-tabular">
                    {{ remainingSlots > 0 ? `还可添加 ${remainingSlots} 件 · JPEG/PNG/WEBP ≤ 10MB，MP4/MOV ≤ 50MB` : '如需替换请先移除下方已有文件' }}
                  </div>
                </div>
              </div>
              <span class="text-xs font-medium text-foreground px-2.5 py-1 rounded-md bg-secondary border border-border shrink-0">
                追加文件
              </span>
            </template>
          </div>

          <div v-if="hasSelectedMedia" class="grid grid-cols-1 sm:grid-cols-2 2xl:grid-cols-3 gap-3">
            <div
              v-for="item in selectedFiles"
              :key="item.uid"
              class="rounded-lg bg-muted/55 border border-border-subtle overflow-hidden flex flex-col transition-colors hover:border-border-hover"
            >
              <div class="relative aspect-[16/10] bg-surface-media flex items-center justify-center overflow-hidden">
                <img
                  v-if="item.mediaType === 'PHOTO' && item.previewUrl"
                  :src="item.previewUrl"
                  :alt="item.file.name"
                  class="max-h-full max-w-full object-contain"
                />
                <div v-else class="text-xs text-zinc-100 text-center px-3 flex flex-col items-center gap-1">
                  <svg aria-hidden="true" viewBox="0 0 24 24" class="size-5 text-zinc-400" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                    <rect x="2" y="6" width="14" height="12" rx="2" />
                    <path d="M16 10l6-3v10l-6-3v-4z" />
                  </svg>
                  <span class="font-medium">短视频文件</span>
                  <span v-if="item.durationSec != null" class="text-[11px] text-zinc-400 ui-tabular">
                    时长约 {{ item.durationSec }}s
                  </span>
                </div>
                <div class="absolute top-2 right-2 flex items-center gap-1">
                  <span
                    v-if="item.exifGps"
                    class="px-1.5 py-0.5 rounded text-[10px] font-medium bg-emerald-950/85 text-emerald-200 border border-emerald-400/35"
                  >
                    含GPS
                  </span>
                  <span
                    class="px-1.5 py-0.5 rounded text-[10px] font-medium border"
                    :class="
                      item.mediaType === 'VIDEO'
                        ? 'bg-amber-950/85 text-amber-200 border-amber-400/35'
                        : 'bg-zinc-900/85 text-zinc-100 border-white/15'
                    "
                  >
                    {{ item.mediaType === 'VIDEO' ? '视频' : '照片' }}
                  </span>
                </div>
              </div>
              <div class="px-2.5 py-2 flex flex-col gap-1.5">
                <div class="text-xs font-medium text-foreground truncate" :title="item.file.name">
                  {{ item.file.name }}
                </div>
                <div class="flex items-center justify-between gap-2 text-[11px] text-muted-foreground ui-tabular">
                  <span class="truncate">
                    {{ formatFileSize(item.file.size) }}
                    <template v-if="item.exifCaptureTime"> · {{ formatDateTime(item.exifCaptureTime).slice(5, 16) }}</template>
                  </span>
                  <div class="flex items-center gap-2 shrink-0">
                    <el-button
                      type="primary"
                      link
                      size="small"
                      class="!h-auto !p-0"
                      :loading="recognizingPlate && recognizingUid === item.uid"
                      :disabled="recognizingPlate && recognizingUid !== item.uid"
                      @click.stop="handleRecognizeSinglePlate(item)"
                    >
                      识别车牌
                    </el-button>
                    <el-button type="danger" link size="small" class="!h-auto !p-0" @click.stop="removeFile(item.uid)">
                      移除
                    </el-button>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <div v-if="precheckResult" data-testid="precheck-bar">
            <el-alert
              v-if="precheckResult.passed && precheckResult.warnings.length === 0"
              title="拍摄前轻量预检通过：当前媒体数量与格式符合基础提交要求。"
              type="success"
              show-icon
              :closable="false"
            />
            <div v-else class="p-3.5 rounded-lg bg-warning-muted border border-warning-border flex flex-col gap-2">
              <div class="text-xs font-semibold text-warning-muted-foreground">
                预检提示（共 {{ precheckResult.warnings.length }} 项待注意，仍可补充后提交）
              </div>
              <div
                v-for="w in precheckResult.warnings"
                :key="`${w.code}-${w.message}`"
                class="flex items-start gap-2 text-xs text-warning-muted-foreground"
              >
                <el-tag size="small" :type="getSeverityMeta(w.severity).type" class="shrink-0">
                  {{ getSeverityMeta(w.severity).label }}
                </el-tag>
                <span class="leading-relaxed">{{ w.message }}</span>
              </div>
            </div>
          </div>
        </div>

        <dl class="mt-auto border-t border-border-subtle bg-muted/40 grid grid-cols-1 sm:grid-cols-3 divide-y sm:divide-y-0 sm:divide-x divide-border-subtle text-xs">
          <div class="px-4 py-3 flex flex-col gap-0.5">
            <dt class="text-[11px] font-medium text-muted-foreground">纯照片模式</dt>
            <dd class="text-secondary-foreground ui-tabular">建议 ≥ 2 张且间隔 &gt; 10 秒</dd>
          </div>
          <div class="px-4 py-3 flex flex-col gap-0.5">
            <dt class="text-[11px] font-medium text-muted-foreground">纯短视频模式</dt>
            <dd class="text-secondary-foreground ui-tabular">建议时长 &gt; 12 秒，单包 1–10 件</dd>
          </div>
          <div class="px-4 py-3 flex flex-col gap-0.5">
            <dt class="text-[11px] font-medium text-muted-foreground">原始元数据</dt>
            <dd class="text-secondary-foreground">保留 EXIF 时间与 GPS · SHA-256</dd>
          </div>
        </dl>
      </section>

      <section class="xl:col-span-5 ui-surface rounded-xl overflow-hidden flex flex-col min-w-0">
        <div class="px-5 py-4 border-b border-border-subtle flex items-center justify-between gap-2 flex-wrap">
          <h3 class="text-sm font-semibold text-foreground">车辆与位置信息</h3>
          <span
            class="text-[11px] px-2 py-0.5 rounded-full border"
            :class="
              isReadyToSubmit
                ? 'bg-success-muted text-success-muted-foreground border-success-border'
                : 'bg-muted text-muted-foreground border-border-subtle'
            "
          >
            {{ isReadyToSubmit ? '可提交预审' : hasSelectedMedia ? '待填号牌与路段' : '请先选择媒体' }}
          </span>
        </div>

        <el-form ref="formRef" :model="form" :rules="rules" label-position="top" class="flex-1 flex flex-col">
          <div class="p-5 flex flex-col gap-4">
            <div class="flex flex-col">
              <el-form-item prop="reportedPlate" class="!mb-0">
                <template #label>
                  <div class="inline-flex items-center gap-2 flex-wrap">
                    <span>涉事车辆号牌</span>
                    <el-tag
                      v-if="plateConfirmState"
                      data-testid="plate-confirm-badge"
                      size="small"
                      :type="plateConfirmState.manuallyEdited ? 'warning' : 'success'"
                    >
                      {{ plateConfirmState.manuallyEdited ? '已核对（人工修正）' : '已二次确认' }}
                    </el-tag>
                  </div>
                </template>
                <el-input
                  v-model="form.reportedPlate"
                  data-testid="input-reported-plate"
                  placeholder="例如：京A·T0001（支持左侧一键识别）"
                  clearable
                  autocapitalize="characters"
                />
                <div v-if="plateStale" data-testid="plate-stale-notice" class="text-xs text-warning-muted-foreground mt-1.5">
                  媒体列表已变更，建议重新核对或点击“一键识别车牌”。
                </div>
              </el-form-item>
            </div>

            <div class="pt-4 border-t border-border-subtle flex flex-col gap-3.5">
              <div class="flex items-center justify-between gap-2 flex-wrap">
                <span class="text-xs font-semibold text-foreground">事发位置与辖区</span>
                <div class="flex items-center gap-2 shrink-0">
                  <el-button
                    type="primary"
                    plain
                    size="small"
                    data-testid="open-map-picker-btn"
                    @click="mapPickerVisible = true"
                  >
                    地图选点
                  </el-button>
                  <el-button
                    type="primary"
                    plain
                    size="small"
                    data-testid="auto-locate-btn"
                    :loading="locating"
                    @click="handleAutoLocate"
                  >
                    一键自动定位
                  </el-button>
                </div>
              </div>

              <div
                v-if="showExifGpsBanner && firstExifGps"
                data-testid="exif-gps-hint"
                class="p-3 rounded-lg bg-signal-muted border border-signal-border flex flex-col gap-2 text-xs text-signal-muted-foreground"
              >
                <span class="leading-relaxed ui-tabular">
                  检测到照片 <strong>{{ firstExifGps.fileName }}</strong> 包含拍摄定位（WGS-84:
                  {{ firstExifGps.lng }}, {{ firstExifGps.lat }}），可一键解析路段与行政区。
                </span>
                <div class="flex items-center gap-2">
                  <el-button
                    type="primary"
                    size="small"
                    data-testid="apply-exif-gps-btn"
                    :loading="applyingExifGps"
                    @click="handleApplyExifGps"
                  >
                    一键填入位置与行政区
                  </el-button>
                  <el-button size="small" text @click="exifGpsDismissed = true">暂不</el-button>
                </div>
              </div>

              <el-alert
                v-if="locationNotice"
                data-testid="location-notice"
                :title="locationNotice.message"
                :type="locationNotice.type"
                show-icon
                :closable="false"
              />

              <el-form-item label="事发地点 / 路段描述" prop="locationText" class="!mb-0">
                <el-input
                  v-model="form.locationText"
                  data-testid="input-location-text"
                  placeholder="请输入详细路段、点击“地图选点”或“一键自动定位”"
                  clearable
                />
              </el-form-item>

              <el-form-item label="行政区划" prop="districtCode" class="!mb-0">
                <div class="w-full flex flex-col sm:flex-row gap-2">
                  <el-cascader
                    v-model="districtPath"
                    data-testid="district-cascader"
                    :options="regionTree"
                    :props="cascaderProps"
                    filterable
                    clearable
                    :placeholder="regionLoading ? '加载全国区划中...' : '搜索或选择省 / 市 / 区'"
                    class="flex-1 min-w-0"
                    @change="handleDistrictCascaderChange"
                  />
                  <el-input
                    v-model="form.districtCode"
                    data-testid="input-district-code"
                    placeholder="6位编码"
                    maxlength="32"
                    inputmode="numeric"
                    clearable
                    class="sm:!w-28 font-mono ui-tabular"
                  />
                </div>
                <div v-if="resolvedDistrictDisplay && resolvedDistrictDisplay !== form.districtCode.trim()" class="text-xs text-muted-foreground mt-1">
                  当前已选：{{ resolvedDistrictDisplay }}
                </div>
              </el-form-item>

              <div class="flex flex-col gap-1.5">
                <div class="grid grid-cols-1 sm:grid-cols-2 gap-3">
                  <el-form-item label="经度 WGS-84" class="!mb-0">
                    <el-input-number
                      v-model="form.gpsLng"
                      :precision="6"
                      :step="0.0001"
                      :min="-180"
                      :max="180"
                      placeholder="自动读取 EXIF"
                      controls-position="right"
                      class="!w-full"
                    />
                  </el-form-item>

                  <el-form-item label="纬度 WGS-84" class="!mb-0">
                    <el-input-number
                      v-model="form.gpsLat"
                      :precision="6"
                      :step="0.0001"
                      :min="-90"
                      :max="90"
                      placeholder="自动读取 EXIF"
                      controls-position="right"
                      class="!w-full"
                    />
                  </el-form-item>
                </div>
                <p class="text-[11px] text-muted-foreground">选填，留空时提交后自动提取首张照片 EXIF GPS 坐标</p>
              </div>
            </div>

            <div class="pt-4 border-t border-border-subtle">
              <el-form-item label="补充情况说明（选填）" class="!mb-0">
                <el-input
                  v-model="form.description"
                  type="textarea"
                  :rows="2"
                  maxlength="500"
                  show-word-limit
                  placeholder="可补充描述停放位置、周边禁停标志或妨碍通行情况"
                />
              </el-form-item>
            </div>
          </div>

          <div class="mt-auto px-5 py-3.5 border-t border-border-subtle bg-muted/40 flex items-center justify-between gap-3 flex-wrap">
            <span class="text-[11px] text-muted-foreground">
              原始媒体只读存证，绝不篡改原图
            </span>
            <div class="flex items-center gap-2 ml-auto">
              <el-button @click="resetUpload">清空重填</el-button>
              <el-button
                type="primary"
                data-testid="submit-package-btn"
                :loading="submitting"
                @click="handleSubmit"
              >
                提交证据包进入预审
              </el-button>
            </div>
          </div>
        </el-form>
      </section>
    </div>

    <PlateRecognizeDialog
      v-model="recognizeDialogVisible"
      :result="recognizeResult"
      :photo-previews="recognizePhotoPreviews"
      :current-plate="form.reportedPlate"
      @confirm="handlePlateConfirmed"
    />

    <LocationPickerDialog
      v-model="mapPickerVisible"
      :initial-lng="form.gpsLng"
      :initial-lat="form.gpsLat"
      :initial-district-code="form.districtCode"
      :exif-gps="firstExifGps"
      @confirm="handleMapLocationConfirmed"
    />
  </div>
</template>
