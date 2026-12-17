import http, { isMockMode, unwrapApi } from '@/api/http'
import { mockAdminRegionLookup, mockAdminRegionTree } from '@/api/mock'
import type { AdminRegionLookupResponse, AdminRegionNode, ApiResponse } from '@/types/api'

export async function getAdminRegionTreeApi(): Promise<AdminRegionNode[]> {
  if (isMockMode()) {
    return mockAdminRegionTree()
  }
  return unwrapApi(
    http.get<ApiResponse<AdminRegionNode[]>>('/location/regions/tree', {
      timeout: 15000
    })
  )
}

export async function lookupAdminRegionApi(code: string): Promise<AdminRegionLookupResponse> {
  if (isMockMode()) {
    return mockAdminRegionLookup(code)
  }
  return unwrapApi(
    http.get<ApiResponse<AdminRegionLookupResponse>>('/location/regions/lookup', {
      params: { code }
    })
  )
}
