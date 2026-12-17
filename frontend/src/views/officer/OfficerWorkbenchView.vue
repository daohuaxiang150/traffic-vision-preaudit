<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import BboxOverlay from '@/components/BboxOverlay.vue'
import {
  claimQueuePackageApi,
  getOfficerReviewDetailApi,
  releaseQueuePackageApi,
  signoffPackageApi
} from '@/api/officer'
import { ApiError } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import type {
  FinalDecision,
  OfficerDefectItem,
  OfficerMediaItem,
  OfficerReviewDetail
} from '@/types/api'
import { COMPLIANCE_DISCLAIMER } from '@/utils/compliance'
import { renderSafeMarkdown } from '@/utils/markdown'
import { useAdminRegions } from '@/utils/regions'
import {
  formatDateTime,
  formatFileSize,
  formatScore,
  getDecisionMeta,
  getQueueTierMeta,
  getReviewActionLabel,
  getSeverityMeta,
  getSourceLabel,
  getStatusMeta,
  getSuggestionLabel,
  resolveMediaUrl
} from '@/utils/format'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const { ensureLoaded, formatDistrictLabel } = useAdminRegions()

const loading = ref(false)
const detail = ref<OfficerReviewDetail | null>(null)
const errorText = ref('')

const activeMediaId = ref<string>('')
const secondaryMediaId = ref<string>('')
const compareMode = ref(false)
const videoViewMode = ref<'split' | 'keyframe' | 'video'>('split')
const activeKeyframeIndex = ref<number>(0)
const videoRef = ref<HTMLVideoElement | null>(null)
const hashCopied = ref(false)
let hashCopyTimer: number | null = null
let pendingSeekCleanup: (() => void) | null = null

function clearPendingSeek() {
  if (pendingSeekCleanup) {
    pendingSeekCleanup()
    pendingSeekCleanup = null
  }
}

const showVisionLayer = ref(true)
const showDefectLayer = ref(true)
const highlightedDefectId = ref<string | null>(null)

const revisedOpinionText = ref('')
const signing = ref(false)
const claiming = ref(false)
const signoffDialogVisible = ref(false)
const pendingDecision = ref<FinalDecision>('ADOPTED')

const quickPhrases = [
  '证据链完整，号牌及禁停参照物清晰，拟予采信通过。',
  '照片拍摄时间间隔不足规范要求，请退回补充合规取证照片。',
  '涉事车辆号牌存在模糊或遮挡，请重新清晰拍摄后提交。',
  '疑似二次翻拍屏幕或存在GPS显著偏移，不符合原始证据规范，不予采纳。'
]

const photoMediaList = computed(() =>
  (detail.value?.mediaList ?? []).filter((m) => m.mediaType === 'PHOTO')
)

const activeMedia = computed<OfficerMediaItem | null>(() => {
  const list = detail.value?.mediaList ?? []
  return list.find((m) => m.id === activeMediaId.value) ?? list[0] ?? null
})

const secondaryMedia = computed<OfficerMediaItem | null>(() => {
  const photos = photoMediaList.value
  if (photos.length < 2) {
    return null
  }
  return photos.find((m) => m.id === secondaryMediaId.value) ?? photos.find((m) => m.id !== activeMedia.value?.id) ?? photos[1]
})

const activeKeyframe = computed(() => {
  const media = activeMedia.value
  if (!media || media.mediaType !== 'VIDEO' || media.keyframes.length === 0) {
    return null
  }
  return media.keyframes.find((k) => k.index === activeKeyframeIndex.value) ?? media.keyframes[0]
})

const canSignoff = computed(() => {
  if (!detail.value || !authStore.isOfficer) {
    return false
  }
  return (
    detail.value.status === 'REVIEWING' &&
    detail.value.assignedOfficerId != null &&
    detail.value.assignedOfficerId === authStore.user?.id &&
    Boolean(authStore.user?.badgeNo && authStore.user.badgeNo.trim())
  )
})

const canClaim = computed(() => {
  if (!detail.value || !authStore.isOfficer) {
    return false
  }
  return (
    detail.value.status === 'QUEUED' &&
    Boolean(authStore.user?.badgeNo && authStore.user.badgeNo.trim())
  )
})

const safeReasoningHtml = computed(() =>
  renderSafeMarkdown(detail.value?.opinion?.reasoningMarkdown || '')
)

const complianceDisclaimer = COMPLIANCE_DISCLAIMER

const displaySummaryText = computed(() => {
  const raw = detail.value?.opinion?.summaryText?.trim() || ''
  if (!raw) {
    return ''
  }
  const deduped = raw.replace(COMPLIANCE_DISCLAIMER, '').replace(/[（(]\s*[)）]$/g, '').trim()
  return deduped || raw
})

async function loadDetail(preserveOpinion = false) {
  const packageId = String(route.params.packageId || '')
  if (!packageId) {
    return
  }
  loading.value = true
  errorText.value = ''
  try {
    const res = await getOfficerReviewDetailApi(packageId)
    detail.value = res
    if (!preserveOpinion) {
      revisedOpinionText.value = res.opinion?.officerRevisedText || res.opinion?.summaryText || ''
    }
    if (res.mediaList.length > 0 && !res.mediaList.some((m) => m.id === activeMediaId.value)) {
      activeMediaId.value = res.mediaList[0].id
    }
    const photos = res.mediaList.filter((m) => m.mediaType === 'PHOTO')
    if (
      photos.length >= 2 &&
      (!photos.some((m) => m.id === secondaryMediaId.value) || secondaryMediaId.value === activeMediaId.value)
    ) {
      const alt = photos.find((m) => m.id !== activeMediaId.value) ?? photos[1]
      secondaryMediaId.value = alt.id
    }
    activeKeyframeIndex.value = 0
  } catch (err) {
    errorText.value = err instanceof ApiError ? err.message : '加载终审案件详情失败'
    ElMessage.error(errorText.value)
  } finally {
    loading.value = false
  }
}

function selectMedia(media: OfficerMediaItem) {
  clearPendingSeek()
  activeMediaId.value = media.id
  if (media.mediaType === 'VIDEO') {
    compareMode.value = false
    activeKeyframeIndex.value = media.keyframes[0]?.index ?? 0
  } else if (secondaryMediaId.value === media.id) {
    const alt = photoMediaList.value.find((p) => p.id !== media.id)
    if (alt) {
      secondaryMediaId.value = alt.id
    }
  }
}

async function jumpToKeyframe(index: number, timestampSec: number) {
  activeKeyframeIndex.value = index
  clearPendingSeek()
  await nextTick()
  const video = videoRef.value
  if (!video) {
    return
  }
  if (video.readyState >= 1) {
    video.currentTime = timestampSec
    return
  }
  const onLoadedMetadata = () => {
    clearPendingSeek()
    if (videoRef.value === video) {
      video.currentTime = timestampSec
    }
  }
  video.addEventListener('loadedmetadata', onLoadedMetadata, { once: true })
  pendingSeekCleanup = () => {
    video.removeEventListener('loadedmetadata', onLoadedMetadata)
  }
}

function handleDefectClick(defect: OfficerDefectItem) {
  highlightedDefectId.value = defect.id
  showDefectLayer.value = true
  if (defect.mediaId && detail.value) {
    const target = detail.value.mediaList.find((m) => m.id === defect.mediaId)
    if (target) {
      const isVisibleAsSecondary =
        compareMode.value &&
        activeMedia.value?.mediaType === 'PHOTO' &&
        secondaryMedia.value?.id === target.id
      if (!isVisibleAsSecondary) {
        if (activeMediaId.value !== target.id) {
          clearPendingSeek()
        }
        activeMediaId.value = target.id
        if (target.mediaType === 'PHOTO' && secondaryMediaId.value === target.id) {
          const alt = photoMediaList.value.find((p) => p.id !== target.id)
          if (alt) {
            secondaryMediaId.value = alt.id
          }
        }
      }
      if (target.mediaType === 'VIDEO') {
        compareMode.value = false
        if (videoViewMode.value === 'video') {
          videoViewMode.value = 'split'
        }
        const kfIdx = defect.bbox?.keyframeIndex ?? 0
        const matchedKf = target.keyframes.find((k) => k.index === kfIdx)
        if (matchedKf) {
          void jumpToKeyframe(matchedKf.index, matchedKf.timestampSec)
        } else {
          activeKeyframeIndex.value = kfIdx
        }
      }
    }
  }
}

function appendPhrase(phrase: string) {
  if (!canSignoff.value) {
    return
  }
  const current = revisedOpinionText.value.trim()
  revisedOpinionText.value = current ? `${current}\n${phrase}` : phrase
}

function requestSignoff(decision: FinalDecision) {
  if (!canSignoff.value || !detail.value) {
    return
  }
  if (
    (decision === 'RETURNED_FOR_CORRECTION' || decision === 'REJECTED') &&
    !revisedOpinionText.value.trim()
  ) {
    ElMessage.warning('退回补正或不予采纳时必须填写明确的复核意见说明')
    return
  }
  pendingDecision.value = decision
  signoffDialogVisible.value = true
}

async function confirmSignoff() {
  if (!detail.value || !canSignoff.value) {
    return
  }
  signing.value = true
  try {
    await signoffPackageApi(detail.value.packageId, {
      decision: pendingDecision.value,
      revisedOpinionText: revisedOpinionText.value.trim() || null,
      version: detail.value.version
    })
    signoffDialogVisible.value = false
    ElMessage.success(`已完成人工终审签发：${getDecisionMeta(pendingDecision.value).label}`)
    await loadDetail()
  } catch (err) {
    if (
      err instanceof ApiError &&
      (err.httpStatus === 409 || err.code === 'STATE_CONFLICT' || err.code === 'OPTIMISTIC_LOCK_FAILED')
    ) {
      ElMessage.warning(`案件状态或版本发生冲突：${err.message}，已刷新最新数据并保留您的编辑意见`)
      signoffDialogVisible.value = false
      await loadDetail(true)
    } else {
      ElMessage.error(err instanceof ApiError ? err.message : '终审签发失败')
    }
  } finally {
    signing.value = false
  }
}

async function handleClaimCurrent() {
  if (!detail.value) {
    return
  }
  claiming.value = true
  try {
    await claimQueuePackageApi(detail.value.packageId)
    ElMessage.success('案件领取成功，您现在可以执行人工终审签发')
    await loadDetail()
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '领取失败，请刷新后重试')
    await loadDetail()
  } finally {
    claiming.value = false
  }
}

async function handleReleaseCurrent() {
  if (!detail.value) {
    return
  }
  try {
    await ElMessageBox.confirm('确认释放当前持单并退回优先级队列？', '释放确认', {
      type: 'warning',
      confirmButtonText: '确认释放',
      cancelButtonText: '取消'
    })
    await releaseQueuePackageApi(detail.value.packageId, { reason: '民警终审台主动释放' })
    ElMessage.success('案件已释放回队列')
    await router.push('/officer/queue')
  } catch (err) {
    if (err === 'cancel' || err === 'close') {
      return
    }
    ElMessage.error(err instanceof ApiError ? err.message : '释放失败')
  }
}

function isEditableElement(el: EventTarget | null): boolean {
  if (!(el instanceof HTMLElement)) {
    return false
  }
  const tag = el.tagName.toUpperCase()
  if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') {
    return true
  }
  return el.isContentEditable || Boolean(el.closest('[contenteditable="true"]'))
}

function formatDefectConfidence(confidence: number): string {
  const pct = confidence <= 1 ? confidence * 100 : confidence
  return `${Math.round(pct)}%`
}

function clampPct(val: number | null | undefined): number {
  if (val == null || Number.isNaN(val)) {
    return 0
  }
  return Math.max(0, Math.min(100, Math.round(val)))
}

function getGenerationModeLabel(mode: string): string {
  if (mode === 'RULE_TEMPLATE') {
    return '规则条文模板'
  }
  if (mode === 'BACKEND_FALLBACK') {
    return '后端兜底模板'
  }
  return mode
}

const isPlateMatched = computed(() => {
  const reported = detail.value?.reportedPlate
  const detected = detail.value?.detectedPlate
  if (!reported || !detected) {
    return null
  }
  const clean = (s: string) => s.replace(/[\s·.\-\u2022\u30fb\uff0e\uff0d_]+/g, '').toUpperCase()
  return clean(reported) === clean(detected)
})

function handleKeydown(event: KeyboardEvent) {
  if (
    !event.altKey ||
    event.ctrlKey ||
    event.metaKey ||
    event.shiftKey ||
    event.repeat ||
    !canSignoff.value ||
    signoffDialogVisible.value
  ) {
    return
  }
  if (document.querySelector('.el-message-box')) {
    return
  }
  if (isEditableElement(event.target) || isEditableElement(document.activeElement)) {
    return
  }
  if (event.key === '1' || event.code === 'Digit1') {
    event.preventDefault()
    requestSignoff('ADOPTED')
  } else if (event.key === '2' || event.code === 'Digit2') {
    event.preventDefault()
    requestSignoff('RETURNED_FOR_CORRECTION')
  } else if (event.key === '3' || event.code === 'Digit3') {
    event.preventDefault()
    requestSignoff('REJECTED')
  }
}

async function copySha256(hash: string) {
  if (!hash || typeof navigator === 'undefined' || !navigator.clipboard) {
    return
  }
  try {
    await navigator.clipboard.writeText(hash)
    hashCopied.value = true
    if (hashCopyTimer != null) {
      window.clearTimeout(hashCopyTimer)
    }
    hashCopyTimer = window.setTimeout(() => {
      hashCopied.value = false
      hashCopyTimer = null
    }, 1800)
    ElMessage.success('已复制 SHA-256 存证指纹')
  } catch {
    ElMessage.warning('当前环境不支持自动复制，请手动选择复制')
  }
}

watch(
  () => route.params.packageId,
  () => {
    clearPendingSeek()
    compareMode.value = false
    videoViewMode.value = 'split'
    hashCopied.value = false
    signoffDialogVisible.value = false
    highlightedDefectId.value = null
    activeMediaId.value = ''
    secondaryMediaId.value = ''
    void loadDetail()
  }
)

onMounted(() => {
  void ensureLoaded()
  void loadDetail()
  window.addEventListener('keydown', handleKeydown)
})

onUnmounted(() => {
  clearPendingSeek()
  if (hashCopyTimer != null) {
    window.clearTimeout(hashCopyTimer)
  }
  window.removeEventListener('keydown', handleKeydown)
})
</script>

<template>
  <div v-loading="loading" class="flex flex-col gap-3">
    <div class="pb-3 border-b border-border-subtle flex flex-col gap-2">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div class="flex items-center gap-2 flex-wrap min-w-0">
          <el-button size="small" @click="router.push('/officer/queue')">← 返回队列</el-button>
          <span v-if="detail" class="font-mono text-sm font-semibold text-foreground ui-tabular truncate">
            {{ detail.packageNo }}
          </span>
          <el-tag v-if="detail" :type="getStatusMeta(detail.status).type">
            {{ getStatusMeta(detail.status).label }}
          </el-tag>
          <el-tag v-if="detail?.queueTier" :type="getQueueTierMeta(detail.queueTier).type" effect="plain">
            {{ getQueueTierMeta(detail.queueTier).label }}
          </el-tag>
          <el-tag v-if="detail?.aiDegraded" type="danger" effect="dark">AI 视觉降级兜底</el-tag>
        </div>

        <div v-if="detail" class="flex flex-wrap items-center gap-x-4 gap-y-2 text-xs">
          <div class="flex items-center gap-1.5">
            <span class="text-muted-foreground">申报</span>
            <span class="ui-plate-badge text-xs">{{ detail.reportedPlate }}</span>
          </div>
          <div class="flex items-center gap-1.5">
            <span class="text-muted-foreground">OCR 识别</span>
            <strong
              class="font-mono text-xs ui-tabular"
              :class="
                isPlateMatched === true
                  ? 'text-success'
                  : isPlateMatched === false
                    ? 'text-warning'
                    : 'text-muted-foreground'
              "
            >
              {{ detail.detectedPlate || '未识别' }}
            </strong>
            <el-tag v-if="isPlateMatched === true" size="small" type="success" effect="plain">一致</el-tag>
            <el-tag v-else-if="isPlateMatched === false" size="small" type="warning" effect="plain">有差异</el-tag>
          </div>
          <div class="flex items-center gap-2 pl-3 border-l border-border-subtle">
            <span class="text-muted-foreground">复核价值分</span>
            <strong class="text-foreground text-lg font-semibold tracking-[-0.02em] ui-tabular">
              {{ formatScore(detail.reviewValueScore) }}
            </strong>
          </div>
        </div>
      </div>

      <div
        v-if="detail"
        class="flex flex-wrap items-center justify-between gap-x-5 gap-y-1 text-xs text-muted-foreground ui-tabular"
      >
        <div class="flex flex-wrap items-center gap-x-4 gap-y-1 min-w-0">
          <span class="truncate max-w-full">
            路段：<span class="text-secondary-foreground font-medium">{{ detail.locationText }}</span>（{{ formatDistrictLabel(detail.districtCode) }}）
          </span>
          <span class="hidden sm:inline text-border" aria-hidden="true">|</span>
          <span>
            拍摄区间：<span class="font-mono text-[11px] text-secondary-foreground">{{ formatDateTime(detail.captureStartTime) }} ~ {{ formatDateTime(detail.captureEndTime) }}</span>
          </span>
        </div>
        <div class="flex flex-wrap items-center gap-x-3 gap-y-1 shrink-0 text-[11px]">
          <span>媒体 <strong class="font-mono text-foreground">{{ detail.mediaList.length }}</strong> 件</span>
          <span>瑕疵 <strong class="font-mono" :class="detail.defects.length > 0 ? 'text-warning' : 'text-success'">{{ detail.defects.length }}</strong> 项</span>
          <span v-if="detail.systemSuggestion" class="text-secondary-foreground">
            {{ getSuggestionLabel(detail.systemSuggestion) }}
          </span>
        </div>
      </div>
    </div>

    <el-alert v-if="errorText" :title="errorText" type="error" show-icon :closable="false" />

    <el-alert
      v-if="authStore.isAdmin"
      data-testid="admin-readonly-banner"
      title="系统管理员只读巡检视图：依据人工终审红线，管理员严禁领取或代签终审意见，相关签发操作已隐藏。"
      type="warning"
      show-icon
      :closable="false"
    />

    <div
      v-if="detail"
      class="grid grid-cols-1 lg:grid-cols-12 gap-4 items-start"
      :class="
        compareMode && activeMedia?.mediaType === 'PHOTO'
          ? 'xl:grid-cols-[minmax(0,1.72fr)_minmax(268px,0.8fr)_minmax(276px,0.8fr)]'
          : 'xl:grid-cols-[minmax(0,1.45fr)_minmax(288px,0.9fr)_minmax(288px,0.85fr)]'
      "
    >
      <section class="lg:col-span-7 xl:col-span-1 ui-surface rounded-xl overflow-hidden flex flex-col min-w-0">
        <div class="px-4 py-3 border-b border-border-subtle flex flex-wrap items-center justify-between gap-2.5">
          <div class="flex items-center gap-2.5 flex-wrap">
            <span class="text-sm font-semibold text-foreground">原始证据与双层叠加视图</span>
            <el-radio-group
              v-if="photoMediaList.length >= 2 && activeMedia?.mediaType === 'PHOTO'"
              v-model="compareMode"
              size="small"
            >
              <el-radio-button :value="false">单图精览</el-radio-button>
              <el-radio-button :value="true">双图对比</el-radio-button>
            </el-radio-group>
          </div>

          <div class="flex items-center gap-3 text-xs text-foreground">
            <label class="inline-flex items-center gap-1.5 cursor-pointer select-none">
              <el-switch v-model="showVisionLayer" size="small" data-testid="toggle-vision-layer" />
              <span>YOLOX 要素框</span>
            </label>
            <label class="inline-flex items-center gap-1.5 cursor-pointer select-none">
              <el-switch v-model="showDefectLayer" size="small" data-testid="toggle-defect-layer" />
              <span>瑕疵告警框</span>
            </label>
          </div>
        </div>

        <div v-if="activeMedia" class="p-3.5 flex flex-col gap-3">
          <div
            v-if="compareMode && activeMedia.mediaType === 'PHOTO' && secondaryMedia"
            class="grid grid-cols-1 sm:grid-cols-2 gap-3"
            data-testid="dual-compare-container"
          >
            <div class="flex flex-col gap-1.5 min-w-0">
              <div class="h-7 flex items-center text-xs font-medium text-muted-foreground truncate">
                {{ activeMedia.originalFilename }}
              </div>
              <BboxOverlay
                :src="resolveMediaUrl(activeMedia.accessUrl)"
                :alt="activeMedia.originalFilename"
                :media-id="activeMedia.id"
                :vision-annotations="activeMedia.visionAnnotations"
                :defects="detail.defects"
                :show-vision-layer="showVisionLayer"
                :show-defect-layer="showDefectLayer"
                :highlighted-defect-id="highlightedDefectId"
                compact
              />
            </div>
            <div class="flex flex-col gap-1.5 min-w-0">
              <div class="h-7 flex items-center justify-between gap-2">
                <span class="text-xs font-medium text-muted-foreground shrink-0">对比图</span>
                <el-select v-model="secondaryMediaId" size="small" class="!w-40">
                  <el-option
                    v-for="p in photoMediaList"
                    :key="p.id"
                    :label="p.originalFilename"
                    :value="p.id"
                    :disabled="p.id === activeMedia?.id"
                  />
                </el-select>
              </div>
              <BboxOverlay
                :src="resolveMediaUrl(secondaryMedia.accessUrl)"
                :alt="secondaryMedia.originalFilename"
                :media-id="secondaryMedia.id"
                :vision-annotations="secondaryMedia.visionAnnotations"
                :defects="detail.defects"
                :show-vision-layer="showVisionLayer"
                :show-defect-layer="showDefectLayer"
                :highlighted-defect-id="highlightedDefectId"
                compact
              />
            </div>
          </div>

          <div v-else-if="activeMedia.mediaType === 'PHOTO'">
            <BboxOverlay
              :src="resolveMediaUrl(activeMedia.accessUrl)"
              :alt="activeMedia.originalFilename"
              :media-id="activeMedia.id"
              :vision-annotations="activeMedia.visionAnnotations"
              :defects="detail.defects"
              :show-vision-layer="showVisionLayer"
              :show-defect-layer="showDefectLayer"
              :highlighted-defect-id="highlightedDefectId"
            />
          </div>

          <div v-else class="flex flex-col gap-3">
            <div
              v-if="activeMedia.keyframes.length > 0"
              class="flex flex-wrap items-center justify-between gap-2"
            >
              <div class="flex items-center flex-wrap gap-1.5">
                <el-button
                  v-for="kf in activeMedia.keyframes"
                  :key="kf.index"
                  size="small"
                  :type="activeKeyframeIndex === kf.index ? 'primary' : 'default'"
                  data-testid="keyframe-jump-btn"
                  class="ui-tabular !ml-0 !px-2.5"
                  @click="jumpToKeyframe(kf.index, kf.timestampSec)"
                >
                  第 {{ kf.index + 1 }} 帧 ({{ kf.timestampSec.toFixed(1) }}s)
                </el-button>
              </div>

              <el-radio-group v-model="videoViewMode" size="small">
                <el-radio-button value="split">双显</el-radio-button>
                <el-radio-button value="keyframe">关键帧</el-radio-button>
                <el-radio-button value="video">视频</el-radio-button>
              </el-radio-group>
            </div>

            <div
              class="grid gap-3 items-stretch"
              :class="
                activeMedia.keyframes.length > 0 && videoViewMode === 'split'
                  ? 'grid-cols-1 md:grid-cols-2'
                  : 'grid-cols-1'
              "
            >
              <div
                v-show="activeMedia.keyframes.length === 0 || videoViewMode !== 'keyframe'"
                class="flex flex-col gap-1.5 min-w-0"
              >
                <span v-if="activeMedia.keyframes.length > 0 && videoViewMode === 'split'" class="text-[11px] font-medium text-muted-foreground">
                  原始视频播放
                </span>
                <div class="flex-1 min-h-52 bg-surface-media border border-surface-media-border rounded-xl overflow-hidden flex items-center justify-center">
                  <video
                    ref="videoRef"
                    data-testid="evidence-video-player"
                    controls
                    preload="metadata"
                    :src="resolveMediaUrl(activeMedia.accessUrl)"
                    class="w-full h-full max-h-80 object-contain"
                  />
                </div>
              </div>

              <div
                v-if="activeKeyframe"
                v-show="videoViewMode !== 'video'"
                class="flex flex-col gap-1.5 min-w-0"
              >
                <span v-if="videoViewMode === 'split'" class="text-[11px] font-medium text-muted-foreground ui-tabular">
                  关键帧视觉叠加 · 第 {{ activeKeyframe.index + 1 }} 帧 ({{ activeKeyframe.timestampSec.toFixed(1) }}s)
                </span>
                <div class="flex-1 flex">
                  <BboxOverlay
                    :src="resolveMediaUrl(activeKeyframe.url)"
                    :alt="`关键帧 ${activeKeyframe.index + 1}`"
                    :media-id="activeMedia.id"
                    :keyframe-index="activeKeyframe.index"
                    :vision-annotations="activeMedia.visionAnnotations"
                    :defects="detail.defects"
                    :show-vision-layer="showVisionLayer"
                    :show-defect-layer="showDefectLayer"
                    :highlighted-defect-id="highlightedDefectId"
                    :compact="videoViewMode === 'split'"
                  />
                </div>
              </div>
            </div>
          </div>

          <div class="flex items-center gap-2 overflow-x-auto pb-0.5">
            <button
              v-for="m in detail.mediaList"
              :key="m.id"
              type="button"
              class="ui-press px-2 py-1.5 rounded-lg border text-xs shrink-0 inline-flex items-center gap-2 cursor-pointer"
              :class="
                activeMedia.id === m.id
                  ? 'border-border-hover bg-card-elevated text-foreground font-medium'
                  : 'border-border-subtle bg-transparent text-muted-foreground hover:border-border hover:text-foreground'
              "
              @click="selectMedia(m)"
            >
              <img
                v-if="m.mediaType === 'PHOTO'"
                :src="resolveMediaUrl(m.accessUrl)"
                :alt="m.originalFilename"
                class="size-7 rounded object-cover bg-surface-media shrink-0"
              />
              <span
                v-else
                class="size-7 rounded bg-warning-muted text-warning-muted-foreground text-[10px] font-semibold inline-flex items-center justify-center shrink-0"
              >
                影
              </span>
              <span class="max-w-36 truncate">{{ m.originalFilename }}</span>
            </button>
          </div>
        </div>

        <dl
          v-if="activeMedia"
          class="px-4 py-3 border-t border-border-subtle bg-muted/40 text-xs flex flex-col gap-2.5 ui-tabular"
        >
          <div class="grid grid-cols-2 sm:grid-cols-[minmax(0,0.75fr)_minmax(0,0.85fr)_minmax(0,1.45fr)_minmax(0,0.95fr)] gap-3">
            <div class="flex flex-col gap-0.5 min-w-0">
              <dt class="text-[11px] text-muted-foreground">文件大小</dt>
              <dd class="font-mono text-foreground font-medium truncate">{{ formatFileSize(activeMedia.fileSize) }}</dd>
            </div>
            <div class="flex flex-col gap-0.5 min-w-0">
              <dt class="text-[11px] text-muted-foreground">分辨率</dt>
              <dd class="font-mono text-foreground font-medium truncate">{{ activeMedia.width || '-' }}×{{ activeMedia.height || '-' }}</dd>
            </div>
            <div class="flex flex-col gap-0.5 min-w-0">
              <dt class="text-[11px] text-muted-foreground">拍摄时间</dt>
              <dd class="font-mono text-foreground truncate" :title="formatDateTime(activeMedia.exifCaptureTime)">
                {{ formatDateTime(activeMedia.exifCaptureTime) }}
              </dd>
            </div>
            <div class="flex flex-col gap-0.5 min-w-0">
              <dt class="text-[11px] text-muted-foreground">设备型号</dt>
              <dd class="text-foreground truncate" :title="activeMedia.cameraModel || '-'">{{ activeMedia.cameraModel || '-' }}</dd>
            </div>
          </div>
          <div class="flex items-center justify-between gap-3 pt-2 border-t border-border-subtle min-w-0">
            <div class="flex items-center gap-2 min-w-0" :title="activeMedia.sha256Hash">
              <dt class="text-[11px] text-muted-foreground shrink-0">SHA-256</dt>
              <dd class="font-mono text-[11px] text-secondary-foreground truncate">{{ activeMedia.sha256Hash }}</dd>
            </div>
            <button
              v-if="activeMedia.sha256Hash"
              type="button"
              class="ui-press text-[11px] font-medium text-muted-foreground hover:text-foreground px-2 py-0.5 rounded border border-border-subtle hover:border-border bg-card shrink-0 cursor-pointer"
              @click="copySha256(activeMedia.sha256Hash)"
            >
              {{ hashCopied ? '已复制' : '复制' }}
            </button>
          </div>
        </dl>
      </section>

      <section class="lg:col-span-5 xl:col-span-1 ui-surface rounded-xl divide-y divide-border-subtle overflow-hidden min-w-0">
        <div class="p-4 flex flex-col gap-3">
          <div class="flex items-center justify-between gap-2">
            <h3 class="text-sm font-semibold text-foreground">四维复核价值评估</h3>
            <span class="font-mono text-xs text-muted-foreground ui-tabular">综合 {{ formatScore(detail.reviewValueScore) }}</span>
          </div>
          <div class="grid grid-cols-2 gap-x-5 gap-y-3 text-xs">
            <div class="flex flex-col gap-1.5">
              <div class="flex items-center justify-between gap-2">
                <span class="text-muted-foreground">证据完整性</span>
                <span class="font-mono text-sm font-semibold text-foreground ui-tabular">{{ formatScore(detail.completenessScore) }}</span>
              </div>
              <div class="ui-micro-track">
                <div class="h-full rounded-full bg-success" :style="{ width: `${clampPct(detail.completenessScore)}%` }" />
              </div>
            </div>
            <div class="flex flex-col gap-1.5">
              <div class="flex items-center justify-between gap-2">
                <span class="text-muted-foreground">瑕疵扣分</span>
                <span class="font-mono text-sm font-semibold text-foreground ui-tabular">{{ formatScore(detail.defectPenalty) }}</span>
              </div>
              <div class="ui-micro-track">
                <div class="h-full rounded-full bg-destructive" :style="{ width: `${clampPct(detail.defectPenalty)}%` }" />
              </div>
            </div>
            <div class="flex flex-col gap-1.5">
              <div class="flex items-center justify-between gap-2">
                <span class="text-muted-foreground">视觉可信度</span>
                <span class="font-mono text-sm font-semibold text-foreground ui-tabular">{{ formatScore(detail.visionConfidence) }}</span>
              </div>
              <div class="ui-micro-track">
                <div class="h-full rounded-full bg-signal" :style="{ width: `${clampPct(detail.visionConfidence)}%` }" />
              </div>
            </div>
            <div class="flex flex-col gap-1.5">
              <div class="flex items-center justify-between gap-2">
                <span class="text-muted-foreground">区域热点指数</span>
                <span class="font-mono text-sm font-semibold text-foreground ui-tabular">{{ formatScore(detail.hotspotScore) }}</span>
              </div>
              <div class="ui-micro-track">
                <div class="h-full rounded-full bg-warning" :style="{ width: `${clampPct(detail.hotspotScore)}%` }" />
              </div>
            </div>
          </div>
        </div>

        <div class="p-4 flex flex-col gap-2.5">
          <div class="flex items-center justify-between gap-2">
            <h3 class="text-sm font-semibold text-foreground">结构化瑕疵列表（{{ detail.defects.length }}）</h3>
            <span v-if="detail.defects.length > 0" class="text-[11px] text-muted-foreground">点击联动切图高亮</span>
          </div>

          <div
            v-if="detail.defects.length === 0"
            class="px-3 py-2.5 rounded-lg bg-success-muted border border-success-border flex items-center gap-2 text-xs text-success-muted-foreground"
          >
            <svg aria-hidden="true" viewBox="0 0 24 24" class="size-4 shrink-0" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
              <circle cx="12" cy="12" r="9" />
              <path d="M9 12l2 2 4-4" />
            </svg>
            <span>零瑕疵命中，证据形式与视觉质检均达标</span>
          </div>

          <div v-else class="flex flex-col gap-2 max-h-60 overflow-y-auto pr-0.5">
            <button
              v-for="defect in detail.defects"
              :key="defect.id"
              type="button"
              data-testid="defect-item-btn"
              class="ui-press w-full text-left p-2.5 rounded-lg border cursor-pointer flex flex-col gap-1"
              :class="
                highlightedDefectId === defect.id
                  ? 'border-destructive bg-destructive-muted text-destructive-muted-foreground'
                  : 'border-border-subtle bg-muted/55 text-foreground hover:border-border-hover hover:bg-muted'
              "
              @click="handleDefectClick(defect)"
            >
              <div class="flex items-center justify-between gap-2 flex-wrap">
                <div class="flex items-center gap-1.5">
                  <el-tag size="small" :type="getSeverityMeta(defect.severity).type">
                    {{ getSeverityMeta(defect.severity).label }}
                  </el-tag>
                  <span class="text-xs font-semibold">{{ defect.defectName }}</span>
                </div>
                <el-tag v-if="defect.bbox" size="small" type="danger" effect="plain">可定位框</el-tag>
              </div>
              <div
                class="text-xs leading-relaxed"
                :class="highlightedDefectId === defect.id ? 'text-destructive-muted-foreground' : 'text-secondary-foreground'"
              >
                {{ defect.detailMessage }}
              </div>
              <div
                class="text-[11px] flex items-center justify-between gap-2 flex-wrap ui-tabular"
                :class="highlightedDefectId === defect.id ? 'text-destructive-muted-foreground/90' : 'text-muted-foreground'"
              >
                <span class="font-mono">{{ getSourceLabel(defect.source) }} · {{ defect.defectCode }}</span>
                <div class="flex items-center gap-2">
                  <span v-if="defect.confidence != null">置信度 {{ formatDefectConfidence(defect.confidence) }}</span>
                  <span v-if="defect.ruleBasis">{{ defect.ruleBasis }}</span>
                </div>
              </div>
            </button>
          </div>
        </div>

        <div class="p-4 flex flex-col gap-3">
          <div class="flex items-center justify-between flex-wrap gap-2">
            <h3 class="text-sm font-semibold text-foreground">规范化预审摘要与条文依据</h3>
            <div v-if="detail.opinion" class="flex items-center gap-1.5">
              <el-tag
                size="small"
                :type="detail.opinion.generationMode === 'BACKEND_FALLBACK' ? 'warning' : 'success'"
                :title="detail.opinion.generationMode"
              >
                {{ getGenerationModeLabel(detail.opinion.generationMode) }}
              </el-tag>
              <el-tag v-if="detail.opinion.guardTriggered" size="small" type="danger">守卫已兜底</el-tag>
            </div>
          </div>

          <el-alert
            :title="complianceDisclaimer"
            type="info"
            show-icon
            :closable="false"
          />

          <div v-if="detail.opinion" class="flex flex-col gap-3">
            <div class="p-3 rounded-lg bg-muted/55 text-xs text-foreground leading-relaxed">
              {{ displaySummaryText }}
            </div>

            <div
              v-if="safeReasoningHtml"
              data-testid="opinion-markdown"
              class="markdown-body text-xs border-t border-border-subtle pt-2.5"
              v-html="safeReasoningHtml"
            />

            <div v-if="detail.opinion.citedClauses.length > 0" class="flex flex-wrap gap-1.5">
              <el-tag
                v-for="clause in detail.opinion.citedClauses"
                :key="clause.clauseCode"
                size="small"
                effect="plain"
              >
                《{{ clause.regulationName }}》{{ clause.articleNo }}
              </el-tag>
            </div>

            <div
              v-if="authStore.isAdmin && detail.opinion.officerRevisedText"
              class="pt-2.5 border-t border-border-subtle flex flex-col gap-1.5"
            >
              <span class="text-xs font-semibold text-foreground">民警终审修订意见（只读）</span>
              <div class="p-2.5 rounded-lg bg-muted/55 text-xs text-secondary-foreground whitespace-pre-wrap leading-relaxed">
                {{ detail.opinion.officerRevisedText }}
              </div>
            </div>
          </div>
          <p v-else class="py-4 text-center text-xs text-muted-foreground">暂无预审摘要</p>
        </div>
      </section>

      <aside
        class="lg:col-span-12 xl:col-span-1 xl:sticky xl:top-19 xl:max-h-[calc(100dvh-5.75rem)] xl:overflow-y-auto grid grid-cols-1 gap-3 min-w-0"
        :class="authStore.isOfficer ? 'md:grid-cols-2 xl:grid-cols-1' : ''"
      >
        <section
          v-if="authStore.isOfficer"
          data-testid="officer-signoff-panel"
          class="ui-surface rounded-xl overflow-hidden flex flex-col min-w-0"
        >
          <div class="px-4 py-3 border-b border-border-subtle flex items-center justify-between gap-2">
            <h3 class="text-sm font-semibold text-foreground">人工终审签发</h3>
            <span class="text-[11px] font-mono text-muted-foreground px-1.5 py-0.5 rounded bg-muted ui-tabular">
              v{{ detail.version }}
            </span>
          </div>

          <div v-if="canSignoff" class="p-4 flex flex-col gap-3">
            <div class="px-3 py-2 rounded-lg bg-muted/60 flex items-center justify-between gap-2 flex-wrap text-xs ui-tabular">
              <span class="font-semibold text-foreground">{{ authStore.user?.realName }}</span>
              <span class="font-mono text-muted-foreground">警号 {{ authStore.user?.badgeNo }} · 乐观锁</span>
            </div>

            <div class="flex flex-col gap-2">
              <div class="flex items-center justify-between gap-2">
                <span class="text-xs font-semibold text-foreground">民警复核修订意见</span>
                <span class="text-[11px] text-muted-foreground">退回 / 不予采纳必填</span>
              </div>

              <div class="flex flex-wrap gap-1.5">
                <button
                  v-for="phrase in quickPhrases"
                  :key="phrase"
                  type="button"
                  :title="phrase"
                  class="ui-press text-[11px] px-2 py-0.5 rounded-full bg-muted text-secondary-foreground border border-border-subtle hover:border-border-hover hover:text-foreground hover:bg-card-elevated cursor-pointer"
                  @click="appendPhrase(phrase)"
                >
                  + {{ phrase.slice(0, 12) }}…
                </button>
              </div>

              <el-input
                v-model="revisedOpinionText"
                data-testid="revised-opinion-input"
                class="ui-textarea-xs"
                type="textarea"
                :rows="4"
                maxlength="2000"
                show-word-limit
                placeholder="请输入或修订人工复核意见（仅本人持单审核民警可编辑）"
              />
            </div>

            <div class="flex flex-col gap-2 pt-1">
              <el-button
                type="primary"
                size="large"
                class="w-full !ml-0 ui-btn-split"
                data-testid="signoff-adopt-btn"
                @click="requestSignoff('ADOPTED')"
              >
                <span class="w-full inline-flex items-center justify-between gap-2">
                  <span class="inline-flex items-center gap-2">
                    <span class="ui-status-dot bg-success" aria-hidden="true" />
                    <span>采信通过</span>
                  </span>
                  <kbd class="ui-kbd">Alt+1</kbd>
                </span>
              </el-button>

              <button
                type="button"
                data-testid="signoff-return-btn"
                class="ui-press w-full h-[var(--control-lg)] px-4 rounded-lg border border-warning-border bg-warning-muted text-warning-muted-foreground hover:border-warning text-[13px] font-medium inline-flex items-center justify-between gap-2 cursor-pointer"
                @click="requestSignoff('RETURNED_FOR_CORRECTION')"
              >
                <span class="inline-flex items-center gap-2">
                  <span class="ui-status-dot bg-warning" aria-hidden="true" />
                  <span>退回补正</span>
                </span>
                <kbd class="ui-kbd">Alt+2</kbd>
              </button>

              <button
                type="button"
                data-testid="signoff-reject-btn"
                class="ui-press w-full h-[var(--control-lg)] px-4 rounded-lg border border-destructive-border bg-destructive-muted text-destructive-muted-foreground hover:border-destructive text-[13px] font-medium inline-flex items-center justify-between gap-2 cursor-pointer"
                @click="requestSignoff('REJECTED')"
              >
                <span class="inline-flex items-center gap-2">
                  <span class="ui-status-dot bg-destructive" aria-hidden="true" />
                  <span>不予采纳</span>
                </span>
                <kbd class="ui-kbd">Alt+3</kbd>
              </button>
            </div>

            <div class="pt-2 border-t border-border-subtle">
              <el-button text class="w-full" @click="handleReleaseCurrent">释放持单退回队列</el-button>
            </div>
          </div>

          <div v-else-if="canClaim" class="p-4 flex flex-col gap-3">
            <p class="text-xs text-muted-foreground leading-relaxed">
              该案件当前处于待复核队列（QUEUED），领取持单后即可修订复核意见并执行人工终审签发。
            </p>
            <el-button
              type="primary"
              size="large"
              class="w-full"
              data-testid="workbench-claim-btn"
              :loading="claiming"
              @click="handleClaimCurrent"
            >
              领取案件并开始复核
            </el-button>
            <div class="pt-3 border-t border-border-subtle flex flex-col gap-1.5">
              <div class="flex items-center justify-between gap-2 text-xs">
                <span class="font-medium text-secondary-foreground">复核意见草稿</span>
                <span class="text-[11px] text-muted-foreground">领单后可编辑</span>
              </div>
              <el-input
                v-model="revisedOpinionText"
                data-testid="revised-opinion-input"
                class="ui-textarea-xs"
                type="textarea"
                :rows="3"
                disabled
                placeholder="领单后可在此修订人工复核意见"
              />
            </div>
          </div>

          <div v-else class="p-4 flex flex-col gap-2.5 text-xs text-muted-foreground">
            <div v-if="detail.finalDecision" class="p-3 rounded-lg bg-muted/60 flex flex-col gap-1.5">
              <div class="flex items-center justify-between gap-2 flex-wrap">
                <span class="text-secondary-foreground font-medium">终审签发结论</span>
                <el-tag size="small" :type="getDecisionMeta(detail.finalDecision).type">
                  {{ getDecisionMeta(detail.finalDecision).label }}
                </el-tag>
              </div>
              <div class="font-mono text-[11px] ui-tabular">签发时间：{{ formatDateTime(detail.signedAt) }}</div>
            </div>
            <div v-else class="leading-relaxed">
              当前案件非您本人持单或未处于可签发状态，签发按钮已锁定。
            </div>
            <div v-if="revisedOpinionText.trim()" class="pt-2 border-t border-border-subtle flex flex-col gap-1">
              <span class="text-[11px] font-medium text-secondary-foreground">复核意见记录</span>
              <div class="p-2.5 rounded-lg bg-muted/45 text-foreground/90 whitespace-pre-wrap leading-relaxed max-h-36 overflow-y-auto">
                {{ revisedOpinionText }}
              </div>
            </div>
          </div>
        </section>

        <section class="ui-surface rounded-xl overflow-hidden flex flex-col min-w-0">
          <div class="px-4 py-3 border-b border-border-subtle flex items-center justify-between gap-2">
            <h3 class="text-sm font-semibold text-foreground">不可篡改签发审计日志</h3>
            <span class="text-xs font-mono text-muted-foreground ui-tabular">{{ detail.signoffLogs.length }} 条</span>
          </div>

          <div
            v-if="detail.signoffLogs.length === 0"
            class="px-4 py-6 flex flex-col items-center justify-center gap-1.5 text-center text-xs text-muted-foreground"
          >
            <svg aria-hidden="true" viewBox="0 0 24 24" class="size-5 opacity-60" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round">
              <circle cx="12" cy="12" r="9" />
              <path d="M12 7v5l3 2" />
            </svg>
            <span>暂无流转日志</span>
            <span class="text-[11px] text-muted-foreground/80">领单、释放或签发后自动写入审计记录</span>
          </div>

          <ol v-else class="p-4 flex flex-col gap-3 max-h-80 xl:max-h-96 overflow-y-auto">
            <li
              v-for="(log, idx) in detail.signoffLogs"
              :key="log.id"
              class="relative pl-5"
            >
              <span
                aria-hidden="true"
                class="absolute left-0.5 top-1.5 size-2.5 rounded-full border-2 border-card"
                :class="log.action === 'SIGN_OFF' ? 'bg-primary' : 'bg-muted-foreground'"
              />
              <span
                v-if="idx < detail.signoffLogs.length - 1"
                aria-hidden="true"
                class="absolute left-[6px] top-4 -bottom-3 w-px bg-border"
              />
              <div
                class="text-xs flex flex-col gap-1"
                :class="idx < detail.signoffLogs.length - 1 ? 'pb-3 border-b border-border-subtle' : ''"
              >
                <div class="flex items-center justify-between gap-2 flex-wrap">
                  <span class="font-semibold text-foreground">{{ getReviewActionLabel(log.action) }}</span>
                  <el-tag v-if="log.decision" size="small" :type="getDecisionMeta(log.decision).type">
                    {{ getDecisionMeta(log.decision).label }}
                  </el-tag>
                </div>
                <div class="text-secondary-foreground">
                  {{ log.officerName }}
                  <span v-if="log.officerBadgeNo" class="text-muted-foreground font-mono ui-tabular">（警号 {{ log.officerBadgeNo }}）</span>
                </div>
                <div class="text-[11px] font-mono text-muted-foreground ui-tabular">{{ formatDateTime(log.operatedAt) }}</div>
                <div
                  v-if="log.evidenceHashSnapshot"
                  class="text-[11px] text-muted-foreground font-mono truncate"
                  :title="log.evidenceHashSnapshot"
                >
                  证据哈希：{{ log.evidenceHashSnapshot.slice(0, 12) }}{{ log.evidenceHashSnapshot.length > 12 ? '...' : '' }}
                </div>
                <div v-if="log.opinionSnapshot" class="text-foreground/90 bg-muted/50 rounded-md px-2.5 py-1.5 mt-0.5 whitespace-pre-wrap leading-relaxed">
                  {{ log.opinionSnapshot }}
                </div>
              </div>
            </li>
          </ol>
        </section>
      </aside>
    </div>

    <el-dialog v-model="signoffDialogVisible" title="人工终审签发二次确认" width="480px">
      <div v-if="detail" class="flex flex-col gap-3 text-sm">
        <dl class="p-3.5 rounded-lg bg-muted border border-border flex flex-col gap-2 text-xs ui-tabular">
          <div class="flex items-center justify-between gap-2">
            <dt class="text-muted-foreground">证据包编号</dt>
            <dd class="font-mono font-medium text-foreground">{{ detail.packageNo }}</dd>
          </div>
          <div class="flex items-center justify-between gap-2">
            <dt class="text-muted-foreground">签发民警</dt>
            <dd class="font-semibold text-foreground">{{ authStore.user?.realName }}（警号 {{ authStore.user?.badgeNo }}）</dd>
          </div>
          <div class="flex items-center justify-between gap-2">
            <dt class="text-muted-foreground">终审结论</dt>
            <dd>
              <el-tag :type="getDecisionMeta(pendingDecision).type" effect="dark">
                {{ getDecisionMeta(pendingDecision).label }}
              </el-tag>
            </dd>
          </div>
        </dl>
        <div class="flex flex-col gap-1">
          <div class="text-xs font-medium text-muted-foreground">复核意见快照</div>
          <div class="p-3 rounded-lg border border-border bg-card text-xs text-foreground whitespace-pre-wrap max-h-36 overflow-y-auto leading-relaxed">
            {{ revisedOpinionText.trim() || '（沿用系统预审摘要）' }}
          </div>
        </div>
        <el-alert
          type="warning"
          title="确认签发后将写入不可篡改的审签日志，且无法撤销。"
          show-icon
          :closable="false"
        />
      </div>
      <template #footer>
        <el-button @click="signoffDialogVisible = false">取消</el-button>
        <el-button
          type="primary"
          data-testid="confirm-signoff-btn"
          :loading="signing"
          @click="confirmSignoff"
        >
          确认签发
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>
