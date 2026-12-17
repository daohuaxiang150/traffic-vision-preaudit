<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { CitizenDefectItem, DefectSeverity, OfficerDefectItem, VisionAnnotationItem } from '@/types/api'
import { getAnnotationColor } from '@/utils/format'

const props = withDefaults(
  defineProps<{
    src: string
    alt?: string
    visionAnnotations?: VisionAnnotationItem[]
    defects?: Array<OfficerDefectItem | CitizenDefectItem>
    mediaId?: string | null
    keyframeIndex?: number | null
    showVisionLayer?: boolean
    showDefectLayer?: boolean
    highlightedDefectId?: string | null
    compact?: boolean
  }>(),
  {
    alt: '证据图像',
    visionAnnotations: () => [],
    defects: () => [],
    mediaId: null,
    keyframeIndex: null,
    showVisionLayer: true,
    showDefectLayer: true,
    highlightedDefectId: null,
    compact: false
  }
)

const imageLoaded = ref(false)
const imageError = ref(false)

watch(
  () => props.src,
  () => {
    imageLoaded.value = false
    imageError.value = false
  }
)

function handleImageLoad() {
  imageLoaded.value = true
  imageError.value = false
}

function handleImageError() {
  imageLoaded.value = false
  imageError.value = true
}

function matchesKeyframe(boxKeyframe: number | null | undefined): boolean {
  if (props.keyframeIndex == null) {
    return boxKeyframe == null
  }
  return boxKeyframe === props.keyframeIndex
}

function clampUnit(val: number): number {
  if (!Number.isFinite(val)) {
    return 0
  }
  return Math.max(0, Math.min(1, val))
}

function getDefectPalette(severity: DefectSeverity): { stroke: string; fill: string; highlightFill: string } {
  switch (severity) {
    case 'HARD':
      return { stroke: '#ef6862', fill: 'rgba(239, 104, 98, 0.12)', highlightFill: 'rgba(239, 104, 98, 0.28)' }
    case 'RISK':
      return { stroke: '#eab850', fill: 'rgba(234, 184, 80, 0.12)', highlightFill: 'rgba(234, 184, 80, 0.28)' }
    case 'SOFT':
    default:
      return { stroke: '#6ca4ee', fill: 'rgba(108, 164, 238, 0.12)', highlightFill: 'rgba(108, 164, 238, 0.28)' }
  }
}

const visibleVisionAnnotations = computed(() =>
  props.visionAnnotations
    .filter((item) => matchesKeyframe(item.keyframeIndex))
    .map((item, idx) => {
      const x = clampUnit(item.x)
      const y = clampUnit(item.y)
      const w = Math.min(clampUnit(item.w), 1 - x)
      const h = Math.min(clampUnit(item.h), 1 - y)
      return {
        key: `${item.category}-${item.label}-${idx}`,
        x,
        y,
        w,
        h,
        alignRight: x > 0.7,
        label: item.label,
        category: item.category,
        color: getAnnotationColor(item.category),
        confidenceText: `${Math.round(clampUnit(item.confidence) * 100)}%`
      }
    })
)

const visibleDefectBoxes = computed(() =>
  props.defects
    .filter((item) => {
      if (!item.bbox) {
        return false
      }
      if (props.mediaId && item.mediaId && item.mediaId !== props.mediaId) {
        return false
      }
      return matchesKeyframe(item.bbox.keyframeIndex)
    })
    .map((item) => {
      const bbox = item.bbox!
      const isHighlighted = props.highlightedDefectId === item.id
      const x = clampUnit(bbox.x)
      const y = clampUnit(bbox.y)
      const w = Math.min(clampUnit(bbox.w), 1 - x)
      const h = Math.min(clampUnit(bbox.h), 1 - y)
      const palette = getDefectPalette(item.severity)
      return {
        id: item.id,
        x,
        y,
        w,
        h,
        alignRight: x > 0.7,
        label: bbox.label || item.defectName,
        color: palette.stroke,
        fill: isHighlighted ? palette.highlightFill : palette.fill,
        isHighlighted
      }
    })
)
</script>

<template>
  <div
    class="relative w-full flex items-center justify-center bg-surface-media border border-surface-media-border rounded-xl overflow-hidden"
    :class="compact ? 'p-1.5 min-h-52 h-full' : 'p-2 min-h-72'"
    :data-image-loaded="imageLoaded ? 'true' : 'false'"
  >
    <div
      v-if="!imageLoaded && !imageError"
      aria-hidden="true"
      class="absolute inset-0 ui-skeleton-shimmer pointer-events-none"
    />

    <div
      v-if="imageError"
      data-testid="bbox-image-error"
      class="flex flex-col items-center justify-center gap-2 px-4 text-center text-zinc-100 text-xs"
      :class="compact ? 'py-6' : 'py-10'"
    >
      <div class="size-10 rounded-lg bg-white/10 border border-white/15 text-amber-400 flex items-center justify-center">
        <svg aria-hidden="true" viewBox="0 0 24 24" class="size-5" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <path d="M12 9v4m0 4h.01" />
          <path d="M10.29 3.86L1.82 18a2 2 0 001.71 3h16.94a2 2 0 001.71-3L13.71 3.86a2 2 0 00-3.42 0z" />
        </svg>
      </div>
      <div class="text-sm font-medium text-amber-300">证据图像加载失败</div>
      <div class="text-zinc-400 leading-relaxed">媒体票据可能已过期或网络异常，请刷新详情重试</div>
    </div>

    <div v-else class="relative inline-block max-w-full leading-none">
      <img
        :src="src"
        :alt="alt"
        class="block max-w-full w-auto h-auto select-none rounded-sm"
        :class="compact ? 'max-h-80' : 'max-h-[480px]'"
        @load="handleImageLoad"
        @error="handleImageError"
      />

      <svg
        aria-hidden="true"
        viewBox="0 0 1000 1000"
        preserveAspectRatio="none"
        class="absolute inset-0 size-full pointer-events-none"
      >
        <g v-if="showVisionLayer" data-testid="vision-layer">
          <rect
            v-for="box in visibleVisionAnnotations"
            :key="box.key"
            data-testid="vision-box"
            :data-category="box.category"
            :x="box.x * 1000"
            :y="box.y * 1000"
            :width="box.w * 1000"
            :height="box.h * 1000"
            :stroke="box.color"
            fill="none"
            stroke-width="2.2"
            vector-effect="non-scaling-stroke"
          />
        </g>

        <g v-if="showDefectLayer" data-testid="defect-layer">
          <rect
            v-for="dbox in visibleDefectBoxes"
            :key="dbox.id"
            data-testid="defect-box"
            :data-defect-id="dbox.id"
            :data-highlighted="dbox.isHighlighted ? 'true' : 'false'"
            :x="dbox.x * 1000"
            :y="dbox.y * 1000"
            :width="dbox.w * 1000"
            :height="dbox.h * 1000"
            :stroke="dbox.color"
            :fill="dbox.fill"
            :stroke-width="dbox.isHighlighted ? 3.8 : 2.2"
            stroke-dasharray="8 4"
            vector-effect="non-scaling-stroke"
          />
        </g>
      </svg>

      <div v-if="showVisionLayer" class="absolute inset-0 pointer-events-none">
        <div
          v-for="box in visibleVisionAnnotations"
          :key="`label-${box.key}`"
          data-testid="vision-box-label"
          class="absolute px-1.5 py-0.5 text-[11px] font-medium text-white rounded-sm whitespace-nowrap leading-tight ui-tabular"
          :style="
            box.alignRight
              ? {
                  right: '0',
                  top: `${Math.max(0, box.y * 100)}%`,
                  backgroundColor: box.color,
                  transform: box.y > 0.06 ? 'translateY(-100%)' : 'none'
                }
              : {
                  left: `${box.x * 100}%`,
                  top: `${Math.max(0, box.y * 100)}%`,
                  backgroundColor: box.color,
                  transform: box.y > 0.06 ? 'translateY(-100%)' : 'none'
                }
          "
        >
          {{ box.label }} ({{ box.confidenceText }})
        </div>
      </div>

      <div v-if="showDefectLayer" class="absolute inset-0 pointer-events-none">
        <div
          v-for="dbox in visibleDefectBoxes"
          :key="`dlabel-${dbox.id}`"
          data-testid="defect-box-label"
          class="absolute px-1.5 py-0.5 text-[11px] font-semibold text-white rounded-sm whitespace-nowrap leading-tight"
          :class="dbox.isHighlighted ? 'ring-2 ring-amber-200' : ''"
          :style="
            dbox.alignRight
              ? {
                  right: '0',
                  top: `${Math.min(94, (dbox.y + dbox.h) * 100)}%`,
                  backgroundColor: dbox.color
                }
              : {
                  left: `${dbox.x * 100}%`,
                  top: `${Math.min(94, (dbox.y + dbox.h) * 100)}%`,
                  backgroundColor: dbox.color
                }
          "
        >
          瑕疵: {{ dbox.label }}
        </div>
      </div>
    </div>
  </div>
</template>
