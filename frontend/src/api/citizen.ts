import http, { isMockMode, unwrapApi } from '@/api/http'
import {
  mockCitizenDetail,
  mockCitizenPackages,
  mockLocationSearch,
  mockPrecheck,
  mockRecognizePlate,
  mockReverseGeocode
} from '@/api/mock'
import type {
  ApiResponse,
  CitizenPackageDetail,
  CitizenPackageSummary,
  LocationSearchResponse,
  PackageStatus,
  PackageSubmitResponse,
  PageResult,
  PlateRecognizeResponse,
  PrecheckRequest,
  PrecheckResponse,
  ReverseGeocodeResponse
} from '@/types/api'

export interface CitizenUploadPayload {
  files: File[]
  reportedPlate: string
  locationText: string
  districtCode?: string | null
  gpsLng?: number | null
  gpsLat?: number | null
  description?: string | null
}

export interface CitizenListParams {
  page?: number
  size?: number
  status?: PackageStatus | ''
  reportedPlate?: string
}

export async function submitCitizenPackageApi(payload: CitizenUploadPayload): Promise<PackageSubmitResponse> {
  if (isMockMode()) {
    return {
      packageId: '1890123456789012345',
      packageNo: 'ZS202612021890123456789012345',
      status: 'METADATA_PARSED',
      statusRemark: null,
      isDuplicate: false,
      duplicateOfId: null
    }
  }
  const formData = new FormData()
  for (const file of payload.files) {
    formData.append('files', file)
  }
  formData.append('reportedPlate', payload.reportedPlate.trim())
  formData.append('locationText', payload.locationText.trim())
  if (payload.districtCode && payload.districtCode.trim()) {
    formData.append('districtCode', payload.districtCode.trim())
  }
  if (payload.gpsLng != null && Number.isFinite(payload.gpsLng)) {
    formData.append('gpsLng', String(payload.gpsLng))
  }
  if (payload.gpsLat != null && Number.isFinite(payload.gpsLat)) {
    formData.append('gpsLat', String(payload.gpsLat))
  }
  if (payload.description && payload.description.trim()) {
    formData.append('description', payload.description.trim())
  }

  return unwrapApi(
    http.post<ApiResponse<PackageSubmitResponse>>('/citizen/packages', formData, {
      timeout: 60000
    })
  )
}

export async function precheckCitizenPackageApi(payload: PrecheckRequest): Promise<PrecheckResponse> {
  if (isMockMode()) {
    return mockPrecheck()
  }
  return unwrapApi(http.post<ApiResponse<PrecheckResponse>>('/citizen/packages/precheck', payload))
}

export async function recognizeCitizenPlateApi(files: File[]): Promise<PlateRecognizeResponse> {
  if (isMockMode()) {
    return mockRecognizePlate(files)
  }
  const formData = new FormData()
  for (const file of files) {
    formData.append('files', file)
  }
  return unwrapApi(
    http.post<ApiResponse<PlateRecognizeResponse>>('/citizen/packages/recognize-plate', formData, {
      timeout: 35000
    })
  )
}

export async function listCitizenPackagesApi(
  params: CitizenListParams = {}
): Promise<PageResult<CitizenPackageSummary>> {
  if (isMockMode()) {
    return mockCitizenPackages()
  }
  const query: Record<string, string | number> = {
    page: params.page ?? 1,
    size: params.size ?? 20
  }
  if (params.status) {
    query.status = params.status
  }
  if (params.reportedPlate && params.reportedPlate.trim()) {
    query.reportedPlate = params.reportedPlate.trim()
  }
  return unwrapApi(http.get<ApiResponse<PageResult<CitizenPackageSummary>>>('/citizen/packages', { params: query }))
}

export async function getCitizenPackageDetailApi(id: string): Promise<CitizenPackageDetail> {
  if (isMockMode()) {
    return mockCitizenDetail(id)
  }
  return unwrapApi(http.get<ApiResponse<CitizenPackageDetail>>(`/citizen/packages/${encodeURIComponent(id)}`))
}

export async function reverseGeocodeApi(lng: number, lat: number): Promise<ReverseGeocodeResponse> {
  if (isMockMode()) {
    return mockReverseGeocode()
  }
  return unwrapApi(
    http.get<ApiResponse<ReverseGeocodeResponse>>('/citizen/location/reverse', {
      params: { lng, lat }
    })
  )
}

export async function searchCitizenLocationApi(
  keyword: string,
  city?: string,
  limit = 10
): Promise<LocationSearchResponse> {
  if (isMockMode()) {
    return mockLocationSearch(keyword)
  }
  const params: Record<string, string | number> = {
    keyword: keyword.trim(),
    limit
  }
  if (city && city.trim()) {
    params.city = city.trim()
  }
  return unwrapApi(
    http.get<ApiResponse<LocationSearchResponse>>('/citizen/location/search', {
      params
    })
  )
}
