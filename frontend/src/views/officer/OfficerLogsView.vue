<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { getMyReviewStatsApi, listReviewSignoffLogsApi } from '@/api/officer'
import { ApiError } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import type {
  FinalDecision,
  OfficerPersonalStats,
  ReviewAction,
  ReviewSignoffLogItem
} from '@/types/api'
import { formatDateTime, formatScore, getDecisionMeta, getReviewActionLabel } from '@/utils/format'

const router = useRouter()
const authStore = useAuthStore()

const statsDays = ref(30)
const statsLoading = ref(false)
const stats = ref<OfficerPersonalStats | null>(null)

const logsLoading = ref(false)
const logs = ref<ReviewSignoffLogItem[]>([])
const total = ref(0)

const query = reactive({
  page: 1,
  size: 15,
  packageId: '',
  action: '' as ReviewAction | '',
  decision: '' as FinalDecision | ''
})

async function fetchStats() {
  statsLoading.value = true
  try {
    stats.value = await getMyReviewStatsApi(statsDays.value)
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '加载个人复核统计失败')
  } finally {
    statsLoading.value = false
  }
}

async function fetchLogs() {
  logsLoading.value = true
  try {
    const res = await listReviewSignoffLogsApi(query)
    logs.value = res.records
    total.value = res.total
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '加载审签审计日志失败')
  } finally {
    logsLoading.value = false
  }
}

function handleSearch() {
  query.page = 1
  void fetchLogs()
}

function handleReset() {
  query.packageId = ''
  query.action = ''
  query.decision = ''
  query.page = 1
  void fetchLogs()
}

onMounted(() => {
  if (!authStore.isAdmin) {
    void fetchStats()
  }
  void fetchLogs()
})
</script>

<template>
  <div class="flex flex-col gap-6">
    <div class="flex flex-wrap items-end justify-between gap-3">
      <div class="flex flex-col gap-1">
        <h2 class="ui-page-title">
          {{ authStore.isAdmin ? '终审审计日志' : '签发日志与个人效能' }}
        </h2>
        <p class="ui-page-subtitle">每次领取、释放与人工终审签发均写入不可篡改审计流水</p>
      </div>
      <el-radio-group v-if="!authStore.isAdmin" v-model="statsDays" size="small" @change="fetchStats">
        <el-radio-button :value="7">近 7 天</el-radio-button>
        <el-radio-button :value="30">近 30 天</el-radio-button>
        <el-radio-button :value="90">近 90 天</el-radio-button>
      </el-radio-group>
    </div>

    <div
      v-if="!authStore.isAdmin && stats"
      v-loading="statsLoading"
      class="grid grid-cols-2 sm:grid-cols-4 lg:grid-cols-7 gap-px bg-border-subtle border border-border rounded-xl overflow-hidden ui-tabular"
    >
      <div class="bg-card px-4 py-3.5 flex flex-col gap-1.5">
        <span class="text-xs text-muted-foreground">累计终审数</span>
        <span class="text-2xl font-semibold text-foreground tracking-[-0.03em]">{{ stats.totalSigned }}</span>
      </div>
      <div class="bg-card px-4 py-3.5 flex flex-col gap-1.5">
        <span class="text-xs text-muted-foreground inline-flex items-center gap-1.5">
          <span class="ui-status-dot bg-success" aria-hidden="true" />
          采信通过
        </span>
        <span class="text-2xl font-semibold text-foreground tracking-[-0.03em]">{{ stats.adoptedCount }}</span>
      </div>
      <div class="bg-card px-4 py-3.5 flex flex-col gap-1.5">
        <span class="text-xs text-muted-foreground inline-flex items-center gap-1.5">
          <span class="ui-status-dot bg-warning" aria-hidden="true" />
          退回补正
        </span>
        <span class="text-2xl font-semibold text-foreground tracking-[-0.03em]">{{ stats.returnedCount }}</span>
      </div>
      <div class="bg-card px-4 py-3.5 flex flex-col gap-1.5">
        <span class="text-xs text-muted-foreground inline-flex items-center gap-1.5">
          <span class="ui-status-dot bg-destructive" aria-hidden="true" />
          不予采纳
        </span>
        <span class="text-2xl font-semibold text-foreground tracking-[-0.03em]">{{ stats.rejectedCount }}</span>
      </div>
      <div class="bg-card px-4 py-3.5 flex flex-col gap-1.5">
        <span class="text-xs text-muted-foreground inline-flex items-center gap-1.5">
          <span class="ui-status-dot bg-signal" aria-hidden="true" />
          当前持单中
        </span>
        <span class="text-2xl font-semibold text-foreground tracking-[-0.03em]">{{ stats.reviewingCount }}</span>
      </div>
      <div class="bg-card px-4 py-3.5 flex flex-col gap-1.5">
        <span class="text-xs text-muted-foreground">今日终审数</span>
        <span class="text-2xl font-semibold text-foreground tracking-[-0.03em]">{{ stats.todaySignedCount }}</span>
      </div>
      <div class="bg-card px-4 py-3.5 flex flex-col gap-1.5">
        <span class="text-xs text-muted-foreground">平均耗时(分)</span>
        <span class="text-2xl font-semibold text-foreground tracking-[-0.03em]">{{ formatScore(stats.avgReviewMinutes) }}</span>
      </div>
    </div>

    <div class="flex flex-col gap-3">
      <div class="flex flex-wrap items-center gap-2">
        <el-input
          v-model="query.packageId"
          placeholder="按案件 ID 筛选"
          clearable
          class="!w-52 font-mono ui-tabular"
          @keyup.enter="handleSearch"
        />
        <el-select v-model="query.action" placeholder="动作类型" clearable class="!w-36">
          <el-option label="领取复核" value="CLAIM" />
          <el-option label="释放退回" value="RELEASE" />
          <el-option label="人工终审签发" value="SIGN_OFF" />
          <el-option label="修订预审意见" value="REVISE_OPINION" />
        </el-select>
        <el-select v-model="query.decision" placeholder="终审结论" clearable class="!w-32">
          <el-option label="采信通过" value="ADOPTED" />
          <el-option label="退回补正" value="RETURNED_FOR_CORRECTION" />
          <el-option label="不予采纳" value="REJECTED" />
        </el-select>
        <el-button @click="handleSearch">查询</el-button>
        <el-button text @click="handleReset">重置</el-button>
      </div>

      <div class="ui-surface rounded-xl overflow-hidden">
        <el-table v-loading="logsLoading" :data="logs" class="w-full">
          <template #empty>
            <el-empty description="暂无符合条件的终审审计日志" :image-size="56" />
          </template>
          <el-table-column prop="packageId" label="证据包 ID" width="195">
            <template #default="{ row }">
              <el-button type="primary" link @click="router.push(`/officer/reviews/${row.packageId}`)">
                <span class="font-mono text-xs ui-tabular">{{ row.packageId }}</span>
              </el-button>
            </template>
          </el-table-column>
          <el-table-column label="操作动作" width="130">
            <template #default="{ row }">{{ getReviewActionLabel(row.action) }}</template>
          </el-table-column>
          <el-table-column label="终审结论" width="120">
            <template #default="{ row }">
              <el-tag v-if="row.decision" size="small" :type="getDecisionMeta(row.decision).type">
                {{ getDecisionMeta(row.decision).label }}
              </el-tag>
              <span v-else class="text-muted-foreground">-</span>
            </template>
          </el-table-column>
          <el-table-column label="审核民警" width="170">
            <template #default="{ row }">
              <span>{{ row.officerName }}</span>
              <span v-if="row.officerBadgeNo" class="text-xs font-mono text-muted-foreground ml-1 ui-tabular">({{ row.officerBadgeNo }})</span>
            </template>
          </el-table-column>
          <el-table-column prop="opinionSnapshot" label="复核意见快照" min-width="220" show-overflow-tooltip />
          <el-table-column prop="clientIp" label="客户端 IP" width="130">
            <template #default="{ row }">
              <span class="font-mono text-xs text-muted-foreground ui-tabular">{{ row.clientIp || '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="操作时间" width="170">
            <template #default="{ row }">
              <span class="text-muted-foreground ui-tabular">{{ formatDateTime(row.operatedAt) }}</span>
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
            @current-change="(p: number) => { query.page = p; void fetchLogs() }"
          />
        </div>
      </div>
    </div>
  </div>
</template>
