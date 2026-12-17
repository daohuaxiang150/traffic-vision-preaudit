<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { getAdminWeightsApi, updateAdminWeightsApi } from '@/api/admin'
import { ApiError } from '@/api/http'
import { roundWeight4, validateScoringWeights } from '@/utils/weights'

const loading = ref(false)
const saving = ref(false)

const form = reactive({
  wCompleteness: 0.3,
  wDefect: 0.35,
  wVision: 0.2,
  wHotspot: 0.15,
  tierHighMin: 75,
  tierMinorMin: 40
})

const validation = computed(() => validateScoringWeights(form))

const weightSegments = computed(() => {
  const denom = Math.max(1, validation.value.weightSum)
  const items = [
    { key: 'w1', label: 'w1 完整性', value: Math.max(0, Number(form.wCompleteness) || 0), colorClass: 'bg-success' },
    { key: 'w2', label: 'w2 瑕疵扣分', value: Math.max(0, Number(form.wDefect) || 0), colorClass: 'bg-destructive' },
    { key: 'w3', label: 'w3 视觉可信', value: Math.max(0, Number(form.wVision) || 0), colorClass: 'bg-primary' },
    { key: 'w4', label: 'w4 区域热点', value: Math.max(0, Number(form.wHotspot) || 0), colorClass: 'bg-warning' }
  ]
  return items.map((item) => ({
    ...item,
    widthPct: `${((item.value / denom) * 100).toFixed(2)}%`,
    pctText: `${(item.value * 100).toFixed(1)}%`
  }))
})

const tierBands = computed(() => {
  const minor = Math.max(0, Math.min(100, Number(form.tierMinorMin) || 0))
  const high = Math.max(minor, Math.min(100, Number(form.tierHighMin) || 0))
  return {
    minor,
    high,
    rejectWidth: `${minor}%`,
    minorWidth: `${Math.max(0, high - minor)}%`,
    highWidth: `${Math.max(0, 100 - high)}%`
  }
})

async function fetchWeights() {
  loading.value = true
  try {
    const res = await getAdminWeightsApi()
    form.wCompleteness = Number(res.wCompleteness)
    form.wDefect = Number(res.wDefect)
    form.wVision = Number(res.wVision)
    form.wHotspot = Number(res.wHotspot)
    form.tierHighMin = Number(res.tierHighMin)
    form.tierMinorMin = Number(res.tierMinorMin)
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '加载复核权重配置失败')
  } finally {
    loading.value = false
  }
}

async function handleSave() {
  if (!validation.value.valid) {
    ElMessage.warning(validation.value.errors[0] || '权重或阈值校验未通过')
    return
  }
  saving.value = true
  try {
    await updateAdminWeightsApi({
      wCompleteness: roundWeight4(form.wCompleteness),
      wDefect: roundWeight4(form.wDefect),
      wVision: roundWeight4(form.wVision),
      wHotspot: roundWeight4(form.wHotspot),
      tierHighMin: form.tierHighMin,
      tierMinorMin: form.tierMinorMin
    })
    ElMessage.success('四维复核评分权重与分级阈值已保存生效')
    await fetchWeights()
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '保存权重配置失败')
  } finally {
    saving.value = false
  }
}

function resetDefaults() {
  form.wCompleteness = 0.3
  form.wDefect = 0.35
  form.wVision = 0.2
  form.wHotspot = 0.15
  form.tierHighMin = 75
  form.tierMinorMin = 40
}

onMounted(() => {
  void fetchWeights()
})
</script>

<template>
  <div class="max-w-4xl mx-auto flex flex-col gap-6">
    <div class="flex items-end justify-between flex-wrap gap-3">
      <div class="flex flex-col gap-1">
        <h2 class="ui-page-title">复核评分权重与分级阈值</h2>
        <p class="ui-page-subtitle font-mono">
          S = w1·完整性 + w2·(100 - 瑕疵扣分) + w3·视觉可信度 + w4·热点指数
        </p>
      </div>
      <el-tag
        data-testid="weight-sum-tag"
        :type="validation.weightSumValid ? 'success' : 'danger'"
        effect="dark"
        class="ui-tabular"
      >
        当前权重和：{{ validation.weightSum.toFixed(4) }}
      </el-tag>
    </div>

    <el-card shadow="never" v-loading="loading">
      <div class="flex flex-col gap-5">
        <el-alert
          v-if="!validation.valid"
          data-testid="weight-validation-error"
          :title="validation.errors.join('；')"
          type="error"
          show-icon
          :closable="false"
        />

        <el-alert
          v-else
          title="权重和与分级阈值校验通过，可以保存生效。"
          type="success"
          show-icon
          :closable="false"
        />

        <div class="p-4 rounded-xl bg-muted border border-border-subtle flex flex-col gap-3">
          <div class="flex items-center justify-between text-xs">
            <span class="font-medium text-foreground">权重占比实时预览</span>
            <span class="font-mono text-muted-foreground ui-tabular">目标总和 1.0000</span>
          </div>
          <div class="h-2 w-full rounded-full bg-background overflow-hidden flex gap-0.5">
            <div
              v-for="seg in weightSegments"
              :key="seg.key"
              :class="seg.colorClass === 'bg-primary' ? 'bg-signal' : seg.colorClass"
              class="h-full first:rounded-l-full last:rounded-r-full"
              :style="{ width: seg.widthPct }"
            />
          </div>
          <div class="flex flex-wrap items-center gap-x-5 gap-y-1.5 text-xs text-muted-foreground ui-tabular">
            <span v-for="seg in weightSegments" :key="`legend-${seg.key}`" class="inline-flex items-center gap-1.5">
              <span class="ui-status-dot" :class="seg.colorClass === 'bg-primary' ? 'bg-signal' : seg.colorClass" aria-hidden="true" />
              <span>{{ seg.label }}</span>
              <span class="font-mono text-foreground">{{ seg.pctText }}</span>
            </span>
          </div>
        </div>

        <el-form label-position="top">
          <div class="grid grid-cols-1 md:grid-cols-2 gap-x-4">
            <el-form-item label="w1 证据完整性权重 (W_COMPLETENESS)">
              <el-input-number
                v-model="form.wCompleteness"
                data-testid="input-w-completeness"
                :min="0"
                :max="1"
                :step="0.05"
                :precision="4"
                controls-position="right"
                class="!w-full"
              />
            </el-form-item>

            <el-form-item label="w2 瑕疵扣分权重 (W_DEFECT)">
              <el-input-number
                v-model="form.wDefect"
                data-testid="input-w-defect"
                :min="0"
                :max="1"
                :step="0.05"
                :precision="4"
                controls-position="right"
                class="!w-full"
              />
            </el-form-item>

            <el-form-item label="w3 视觉可信度权重 (W_VISION)">
              <el-input-number
                v-model="form.wVision"
                data-testid="input-w-vision"
                :min="0"
                :max="1"
                :step="0.05"
                :precision="4"
                controls-position="right"
                class="!w-full"
              />
            </el-form-item>

            <el-form-item label="w4 区域热点权重 (W_HOTSPOT)">
              <el-input-number
                v-model="form.wHotspot"
                data-testid="input-w-hotspot"
                :min="0"
                :max="1"
                :step="0.05"
                :precision="4"
                controls-position="right"
                class="!w-full"
              />
            </el-form-item>
          </div>

          <div class="my-4 p-4 rounded-xl bg-muted border border-border-subtle flex flex-col gap-3">
            <div class="flex items-center justify-between text-xs">
              <span class="font-medium text-foreground">三级队列分数分段标尺</span>
              <span class="font-mono text-muted-foreground ui-tabular">0 — 100 分</span>
            </div>
            <div class="h-2 w-full rounded-full overflow-hidden flex gap-0.5 bg-background">
              <div class="h-full bg-destructive rounded-l-full" :style="{ width: tierBands.rejectWidth }" />
              <div class="h-full bg-warning" :style="{ width: tierBands.minorWidth }" />
              <div class="h-full bg-success rounded-r-full" :style="{ width: tierBands.highWidth }" />
            </div>
            <div class="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground ui-tabular">
              <span class="inline-flex items-center gap-1.5">
                <span class="ui-status-dot bg-destructive" aria-hidden="true" />
                建议退回（&lt; {{ tierBands.minor.toFixed(2) }}）
              </span>
              <span class="inline-flex items-center gap-1.5">
                <span class="ui-status-dot bg-warning" aria-hidden="true" />
                瑕疵重点核验（{{ tierBands.minor.toFixed(2) }} ~ {{ tierBands.high.toFixed(2) }}）
              </span>
              <span class="inline-flex items-center gap-1.5">
                <span class="ui-status-dot bg-success" aria-hidden="true" />
                高优复核（≥ {{ tierBands.high.toFixed(2) }} 且零瑕疵）
              </span>
            </div>
          </div>

          <div class="grid grid-cols-1 md:grid-cols-2 gap-x-4">
            <el-form-item label="高优复核队列最低分 (TIER_HIGH_MIN，需零瑕疵)">
              <el-input-number
                v-model="form.tierHighMin"
                data-testid="input-tier-high"
                :min="0.02"
                :max="100"
                :step="1"
                :precision="2"
                controls-position="right"
                class="!w-full"
              />
            </el-form-item>

            <el-form-item label="瑕疵重点核验最低分 (TIER_MINOR_MIN)">
              <el-input-number
                v-model="form.tierMinorMin"
                data-testid="input-tier-minor"
                :min="0.01"
                :max="99.99"
                :step="1"
                :precision="2"
                controls-position="right"
                class="!w-full"
              />
            </el-form-item>
          </div>

          <div class="flex items-center justify-end gap-2.5 pt-4 mt-2 border-t border-border-subtle">
            <el-button @click="resetDefaults">恢复推荐默认值</el-button>
            <el-button
              type="primary"
              data-testid="save-weights-btn"
              :disabled="!validation.valid"
              :loading="saving"
              @click="handleSave"
            >
              保存配置
            </el-button>
          </div>
        </el-form>
      </div>
    </el-card>
  </div>
</template>
