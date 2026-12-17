import http, { isMockMode, unwrapApi } from '@/api/http'
import {
  mockOfficerLogs,
  mockOfficerReviewDetail,
  mockOfficerStats,
  mockQueueList
} from '@/api/mock'
import { formatShanghaiIso } from '@/utils/format'
import type {
  ApiResponse,
  BatchImportResponse,
  FinalDecision,
  OfficerPersonalStats,
  OfficerReviewDetail,
  PageResult,
  QueueClaimResponse,
  QueuePackageItem,
  QueueReleaseRequest,
  QueueReleaseResponse,
  QueueTier,
  ReviewAction,
  ReviewSignoffLogItem,
  SignoffRequest,
  SignoffResponse
} from '@/types/api'

export interface QueueQueryParams {
  tier?: QueueTier | ''
  status?: 'QUEUED' | 'REVIEWING' | ''
  districtCode?: string
  plate?: string
  onlyMine?: boolean
  page?: number
  size?: number
}

export interface SignoffLogsQueryParams {
  page?: number
  size?: number
  packageId?: string
  officerId?: string
  action?: ReviewAction | ''
  decision?: FinalDecision | ''
}

export async function listOfficerQueueApi(params: QueueQueryParams = {}): Promise<PageResult<QueuePackageItem>> {
  if (isMockMode()) {
    return mockQueueList()
  }
  const query: Record<string, string | number | boolean> = {
    page: params.page ?? 1,
    size: params.size ?? 20,
    onlyMine: Boolean(params.onlyMine)
  }
  if (params.tier) {
    query.tier = params.tier
  }
  if (params.status) {
    query.status = params.status
  }
  if (params.districtCode && params.districtCode.trim()) {
    query.districtCode = params.districtCode.trim()
  }
  if (params.plate && params.plate.trim()) {
    query.plate = params.plate.trim()
  }
  return unwrapApi(http.get<ApiResponse<PageResult<QueuePackageItem>>>('/officer/queue', { params: query }))
}

export async function claimQueuePackageApi(packageId: string): Promise<QueueClaimResponse> {
  if (isMockMode()) {
    return {
      packageId,
      packageNo: `ZS20261202${packageId}`,
      status: 'REVIEWING',
      assignedOfficerId: '102',
      claimedAt: formatShanghaiIso(),
      version: 2
    }
  }
  return unwrapApi(
    http.post<ApiResponse<QueueClaimResponse>>(`/officer/queue/${encodeURIComponent(packageId)}/claim`)
  )
}

export async function releaseQueuePackageApi(
  packageId: string,
  payload?: QueueReleaseRequest
): Promise<QueueReleaseResponse> {
  if (isMockMode()) {
    return {
      packageId,
      packageNo: `ZS20261202${packageId}`,
      status: 'QUEUED',
      version: 3
    }
  }
  return unwrapApi(
    http.post<ApiResponse<QueueReleaseResponse>>(
      `/officer/queue/${encodeURIComponent(packageId)}/release`,
      payload ?? {}
    )
  )
}

export async function getOfficerReviewDetailApi(packageId: string): Promise<OfficerReviewDetail> {
  if (isMockMode()) {
    return mockOfficerReviewDetail(packageId)
  }
  return unwrapApi(
    http.get<ApiResponse<OfficerReviewDetail>>(`/officer/reviews/${encodeURIComponent(packageId)}`)
  )
}

export async function signoffPackageApi(
  packageId: string,
  payload: SignoffRequest
): Promise<SignoffResponse> {
  if (isMockMode()) {
    return {
      packageId,
      packageNo: `ZS20261202${packageId}`,
      status: payload.decision,
      finalDecision: payload.decision,
      finalOfficerId: '102',
      signedAt: formatShanghaiIso(),
      version: payload.version + 1,
      logId: '9990001'
    }
  }
  return unwrapApi(
    http.post<ApiResponse<SignoffResponse>>(
      `/officer/reviews/${encodeURIComponent(packageId)}/signoff`,
      payload
    )
  )
}

export async function listReviewSignoffLogsApi(
  params: SignoffLogsQueryParams = {}
): Promise<PageResult<ReviewSignoffLogItem>> {
  if (isMockMode()) {
    return mockOfficerLogs()
  }
  const query: Record<string, string | number> = {
    page: params.page ?? 1,
    size: params.size ?? 20
  }
  if (params.packageId && params.packageId.trim()) {
    query.packageId = params.packageId.trim()
  }
  if (params.officerId && params.officerId.trim()) {
    query.officerId = params.officerId.trim()
  }
  if (params.action) {
    query.action = params.action
  }
  if (params.decision) {
    query.decision = params.decision
  }
  return unwrapApi(
    http.get<ApiResponse<PageResult<ReviewSignoffLogItem>>>('/officer/reviews/logs', { params: query })
  )
}

export async function getMyReviewStatsApi(days = 30): Promise<OfficerPersonalStats> {
  if (isMockMode()) {
    return mockOfficerStats()
  }
  return unwrapApi(http.get<ApiResponse<OfficerPersonalStats>>('/officer/reviews/my-stats', { params: { days } }))
}

export async function batchImportPackagesApi(file: File): Promise<BatchImportResponse> {
  if (isMockMode()) {
    return { imported: 0, results: [] }
  }
  const formData = new FormData()
  formData.append('file', file)
  return unwrapApi(
    http.post<ApiResponse<BatchImportResponse>>('/officer/packages/batch-import', formData, {
      timeout: 90000
    })
  )
}
