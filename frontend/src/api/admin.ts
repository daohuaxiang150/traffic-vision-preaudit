import http, { isMockMode, unwrapApi } from '@/api/http'
import {
  mockAnalyticsDefects,
  mockAnalyticsHeatmap,
  mockAnalyticsOverview,
  mockAnalyticsTrend,
  mockClauses,
  mockCreateClause,
  mockCreateUser,
  mockDeleteClause,
  mockOrchestratorHealth,
  mockRerunPackage,
  mockRules,
  mockUpdateClause,
  mockUpdateRule,
  mockUpdateUser,
  mockUpdateUserStatus,
  mockUpdateWeights,
  mockUsers,
  mockWeights
} from '@/api/mock'
import type {
  ActionResult,
  AdminCreateUserRequest,
  AdminUpdateRuleRequest,
  AdminUpdateUserRequest,
  AdminUpdateUserStatusRequest,
  AdminUserItem,
  AnalyticsOverview,
  ApiResponse,
  DailyTrendItem,
  DefectDistributionItem,
  DistrictHeatmapItem,
  NormClauseUpsertRequest,
  NormKnowledgeClauseItem,
  OrchestratorHealthResponse,
  OrchestratorRerunResponse,
  PageResult,
  RuleConfigItem,
  ScoringWeightsPayload,
  ScoringWeightsUpdateRequest,
  UserRole,
  UserStatus
} from '@/types/api'

export interface AdminUserQueryParams {
  page?: number
  size?: number
  role?: UserRole | ''
  status?: UserStatus | ''
  keyword?: string
}

export interface AdminClauseQueryParams {
  page?: number
  size?: number
  defectCodeRef?: string
  enabled?: boolean | ''
  keyword?: string
}

export async function listAdminUsersApi(params: AdminUserQueryParams = {}): Promise<PageResult<AdminUserItem>> {
  if (isMockMode()) {
    return mockUsers()
  }
  const query: Record<string, string | number> = {
    page: params.page ?? 1,
    size: params.size ?? 20
  }
  if (params.role) {
    query.role = params.role
  }
  if (params.status) {
    query.status = params.status
  }
  if (params.keyword && params.keyword.trim()) {
    query.keyword = params.keyword.trim()
  }
  return unwrapApi(http.get<ApiResponse<PageResult<AdminUserItem>>>('/admin/users', { params: query }))
}

export async function createAdminUserApi(payload: AdminCreateUserRequest): Promise<AdminUserItem> {
  if (isMockMode()) {
    return mockCreateUser(payload)
  }
  return unwrapApi(http.post<ApiResponse<AdminUserItem>>('/admin/users', payload))
}

export async function updateAdminUserApi(id: string, payload: AdminUpdateUserRequest): Promise<AdminUserItem> {
  if (isMockMode()) {
    return mockUpdateUser(id, payload)
  }
  return unwrapApi(http.put<ApiResponse<AdminUserItem>>(`/admin/users/${encodeURIComponent(id)}`, payload))
}

export async function updateAdminUserStatusApi(
  id: string,
  payload: AdminUpdateUserStatusRequest
): Promise<AdminUserItem> {
  if (isMockMode()) {
    return mockUpdateUserStatus(id, payload)
  }
  return unwrapApi(
    http.patch<ApiResponse<AdminUserItem>>(`/admin/users/${encodeURIComponent(id)}/status`, payload)
  )
}

export async function listAdminRulesApi(): Promise<RuleConfigItem[]> {
  if (isMockMode()) {
    return mockRules()
  }
  return unwrapApi(http.get<ApiResponse<RuleConfigItem[]>>('/admin/rules'))
}

export async function updateAdminRuleApi(
  ruleCode: string,
  payload: AdminUpdateRuleRequest
): Promise<RuleConfigItem> {
  if (isMockMode()) {
    return mockUpdateRule(ruleCode, payload)
  }
  return unwrapApi(
    http.put<ApiResponse<RuleConfigItem>>(`/admin/rules/${encodeURIComponent(ruleCode)}`, payload)
  )
}

export async function getAdminWeightsApi(): Promise<ScoringWeightsPayload> {
  if (isMockMode()) {
    return mockWeights()
  }
  return unwrapApi(http.get<ApiResponse<ScoringWeightsPayload>>('/admin/weights'))
}

export async function updateAdminWeightsApi(
  payload: ScoringWeightsUpdateRequest
): Promise<ScoringWeightsPayload> {
  if (isMockMode()) {
    return mockUpdateWeights(payload)
  }
  return unwrapApi(http.put<ApiResponse<ScoringWeightsPayload>>('/admin/weights', payload))
}

export async function listAdminClausesApi(
  params: AdminClauseQueryParams = {}
): Promise<PageResult<NormKnowledgeClauseItem>> {
  if (isMockMode()) {
    return mockClauses()
  }
  const query: Record<string, string | number | boolean> = {
    page: params.page ?? 1,
    size: params.size ?? 20
  }
  if (params.defectCodeRef && params.defectCodeRef.trim()) {
    query.defectCodeRef = params.defectCodeRef.trim()
  }
  if (typeof params.enabled === 'boolean') {
    query.enabled = params.enabled
  }
  if (params.keyword && params.keyword.trim()) {
    query.keyword = params.keyword.trim()
  }
  return unwrapApi(http.get<ApiResponse<PageResult<NormKnowledgeClauseItem>>>('/admin/clauses', { params: query }))
}

export async function createAdminClauseApi(
  payload: NormClauseUpsertRequest
): Promise<NormKnowledgeClauseItem> {
  if (isMockMode()) {
    return mockCreateClause(payload)
  }
  return unwrapApi(http.post<ApiResponse<NormKnowledgeClauseItem>>('/admin/clauses', payload))
}

export async function updateAdminClauseApi(
  id: string,
  payload: NormClauseUpsertRequest
): Promise<NormKnowledgeClauseItem> {
  if (isMockMode()) {
    return mockUpdateClause(id, payload)
  }
  return unwrapApi(
    http.put<ApiResponse<NormKnowledgeClauseItem>>(`/admin/clauses/${encodeURIComponent(id)}`, payload)
  )
}

export async function deleteAdminClauseApi(id: string): Promise<ActionResult> {
  if (isMockMode()) {
    return mockDeleteClause(id)
  }
  return unwrapApi(http.delete<ApiResponse<ActionResult>>(`/admin/clauses/${encodeURIComponent(id)}`))
}

export async function getAnalyticsOverviewApi(days = 30): Promise<AnalyticsOverview> {
  if (isMockMode()) {
    return mockAnalyticsOverview()
  }
  return unwrapApi(http.get<ApiResponse<AnalyticsOverview>>('/admin/analytics/overview', { params: { days } }))
}

export async function getAnalyticsDefectsApi(days = 30): Promise<DefectDistributionItem[]> {
  if (isMockMode()) {
    return mockAnalyticsDefects()
  }
  return unwrapApi(
    http.get<ApiResponse<DefectDistributionItem[]>>('/admin/analytics/defects', { params: { days } })
  )
}

export async function getAnalyticsHeatmapApi(days = 30): Promise<DistrictHeatmapItem[]> {
  if (isMockMode()) {
    return mockAnalyticsHeatmap()
  }
  return unwrapApi(
    http.get<ApiResponse<DistrictHeatmapItem[]>>('/admin/analytics/heatmap', { params: { days } })
  )
}

export async function getAnalyticsTrendApi(days = 14): Promise<DailyTrendItem[]> {
  if (isMockMode()) {
    return mockAnalyticsTrend()
  }
  return unwrapApi(http.get<ApiResponse<DailyTrendItem[]>>('/admin/analytics/trend', { params: { days } }))
}

export async function getOrchestratorHealthApi(): Promise<OrchestratorHealthResponse> {
  if (isMockMode()) {
    return mockOrchestratorHealth()
  }
  return unwrapApi(http.get<ApiResponse<OrchestratorHealthResponse>>('/internal/orchestrator/health'))
}

export async function rerunPackagePipelineApi(packageId: string): Promise<OrchestratorRerunResponse> {
  if (isMockMode()) {
    return mockRerunPackage(packageId)
  }
  return unwrapApi(
    http.post<ApiResponse<OrchestratorRerunResponse>>(
      `/internal/orchestrator/packages/${encodeURIComponent(packageId)}/rerun`
    )
  )
}
