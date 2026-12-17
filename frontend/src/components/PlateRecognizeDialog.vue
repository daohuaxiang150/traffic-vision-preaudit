<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { PlateRecognizeCandidate, PlateRecognizeResponse } from '@/types/api'

export interface PhotoPreviewEntry {
  name: string
  previewUrl: string
}

export interface PlateConfirmPayload {
  plate: string
  originalDetectedPlate: string | null
  manuallyEdited: boolean
  confidence: number
}

const props = defineProps<{
  modelValue: boolean
  result: PlateRecognizeResponse | null
  photoPreviews: PhotoPreviewEntry[]
  currentPlate: string
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
  (e: 'confirm', payload: PlateConfirmPayload): void
}>()

const selectedIndex = ref(0)
const editablePlate = ref('')

const visible = computed({
  get: () => props.modelValue,
  set: (val: boolean) => emit('update:modelValue', val)
})

const candidates = computed<PlateRecognizeCandidate[]>(() => props.result?.candidates ?? [])

const selectedCandidate = computed<PlateRecognizeCandidate | null>(() => {
  if (candidates.value.length === 0) {
    return null
  }
  return candidates.value[selectedIndex.value] ?? candidates.value[0] ?? null
})

function normalizePlateText(raw: string): string {
  return raw.replace(/[\s·.\-\u2022\u30fb\uff0e\uff0d_]+/g, '').toUpperCase()
}

const isManuallyEdited = computed(() => {
  const candidate = selectedCandidate.value
  const current = normalizePlateText(editablePlate.value)
  if (!candidate || !current) {
    return false
  }
  return current !== normalizePlateText(candidate.plate)
})

const activePreviewUrl = computed<string>(() => {
  const candidate = selectedCandidate.value
  if (!candidate) {
    return ''
  }
  if (candidate.mediaType === 'VIDEO') {
    return candidate.framePreviewBase64 || ''
  }
  const byIndex = props.photoPreviews[candidate.sourceFileIndex]
  if (byIndex?.previewUrl) {
    return byIndex.previewUrl
  }
  const byName = props.photoPreviews.find((p) => p.name === candidate.sourceFileName)
  return byName?.previewUrl || ''
})

const canConfirm = computed(() => {
  const trimmed = editablePlate.value.trim()
  return trimmed.length > 0 && trimmed.length <= 32
})

function getConfidenceMeta(conf: number): { label: string; type: 'success' | 'warning' | 'danger' } {
  const pct = (conf * 100).toFixed(1)
  if (conf >= 0.85) {
    return { label: `高置信度 ${pct}%`, type: 'success' }
  }
  if (conf >= 0.65) {
    return { label: `中置信度 ${pct}%`, type: 'warning' }
  }
  return { label: `低置信度 ${pct}%`, type: 'danger' }
}

function formatSourceText(candidate: PlateRecognizeCandidate): string {
  if (candidate.mediaType === 'VIDEO') {
    const frameNo = candidate.keyframeIndex != null ? candidate.keyframeIndex + 1 : 1
    const ts = candidate.timestampSec != null ? ` (${candidate.timestampSec}s)` : ''
    return `${candidate.sourceFileName} · 视频第 ${frameNo} 帧${ts}`
  }
  return `${candidate.sourceFileName} · 照片`
}

function selectCandidate(index: number) {
  selectedIndex.value = index
  const candidate = candidates.value[index]
  if (candidate) {
    editablePlate.value = candidate.plate
  }
}

watch(
  () => [props.modelValue, props.result] as const,
  ([open, res]) => {
    if (!open) {
      return
    }
    selectedIndex.value = 0
    if (res?.recognized && res.candidates.length > 0) {
      editablePlate.value = res.candidates[0].plate
    } else if (res?.bestPlate) {
      editablePlate.value = res.bestPlate
    } else {
      editablePlate.value = props.currentPlate || ''
    }
  },
  { immediate: true }
)

function handleCancel() {
  visible.value = false
}

function handleConfirm() {
  const trimmed = editablePlate.value.trim().toUpperCase()
  if (!trimmed || trimmed.length > 32) {
    return
  }
  const candidate = selectedCandidate.value
  emit('confirm', {
    plate: trimmed,
    originalDetectedPlate: candidate?.plate ?? props.result?.bestPlate ?? null,
    manuallyEdited: isManuallyEdited.value || !candidate,
    confidence: candidate?.confidence ?? 0
  })
  visible.value = false
}
</script>

<template>
  <el-dialog
    v-model="visible"
    title="车牌号识别结果 — 请二次确认"
    width="680px"
    destroy-on-close
    data-testid="plate-recognize-dialog"
  >
    <div v-if="result" class="flex flex-col gap-4">
      <el-alert
        :type="result.recognized ? 'success' : result.degraded ? 'warning' : 'info'"
        :title="result.message"
        show-icon
        :closable="false"
      />

      <el-alert
        v-if="result.truncated"
        type="info"
        title="所选媒体总帧数超过单次预识别上限（15 帧），系统已按每件至少 1 帧的均匀策略采样识别。"
        show-icon
        :closable="false"
      />

      <div v-if="selectedCandidate" class="flex flex-col gap-3">
        <div
          v-if="activePreviewUrl"
          class="rounded-lg border border-surface-media-border bg-surface-media p-3 flex items-center justify-center"
        >
          <div class="relative inline-block max-w-full leading-none">
            <img
              :src="activePreviewUrl"
              :alt="selectedCandidate.sourceFileName"
              class="block max-h-56 max-w-full object-contain rounded"
            />
            <svg
              v-if="selectedCandidate.bbox"
              class="absolute inset-0 size-full pointer-events-none"
              viewBox="0 0 100 100"
              preserveAspectRatio="none"
            >
              <rect
                :x="selectedCandidate.bbox.x * 100"
                :y="selectedCandidate.bbox.y * 100"
                :width="selectedCandidate.bbox.w * 100"
                :height="selectedCandidate.bbox.h * 100"
                fill="rgba(15, 138, 95, 0.18)"
                stroke="#10b981"
                stroke-width="2"
                vector-effect="non-scaling-stroke"
              />
            </svg>
          </div>
        </div>

        <div class="flex items-center justify-between flex-wrap gap-2 text-xs text-muted-foreground bg-muted border border-border rounded-lg px-3 py-2">
          <span class="truncate" :title="formatSourceText(selectedCandidate)">
            识别来源：<strong class="text-foreground font-medium">{{ formatSourceText(selectedCandidate) }}</strong>
          </span>
          <el-tag size="small" :type="getConfidenceMeta(selectedCandidate.confidence).type" class="ui-tabular">
            {{ getConfidenceMeta(selectedCandidate.confidence).label }}
          </el-tag>
        </div>

        <div v-if="candidates.length > 1" class="flex flex-col gap-1.5">
          <div class="text-xs font-medium text-foreground">
            检测到 {{ candidates.length }} 个候选号牌（请选择涉事车辆号牌）：
          </div>
          <div class="flex flex-wrap gap-2">
            <button
              v-for="(item, idx) in candidates"
              :key="`${item.plate}-${item.sourceFileIndex}-${item.keyframeIndex ?? 'p'}`"
              type="button"
              :data-testid="`plate-candidate-${idx}`"
              class="ui-press px-3 py-2 rounded-lg border text-left cursor-pointer flex flex-col gap-0.5"
              :class="
                idx === selectedIndex
                  ? 'border-signal-border bg-signal-muted text-signal-muted-foreground'
                  : 'border-border bg-card text-foreground hover:border-border-hover'
              "
              @click="selectCandidate(idx)"
            >
              <span class="font-mono font-semibold text-sm ui-tabular">{{ item.plate }}</span>
              <span
                class="text-[11px] ui-tabular"
                :class="idx === selectedIndex ? 'text-signal-muted-foreground' : 'text-muted-foreground'"
              >
                {{ (item.confidence * 100).toFixed(1) }}% · {{ item.mediaType === 'VIDEO' ? '视频帧' : '照片' }}
              </span>
            </button>
          </div>
        </div>
      </div>

      <div class="p-4 rounded-xl border border-signal-border bg-signal-muted flex flex-col gap-2">
        <div class="flex items-center justify-between gap-2">
          <label class="text-sm font-semibold text-signal-muted-foreground">请核对并确认待填入的车牌号</label>
          <el-tag v-if="isManuallyEdited" size="small" type="warning">已手动修正</el-tag>
          <el-tag v-else-if="selectedCandidate" size="small" type="success">与识别结果一致</el-tag>
        </div>
        <el-input
          v-model="editablePlate"
          data-testid="plate-confirm-input"
          placeholder="例如：京AT0001（如 0/O、1/I 或省份简称有误请直接修改）"
          maxlength="32"
          clearable
          size="large"
          autocapitalize="characters"
        />
        <p class="text-xs text-signal-muted-foreground leading-relaxed">
          提示：点击“确认填入号牌”前不会修改上报表单；识别结果仅作填报辅助参考，请结合实拍照片/视频仔细核对，最终以审核民警人工复核为准。
        </p>
      </div>
    </div>

    <template #footer>
      <div class="flex items-center justify-end gap-2">
        <el-button data-testid="plate-confirm-cancel-btn" @click="handleCancel">
          {{ result?.recognized ? '取消（暂不填入）' : '关闭' }}
        </el-button>
        <el-button
          type="primary"
          data-testid="plate-confirm-submit-btn"
          :disabled="!canConfirm"
          @click="handleConfirm"
        >
          确认填入号牌
        </el-button>
      </div>
    </template>
  </el-dialog>
</template>
