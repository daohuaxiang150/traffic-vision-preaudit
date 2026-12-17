<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getCitizenPackageDetailApi } from '@/api/citizen'
import { ApiError } from '@/api/http'
import type { CitizenPackageDetail } from '@/types/api'
import { formatDateTime, formatFileSize, getSeverityMeta, getStatusMeta, resolveMediaUrl } from '@/utils/format'
import { useAdminRegions } from '@/utils/regions'

const route = useRoute()
const router = useRouter()
const { ensureLoaded, formatDistrictLabel } = useAdminRegions()

const loading = ref(false)
const jumpingDuplicate = ref(false)
const detail = ref<CitizenPackageDetail | null>(null)
const errorText = ref('')
let loadSeq = 0

const lifecycleSteps = computed(() => {
  const status = detail.value?.status
  const stageIdx = (() => {
    switch (status) {
      case 'UPLOADED':
        return 0
      case 'DUPLICATE_BLOCKED':
        return 0
      case 'METADATA_PARSED':
      case 'RULE_CHECKED':
      case 'PREAUDIT_COMPLETED':
      case 'PREAUDIT_FAILED':
        return 1
      case 'QUEUED':
      case 'REVIEWING':
        return 2
      case 'ADOPTED':
      case 'RETURNED_FOR_CORRECTION':
      case 'REJECTED':
        return 3
      default:
        return 0
    }
  })()

  const finalLabel =
    status === 'ADOPTED'
      ? '已采信通过'
      : status === 'RETURNED_FOR_CORRECTION'
        ? '已退回补正'
        : status === 'REJECTED'
          ? '不予采纳'
          : '人工终审结论'

  const items = [
    { key: 'upload', label: status === 'DUPLICATE_BLOCKED' ? '重复拦截' : '证据已上传' },
    { key: 'preaudit', label: status === 'PREAUDIT_FAILED' ? '预审异常' : '形式与视觉预检' },
    { key: 'review', label: status === 'REVIEWING' ? '民警复核中' : '待人工复核' },
    { key: 'final', label: finalLabel }
  ]

  return items.map((item, idx) => {
    const isTerminalWarn =
      (idx === 0 && status === 'DUPLICATE_BLOCKED') ||
      (idx === 3 && status === 'RETURNED_FOR_CORRECTION')
    const isTerminalError =
      (idx === 1 && status === 'PREAUDIT_FAILED') ||
      (idx === 3 && status === 'REJECTED')
    const state = isTerminalError
      ? 'error'
      : isTerminalWarn
        ? 'warning'
        : idx < stageIdx || (idx === 3 && status === 'ADOPTED')
          ? 'done'
          : idx === stageIdx
            ? 'active'
            : 'pending'
    return { ...item, index: idx + 1, state }
  })
})

async function fetchDetail() {
  const id = String(route.params.id || '')
  if (!id) {
    return
  }
  const seq = ++loadSeq
  loading.value = true
  errorText.value = ''
  try {
    const res = await getCitizenPackageDetailApi(id)
    if (seq !== loadSeq) {
      return
    }
    detail.value = res
  } catch (err) {
    if (seq !== loadSeq) {
      return
    }
    detail.value = null
    if (err instanceof ApiError && (err.httpStatus === 403 || err.code === 'FORBIDDEN')) {
      errorText.value = '该证据包属于其他举报人，您无权查看详情'
    } else {
      errorText.value = err instanceof ApiError ? err.message : '加载证据包详情失败'
    }
    ElMessage.error(errorText.value)
  } finally {
    if (seq === loadSeq) {
      loading.value = false
    }
  }
}

async function openDuplicateOriginal(targetId: string) {
  if (!targetId || jumpingDuplicate.value) {
    return
  }
  jumpingDuplicate.value = true
  try {
    await getCitizenPackageDetailApi(targetId)
    await router.push(`/citizen/packages/${targetId}`)
  } catch (err) {
    if (err instanceof ApiError && (err.httpStatus === 403 || err.code === 'FORBIDDEN')) {
      ElMessage.warning('原证据包为他人提交的案件记录，出于隐私保护您无权查看详情')
    } else {
      ElMessage.error(err instanceof ApiError ? err.message : '无法打开关联原证据包')
    }
  } finally {
    jumpingDuplicate.value = false
  }
}

watch(
  () => route.params.id,
  () => {
    void fetchDetail()
  }
)

onMounted(() => {
  void ensureLoaded()
  void fetchDetail()
})
</script>

<template>
  <div v-loading="loading" class="max-w-5xl mx-auto flex flex-col gap-5">
    <div class="flex items-center justify-between flex-wrap gap-3 pb-4 border-b border-border-subtle">
      <div class="flex items-center gap-2.5 flex-wrap min-w-0">
        <el-button size="small" @click="router.push('/citizen/packages')">← 返回列表</el-button>
        <span v-if="detail" class="font-mono text-sm font-semibold text-foreground ui-tabular truncate">
          {{ detail.packageNo }}
        </span>
        <el-tag v-if="detail" :type="getStatusMeta(detail.status).type">
          {{ getStatusMeta(detail.status).label }}
        </el-tag>
      </div>
      <el-button size="small" @click="fetchDetail">刷新状态</el-button>
    </div>

    <el-alert v-if="errorText" :title="errorText" type="error" show-icon :closable="false" />

    <template v-if="detail">
      <ol
        aria-label="证据处理进度"
        class="grid grid-cols-2 sm:grid-cols-4 gap-px bg-border-subtle border border-border rounded-xl overflow-hidden text-xs"
      >
        <li v-for="step in lifecycleSteps" :key="step.key" class="bg-card px-4 py-3 flex items-center gap-2.5 min-w-0">
          <span
            class="size-5 rounded-full inline-flex items-center justify-center font-mono text-[11px] font-semibold ui-tabular shrink-0 border"
            :class="
              step.state === 'done'
                ? 'bg-success-muted text-success-muted-foreground border-success-border'
                : step.state === 'active'
                  ? 'bg-primary text-primary-foreground border-primary'
                  : step.state === 'warning'
                    ? 'bg-warning-muted text-warning-muted-foreground border-warning-border'
                    : step.state === 'error'
                      ? 'bg-destructive-muted text-destructive-muted-foreground border-destructive-border'
                      : 'bg-muted text-muted-foreground border-border'
            "
          >
            {{ step.index }}
          </span>
          <span
            class="truncate"
            :class="step.state === 'pending' ? 'text-muted-foreground' : 'font-medium text-foreground'"
          >
            {{ step.label }}
          </span>
        </li>
      </ol>

      <div
        v-if="detail.returnReason || detail.status === 'RETURNED_FOR_CORRECTION' || detail.status === 'REJECTED'"
        data-testid="citizen-return-reason"
        class="p-4 rounded-xl border flex flex-col gap-2"
        :class="
          detail.status === 'REJECTED'
            ? 'bg-destructive-muted border-destructive-border text-destructive-muted-foreground'
            : 'bg-warning-muted border-warning-border text-warning-muted-foreground'
        "
      >
        <div class="flex items-center gap-2 flex-wrap">
          <el-tag :type="detail.status === 'REJECTED' ? 'danger' : 'warning'" effect="dark">
            {{ detail.status === 'REJECTED' ? '不予采纳说明' : '退回补正说明' }}
          </el-tag>
          <span class="text-sm font-semibold">请根据以下具体原因补充或重新取证</span>
        </div>
        <p class="text-sm leading-relaxed whitespace-pre-wrap">
          {{ detail.returnReason || detail.statusRemark || '请核对下方瑕疵清单后重新提交合规证据。' }}
        </p>
      </div>

      <el-alert
        v-if="detail.isDuplicate"
        type="warning"
        show-icon
        :closable="false"
      >
        <template #title>
          <div class="flex items-center justify-between flex-wrap gap-2">
            <span>{{ detail.statusRemark || '该证据包被判定为重复提交记录' }}</span>
            <el-button
              v-if="detail.duplicateOfId"
              type="warning"
              size="small"
              plain
              data-testid="detail-duplicate-jump"
              :loading="jumpingDuplicate"
              @click="openDuplicateOriginal(detail.duplicateOfId)"
            >
              查看关联原证据包 ({{ detail.duplicateOfId }})
            </el-button>
          </div>
        </template>
      </el-alert>

      <el-card shadow="never">
        <template #header>
          <span class="text-sm font-semibold text-foreground">基础信息</span>
        </template>
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="申报车牌">
            <span class="ui-plate-badge text-xs">{{ detail.reportedPlate }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="识别车牌">
            <span class="font-mono ui-tabular">{{ detail.detectedPlate || '-' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="事发路段" :span="2">{{ detail.locationText }}</el-descriptions-item>
          <el-descriptions-item label="拍摄开始时间">{{ formatDateTime(detail.captureStartTime) }}</el-descriptions-item>
          <el-descriptions-item label="拍摄结束时间">{{ formatDateTime(detail.captureEndTime) }}</el-descriptions-item>
          <el-descriptions-item label="行政区划">{{ formatDistrictLabel(detail.districtCode) }}</el-descriptions-item>
          <el-descriptions-item label="GPS 坐标 (WGS-84)">
            <span v-if="detail.gpsLng != null && detail.gpsLat != null" class="font-mono ui-tabular">
              {{ detail.gpsLng }}, {{ detail.gpsLat }}
            </span>
            <span v-else>-</span>
          </el-descriptions-item>
          <el-descriptions-item label="提交时间">{{ formatDateTime(detail.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="状态备注">{{ detail.statusRemark || '-' }}</el-descriptions-item>
          <el-descriptions-item v-if="detail.description" label="补充说明" :span="2">
            {{ detail.description }}
          </el-descriptions-item>
        </el-descriptions>
      </el-card>

      <el-card shadow="never">
        <template #header>
          <div class="flex items-center justify-between gap-2">
            <span class="text-sm font-semibold text-foreground">形式与视觉瑕疵明细（{{ detail.defects.length }} 项）</span>
            <el-tag v-if="detail.defects.length === 0" size="small" type="success" effect="plain">零瑕疵</el-tag>
          </div>
        </template>
        <el-empty v-if="detail.defects.length === 0" description="当前未检出形式或视觉瑕疵" :image-size="56" />
        <div v-else class="flex flex-col gap-2.5" data-testid="citizen-defect-list">
          <div
            v-for="defect in detail.defects"
            :key="defect.id"
            class="p-3 rounded-lg border border-border bg-muted/60 flex flex-col gap-1.5"
          >
            <div class="flex items-center gap-2 flex-wrap">
              <el-tag size="small" :type="getSeverityMeta(defect.severity).type">
                {{ getSeverityMeta(defect.severity).label }}
              </el-tag>
              <span class="font-medium text-sm text-foreground">{{ defect.defectName }}</span>
              <span class="text-xs font-mono text-muted-foreground">{{ defect.defectCode }}</span>
            </div>
            <p class="text-sm text-muted-foreground leading-relaxed">{{ defect.detailMessage }}</p>
          </div>
        </div>
      </el-card>

      <el-card shadow="never">
        <template #header>
          <span class="text-sm font-semibold text-foreground">原始只读媒体材料（{{ detail.mediaList.length }} 件）</span>
        </template>
        <el-empty v-if="detail.mediaList.length === 0" description="暂无关联媒体文件" :image-size="56" />
        <div v-else class="grid grid-cols-1 md:grid-cols-2 gap-4">
          <div
            v-for="media in detail.mediaList"
            :key="media.id"
            class="border border-border rounded-lg p-3 bg-card flex flex-col gap-2.5"
          >
            <div class="flex items-center justify-between gap-2 text-xs">
              <span class="font-medium text-foreground truncate" :title="media.originalFilename">{{ media.originalFilename }}</span>
              <el-tag size="small" :type="media.mediaType === 'VIDEO' ? 'warning' : 'primary'" class="shrink-0">
                {{ media.mediaType === 'VIDEO' ? '视频' : '照片' }}
              </el-tag>
            </div>

            <div class="bg-surface-media border border-surface-media-border rounded-md overflow-hidden flex items-center justify-center min-h-[220px]">
              <img
                v-if="media.mediaType === 'PHOTO'"
                :src="resolveMediaUrl(media.accessUrl)"
                :alt="media.originalFilename"
                class="max-h-72 max-w-full object-contain"
              />
              <video
                v-else
                controls
                preload="metadata"
                :src="resolveMediaUrl(media.accessUrl)"
                class="max-h-72 w-full"
              />
            </div>

            <div class="text-xs text-muted-foreground flex flex-wrap gap-x-4 gap-y-1 ui-tabular">
              <span>大小：{{ formatFileSize(media.fileSize) }}</span>
              <span v-if="media.width && media.height">分辨率：{{ media.width }}×{{ media.height }}</span>
              <span v-if="media.durationSec != null">时长：{{ media.durationSec }}s</span>
              <span v-if="media.exifCaptureTime">拍摄时间：{{ formatDateTime(media.exifCaptureTime) }}</span>
            </div>
          </div>
        </div>
      </el-card>
    </template>
  </div>
</template>
