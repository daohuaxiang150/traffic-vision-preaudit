<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  batchImportPackagesApi,
  claimQueuePackageApi,
  listOfficerQueueApi,
  releaseQueuePackageApi
} from '@/api/officer'
import { rerunPackagePipelineApi } from '@/api/admin'
import { ApiError } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import type { BatchImportResponse, QueuePackageItem, QueueTier } from '@/types/api'
import { formatDateTime, formatFileSize, formatScore, getQueueTierMeta, getStatusMeta, getSuggestionLabel } from '@/utils/format'
import { useAdminRegions } from '@/utils/regions'

const authStore = useAuthStore()
const router = useRouter()
const { ensureLoaded, formatDistrictShort } = useAdminRegions()

const loading = ref(false)
const claimingNext = ref(false)
const claimingId = ref<string | null>(null)
const records = ref<QueuePackageItem[]>([])
const total = ref(0)

const activeTier = ref<QueueTier | 'ALL'>('HIGH_PRIORITY')
const filters = reactive({
  status: '' as 'QUEUED' | 'REVIEWING' | '',
  districtCode: '',
  plate: '',
  onlyMine: false,
  page: 1,
  size: 12
})

const batchDialogVisible = ref(false)
const batchUploading = ref(false)
const batchFile = ref<File | null>(null)
const batchResult = ref<BatchImportResponse | null>(null)
const batchFileInputRef = ref<HTMLInputElement | null>(null)

async function fetchQueue() {
  loading.value = true
  try {
    const res = await listOfficerQueueApi({
      tier: activeTier.value === 'ALL' ? '' : activeTier.value,
      status: filters.status,
      districtCode: filters.districtCode,
      plate: filters.plate,
      onlyMine: filters.onlyMine,
      page: filters.page,
      size: filters.size
    })
    records.value = res.records
    total.value = res.total
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '加载复核队列失败')
  } finally {
    loading.value = false
  }
}

function handleTierChange() {
  filters.page = 1
  void fetchQueue()
}

function handleSearch() {
  filters.page = 1
  void fetchQueue()
}

function handleReset() {
  filters.status = ''
  filters.districtCode = ''
  filters.plate = ''
  filters.onlyMine = false
  filters.page = 1
  void fetchQueue()
}

async function handleClaim(item: QueuePackageItem) {
  claimingId.value = item.packageId
  try {
    await claimQueuePackageApi(item.packageId)
    ElMessage.success(`已领取案件 ${item.packageNo}，正在进入终审工作台`)
    await router.push(`/officer/reviews/${item.packageId}`)
  } catch (err) {
    if (err instanceof ApiError && (err.httpStatus === 409 || err.code === 'STATE_CONFLICT')) {
      ElMessage.warning('该案件已被其他民警抢先领取或状态变更，已自动刷新队列')
      await fetchQueue()
    } else {
      ElMessage.error(err instanceof ApiError ? err.message : '领取案件失败')
    }
  } finally {
    claimingId.value = null
  }
}

async function handleClaimNext() {
  claimingNext.value = true
  try {
    let candidate = records.value.find((item) => item.status === 'QUEUED')
    if (!candidate) {
      const fallbackRes = await listOfficerQueueApi({
        tier: activeTier.value === 'ALL' ? '' : activeTier.value,
        status: 'QUEUED',
        districtCode: filters.districtCode,
        plate: filters.plate,
        page: 1,
        size: 5
      })
      candidate = fallbackRes.records[0]
    }
    if (!candidate) {
      ElMessage.info('当前筛选队列暂无可领取的待复核案件')
      return
    }
    await claimQueuePackageApi(candidate.packageId)
    ElMessage.success(`已自动领取高价值案件 ${candidate.packageNo}`)
    await router.push(`/officer/reviews/${candidate.packageId}`)
  } catch (err) {
    if (err instanceof ApiError && (err.httpStatus === 409 || err.code === 'STATE_CONFLICT')) {
      ElMessage.warning('该案件刚刚被其他民警领取，已自动刷新队列，请重试')
      await fetchQueue()
    } else {
      ElMessage.error(err instanceof ApiError ? err.message : '一键领取失败')
    }
  } finally {
    claimingNext.value = false
  }
}

async function handleRelease(item: QueuePackageItem) {
  try {
    await ElMessageBox.confirm(`确认将案件 ${item.packageNo} 释放并退回待复核队列？`, '释放确认', {
      type: 'warning',
      confirmButtonText: '确认释放',
      cancelButtonText: '取消'
    })
    await releaseQueuePackageApi(item.packageId, { reason: '工作台主动释放退回队列' })
    ElMessage.success('案件已释放回待复核队列')
    await fetchQueue()
  } catch (err) {
    if (err === 'cancel' || err === 'close') {
      return
    }
    ElMessage.error(err instanceof ApiError ? err.message : '释放案件失败')
  }
}

async function handleRerun(item: QueuePackageItem) {
  try {
    await ElMessageBox.confirm(`确认触发案件 ${item.packageNo} 异步重跑预审流水线？`, '重跑确认', {
      type: 'warning',
      confirmButtonText: '确认重跑',
      cancelButtonText: '取消'
    })
    await rerunPackagePipelineApi(item.packageId)
    ElMessage.success('已触发异步重跑预审，请稍后刷新查看最新结果')
    await fetchQueue()
  } catch (err) {
    if (err === 'cancel' || err === 'close') {
      return
    }
    ElMessage.error(err instanceof ApiError ? err.message : '触发重跑失败')
  }
}

function handleBatchFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  batchFile.value = input.files?.[0] ?? null
}

function resetBatchDialog() {
  batchFile.value = null
  batchResult.value = null
  if (batchFileInputRef.value) {
    batchFileInputRef.value.value = ''
  }
}

async function submitBatchImport() {
  if (!batchFile.value) {
    ElMessage.warning('请先选择待导入的 ZIP 压缩包')
    return
  }
  batchUploading.value = true
  try {
    batchResult.value = await batchImportPackagesApi(batchFile.value)
    ElMessage.success(`批量导入完成，成功导入 ${batchResult.value.imported} 个证据包`)
    await fetchQueue()
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '批量导入失败')
  } finally {
    batchUploading.value = false
  }
}

function clampPct(val: number | null | undefined): number {
  if (val == null || Number.isNaN(val)) {
    return 0
  }
  return Math.max(0, Math.min(100, Math.round(val)))
}

function getScoreDotClass(tier: QueueTier | null | undefined): string {
  if (tier === 'HIGH_PRIORITY') {
    return 'bg-success'
  }
  if (tier === 'MINOR_DEFECT_CHECK') {
    return 'bg-warning'
  }
  if (tier === 'PROPOSED_REJECT') {
    return 'bg-destructive'
  }
  return 'bg-signal'
}

function platesMatch(reported: string | null | undefined, detected: string | null | undefined): boolean {
  if (!reported || !detected) {
    return false
  }
  const clean = (s: string) => s.replace(/[\s·.\-\u2022\u30fb\uff0e\uff0d_]+/g, '').toUpperCase()
  return clean(reported) === clean(detected)
}

onMounted(() => {
  void ensureLoaded()
  void fetchQueue()
})
</script>

<template>
  <div class="flex flex-col gap-5">
    <div class="flex flex-wrap items-end justify-between gap-4">
      <div class="flex flex-col gap-1">
        <h2 class="ui-page-title">三级优先级复核队列</h2>
        <p class="ui-page-subtitle">按四维复核价值分与瑕疵严重程度自动分流，强制由审核民警领取并人工终审</p>
      </div>
      <div class="flex items-center gap-2 shrink-0">
        <el-button
          data-testid="open-batch-import-btn"
          @click="batchDialogVisible = true"
        >
          批量 ZIP 导入
        </el-button>
        <el-button
          v-if="authStore.isOfficer"
          type="primary"
          data-testid="claim-next-btn"
          :loading="claimingNext"
          @click="handleClaimNext"
        >
          一键领取下一高价值案件
        </el-button>
      </div>
    </div>

    <el-alert
      v-if="authStore.isAdmin"
      title="当前为系统管理员只读巡检模式：可查看队列与终审详情、执行批量导入/异常重跑/强制释放，但系统严禁管理员代签或领取案件。"
      type="info"
      show-icon
      :closable="false"
    />

    <div class="flex flex-col gap-3">
      <div class="border-b border-border flex flex-wrap items-center justify-between gap-3">
        <el-tabs
          v-model="activeTier"
          class="min-w-0 ui-tabs-flush"
          @tab-change="handleTierChange"
        >
          <el-tab-pane label="高优复核队列" name="HIGH_PRIORITY" />
          <el-tab-pane label="瑕疵重点核验" name="MINOR_DEFECT_CHECK" />
          <el-tab-pane label="建议退回队列" name="PROPOSED_REJECT" />
          <el-tab-pane label="全部三级队列" name="ALL" />
        </el-tabs>
        <span class="text-xs text-muted-foreground font-mono ui-tabular pb-1.5">
          共 {{ total }} 件
        </span>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <el-select v-model="filters.status" placeholder="队列状态" clearable class="!w-36">
          <el-option label="待人工复核 (QUEUED)" value="QUEUED" />
          <el-option label="民警复核中 (REVIEWING)" value="REVIEWING" />
        </el-select>
        <el-input
          v-model="filters.plate"
          placeholder="车牌号筛选"
          clearable
          class="!w-36"
          @keyup.enter="handleSearch"
        />
        <el-input
          v-model="filters.districtCode"
          placeholder="区划编码"
          clearable
          inputmode="numeric"
          class="!w-28 font-mono ui-tabular"
          @keyup.enter="handleSearch"
        />
        <el-checkbox v-if="authStore.isOfficer" v-model="filters.onlyMine" class="!mx-1.5" @change="handleSearch">
          仅看我持单中
        </el-checkbox>
        <el-button @click="handleSearch">查询</el-button>
        <el-button text @click="handleReset">重置</el-button>
      </div>
    </div>

    <div v-loading="loading" class="flex flex-col gap-4">
      <div v-if="!loading && records.length === 0" class="ui-surface rounded-xl py-10">
        <el-empty description="当前队列暂无待处理证据包，可切换其他优先级队列或重置筛选条件" :image-size="60">
          <el-button size="small" @click="handleReset">重置筛选</el-button>
        </el-empty>
      </div>

      <div v-else class="grid grid-cols-1 xl:grid-cols-2 gap-4">
        <article
          v-for="item in records"
          :key="item.packageId"
          class="ui-surface ui-card-interactive rounded-xl p-5 flex flex-col gap-4"
          data-testid="queue-card"
        >
          <div class="flex items-start justify-between gap-4">
            <div class="min-w-0 flex-1 flex flex-col gap-2">
              <div class="flex items-center gap-1.5 flex-wrap">
                <span class="font-mono text-[11px] text-muted-foreground ui-tabular">{{ item.packageNo }}</span>
                <el-tag size="small" :type="getStatusMeta(item.status).type">
                  {{ getStatusMeta(item.status).label }}
                </el-tag>
                <el-tag v-if="item.queueTier" size="small" :type="getQueueTierMeta(item.queueTier).type" effect="plain">
                  {{ getQueueTierMeta(item.queueTier).label }}
                </el-tag>
                <el-tag v-if="item.aiDegraded" size="small" type="danger" effect="plain">AI 降级</el-tag>
              </div>
              <div class="flex items-center gap-2.5 flex-wrap">
                <span class="ui-plate-badge text-base">{{ item.reportedPlate }}</span>
                <span v-if="item.detectedPlate" class="text-xs text-muted-foreground inline-flex items-center gap-1">
                  <span>OCR</span>
                  <strong
                    class="font-mono ui-tabular font-medium"
                    :class="platesMatch(item.reportedPlate, item.detectedPlate) ? 'text-success' : 'text-warning'"
                  >
                    {{ item.detectedPlate }}
                  </strong>
                </span>
                <span class="text-xs text-muted-foreground ui-tabular">· {{ item.mediaCount }} 件媒体</span>
              </div>
              <div class="text-xs text-muted-foreground truncate" :title="item.locationText">
                <span class="text-secondary-foreground">{{ item.locationText }}</span>
                <span v-if="item.districtCode" class="ml-1.5">
                  · {{ formatDistrictShort(item.districtCode) }}
                </span>
              </div>
            </div>

            <div class="text-right shrink-0 pl-4 border-l border-border-subtle flex flex-col items-end">
              <span class="text-[11px] text-muted-foreground inline-flex items-center gap-1.5">
                <span class="ui-status-dot" :class="getScoreDotClass(item.queueTier)" aria-hidden="true" />
                复核价值分
              </span>
              <span class="text-[28px] font-semibold leading-none tracking-[-0.03em] text-foreground ui-tabular mt-1.5">
                {{ formatScore(item.reviewValueScore) }}
              </span>
              <span class="text-[11px] text-muted-foreground mt-1.5">
                {{ getSuggestionLabel(item.systemSuggestion) }}
              </span>
            </div>
          </div>

          <div class="grid grid-cols-2 gap-x-5 gap-y-2.5 text-xs bg-muted/75 border border-border-subtle rounded-lg px-3.5 py-3">
            <div class="flex flex-col gap-1.5">
              <div class="flex justify-between text-muted-foreground">
                <span>证据完整性</span>
                <span class="font-mono text-foreground ui-tabular">{{ formatScore(item.completenessScore) }}</span>
              </div>
              <div class="ui-micro-track">
                <div class="h-full rounded-full bg-success" :style="{ width: `${clampPct(item.completenessScore)}%` }" />
              </div>
            </div>
            <div class="flex flex-col gap-1.5">
              <div class="flex justify-between text-muted-foreground">
                <span>瑕疵扣分</span>
                <span class="font-mono text-foreground ui-tabular">{{ formatScore(item.defectPenalty) }}</span>
              </div>
              <div class="ui-micro-track">
                <div class="h-full rounded-full bg-destructive" :style="{ width: `${clampPct(item.defectPenalty)}%` }" />
              </div>
            </div>
            <div class="flex flex-col gap-1.5">
              <div class="flex justify-between text-muted-foreground">
                <span>视觉可信度</span>
                <span class="font-mono text-foreground ui-tabular">{{ formatScore(item.visionConfidence) }}</span>
              </div>
              <div class="ui-micro-track">
                <div class="h-full rounded-full bg-signal" :style="{ width: `${clampPct(item.visionConfidence)}%` }" />
              </div>
            </div>
            <div class="flex flex-col gap-1.5">
              <div class="flex justify-between text-muted-foreground">
                <span>区域热点指数</span>
                <span class="font-mono text-foreground ui-tabular">{{ formatScore(item.hotspotScore) }}</span>
              </div>
              <div class="ui-micro-track">
                <div class="h-full rounded-full bg-warning" :style="{ width: `${clampPct(item.hotspotScore)}%` }" />
              </div>
            </div>
          </div>

          <div class="flex items-center justify-between flex-wrap gap-2 pt-2 border-t border-border-subtle">
            <div class="flex items-center gap-2 flex-wrap text-[11px] font-mono ui-tabular">
              <span
                class="px-2 py-0.5 rounded-full border"
                :class="item.hardDefectCount > 0 ? 'bg-destructive-muted border-destructive-border text-destructive-muted-foreground' : 'bg-transparent border-border-subtle text-muted-foreground'"
              >
                HARD {{ item.hardDefectCount }}
              </span>
              <span
                class="px-2 py-0.5 rounded-full border"
                :class="item.riskDefectCount > 0 ? 'bg-warning-muted border-warning-border text-warning-muted-foreground' : 'bg-transparent border-border-subtle text-muted-foreground'"
              >
                RISK {{ item.riskDefectCount }}
              </span>
              <span class="px-2 py-0.5 rounded-full border border-border-subtle text-muted-foreground">
                SOFT {{ item.softDefectCount }}
              </span>
              <span class="text-muted-foreground font-sans ml-0.5">{{ formatDateTime(item.createdAt) }}</span>
            </div>

            <div class="flex items-center gap-2">
              <el-button
                v-if="authStore.isOfficer && item.status === 'QUEUED'"
                size="small"
                @click="router.push(`/officer/reviews/${item.packageId}`)"
              >
                预览
              </el-button>

              <template v-if="authStore.isOfficer">
                <el-button
                  v-if="item.status === 'QUEUED'"
                  type="primary"
                  size="small"
                  data-testid="claim-package-btn"
                  :loading="claimingId === item.packageId"
                  @click="handleClaim(item)"
                >
                  领取复核
                </el-button>
                <el-button
                  v-else-if="item.status === 'REVIEWING' && item.assignedOfficerId === authStore.user?.id"
                  type="primary"
                  size="small"
                  @click="router.push(`/officer/reviews/${item.packageId}`)"
                >
                  进入终审台
                </el-button>
                <el-button
                  v-if="item.status === 'REVIEWING' && item.assignedOfficerId === authStore.user?.id"
                  size="small"
                  @click="handleRelease(item)"
                >
                  释放
                </el-button>
                <el-tag
                  v-else-if="item.status === 'REVIEWING' && item.assignedOfficerId !== authStore.user?.id"
                  size="small"
                  type="info"
                  effect="plain"
                >
                  他人复核中
                </el-tag>
              </template>

              <template v-if="authStore.isAdmin">
                <el-button
                  size="small"
                  type="primary"
                  plain
                  @click="router.push(`/officer/reviews/${item.packageId}`)"
                >
                  只读巡检
                </el-button>
                <el-button
                  v-if="item.status === 'REVIEWING'"
                  size="small"
                  type="warning"
                  plain
                  @click="handleRelease(item)"
                >
                  释放持单
                </el-button>
                <el-button
                  v-if="item.status === 'QUEUED'"
                  size="small"
                  @click="handleRerun(item)"
                >
                  重跑预审
                </el-button>
              </template>
            </div>
          </div>
        </article>
      </div>

      <div class="flex justify-end">
        <el-pagination
          background
          layout="total, prev, pager, next"
          :total="total"
          :page-size="filters.size"
          :current-page="filters.page"
          @current-change="(p: number) => { filters.page = p; void fetchQueue() }"
        />
      </div>
    </div>

    <el-dialog v-model="batchDialogVisible" title="批量 ZIP 证据包导入" width="560px" @closed="resetBatchDialog">
      <div class="flex flex-col gap-4">
        <p class="text-xs text-muted-foreground leading-relaxed">
          仅支持包含根目录平铺 <code class="font-mono px-1.5 py-0.5 rounded bg-muted border border-border-subtle text-foreground">manifest.json</code> 与原始媒体文件的单个 ZIP 归档（≤ 50MB，条目 ≤ 50，禁嵌套 ZIP）。单包独立入库并异步进入预审流水线。
        </p>
        <label class="ui-press border border-dashed border-input hover:border-border-hover bg-muted/60 rounded-xl p-5 flex flex-col gap-1.5 cursor-pointer text-center">
          <span class="text-sm font-medium text-foreground">
            {{ batchFile ? batchFile.name : '点击选择待导入的 ZIP 压缩包' }}
          </span>
          <span class="text-xs text-muted-foreground ui-tabular">
            {{ batchFile ? `文件大小：${formatFileSize(batchFile.size)}（点击可重新选择）` : '仅支持 .zip 格式，大小不超过 50MB' }}
          </span>
          <input
            ref="batchFileInputRef"
            type="file"
            accept=".zip,application/zip"
            aria-label="选择待导入的 ZIP 压缩包"
            class="sr-only"
            @change="handleBatchFileChange"
          />
        </label>

        <div v-if="batchResult" class="border border-border rounded-xl p-3 bg-muted/60 flex flex-col gap-2">
          <div class="text-sm font-medium text-foreground ui-tabular">导入完成：成功 {{ batchResult.imported }} 包</div>
          <el-table :data="batchResult.results" size="small">
            <el-table-column prop="index" label="序号" width="64" />
            <el-table-column prop="packageNo" label="证据包号" min-width="160" />
            <el-table-column prop="status" label="状态" width="130" />
            <el-table-column prop="statusRemark" label="说明" min-width="140" show-overflow-tooltip />
          </el-table>
        </div>
      </div>
      <template #footer>
        <el-button @click="batchDialogVisible = false">关闭</el-button>
        <el-button type="primary" :loading="batchUploading" @click="submitBatchImport">开始导入</el-button>
      </template>
    </el-dialog>
  </div>
</template>
