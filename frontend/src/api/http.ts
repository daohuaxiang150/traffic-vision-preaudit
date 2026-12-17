import axios, { type AxiosError, type AxiosResponse, type InternalAxiosRequestConfig } from 'axios'
import type { ApiResponse, AuthTokenResponse, ErrorCode } from '@/types/api'

export const ACCESS_TOKEN_KEY = 'zhengshen_access_token'
export const REFRESH_TOKEN_KEY = 'zhengshen_refresh_token'
export const USER_INFO_KEY = 'zhengshen_user'

export class ApiError extends Error {
  readonly httpStatus: number
  readonly code: ErrorCode
  readonly traceId?: string

  constructor(message: string, httpStatus: number, code: ErrorCode = 'INTERNAL_ERROR', traceId?: string) {
    super(message)
    this.name = 'ApiError'
    this.httpStatus = httpStatus
    this.code = code
    this.traceId = traceId
  }
}

export function isMockMode(): boolean {
  return import.meta.env.VITE_USE_MOCK === 'true'
}

export const apiBaseUrl = import.meta.env.VITE_API_BASE_URL || 'http://localhost:8080/api/v1'

const http = axios.create({
  baseURL: apiBaseUrl,
  timeout: 20000
})

let refreshPromise: Promise<string | null> | null = null
let refreshPromiseEpoch = -1
let sessionEpoch = 0
let expiredNotifiedEpoch = -1

export function resetSessionEpoch(): void {
  sessionEpoch += 1
  refreshPromise = null
  refreshPromiseEpoch = -1
}

function extractBearerToken(config: InternalAxiosRequestConfig): string | null {
  const headers = config.headers as
    | { get?: (name: string) => unknown; Authorization?: unknown; authorization?: unknown }
    | undefined
  const raw =
    typeof headers?.get === 'function'
      ? headers.get('Authorization')
      : (headers?.Authorization ?? headers?.authorization)
  if (typeof raw !== 'string') {
    return null
  }
  const match = /^Bearer\s+(.+)$/i.exec(raw.trim())
  return match ? match[1] : null
}

async function tryRefreshAccessToken(startEpoch: number): Promise<{ token: string | null; stale: boolean }> {
  const refreshToken = localStorage.getItem(REFRESH_TOKEN_KEY)
  if (!refreshToken || sessionEpoch !== startEpoch) {
    return { token: null, stale: sessionEpoch !== startEpoch }
  }
  if (!refreshPromise || refreshPromiseEpoch !== startEpoch) {
    refreshPromiseEpoch = startEpoch
    const currentPromise = axios
      .post<ApiResponse<AuthTokenResponse>>(`${apiBaseUrl}/auth/refresh`, { refreshToken }, { timeout: 10000 })
      .then((res) => {
        if (sessionEpoch !== startEpoch) {
          return null
        }
        const body = res.data
        if (body && body.code === 'OK' && body.data?.accessToken) {
          localStorage.setItem(ACCESS_TOKEN_KEY, body.data.accessToken)
          localStorage.setItem(REFRESH_TOKEN_KEY, body.data.refreshToken)
          localStorage.setItem(USER_INFO_KEY, JSON.stringify(body.data.user))
          window.dispatchEvent(new CustomEvent('zhengshen:auth-updated', { detail: body.data }))
          return body.data.accessToken
        }
        return null
      })
      .catch(() => null)
      .finally(() => {
        if (refreshPromise === currentPromise) {
          refreshPromise = null
          refreshPromiseEpoch = -1
        }
      })
    refreshPromise = currentPromise
  }
  const token = await refreshPromise
  if (sessionEpoch !== startEpoch) {
    return { token: null, stale: true }
  }
  return { token, stale: false }
}

function clearAuthAndNotify(expectedEpoch: number): void {
  if (expiredNotifiedEpoch === expectedEpoch || sessionEpoch !== expectedEpoch) {
    return
  }
  expiredNotifiedEpoch = expectedEpoch
  sessionEpoch += 1
  refreshPromise = null
  refreshPromiseEpoch = -1
  localStorage.removeItem(ACCESS_TOKEN_KEY)
  localStorage.removeItem(REFRESH_TOKEN_KEY)
  localStorage.removeItem(USER_INFO_KEY)
  window.dispatchEvent(new CustomEvent('zhengshen:auth-expired'))
}

interface RetryableConfig extends InternalAxiosRequestConfig {
  _retried?: boolean
  _sessionEpoch?: number
}

http.interceptors.request.use((config) => {
  const retryable = config as RetryableConfig
  retryable._sessionEpoch = sessionEpoch
  const token = localStorage.getItem(ACCESS_TOKEN_KEY)
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

http.interceptors.response.use(
  (response) => response,
  async (error: AxiosError<ApiResponse<unknown>>) => {
    const config = error.config as RetryableConfig | undefined
    const status = error.response?.status ?? 0
    const url = config?.url ?? ''
    const isAuthEndpoint =
      url.includes('/auth/login') || url.includes('/auth/register') || url.includes('/auth/refresh')

    if (status === 401 && config && !config._retried && !isAuthEndpoint) {
      const startEpoch = config._sessionEpoch ?? sessionEpoch
      if (startEpoch === sessionEpoch) {
        config._retried = true
        const sentToken = extractBearerToken(config)
        const latestToken = localStorage.getItem(ACCESS_TOKEN_KEY)
        if (latestToken && sentToken && latestToken !== sentToken) {
          config.headers.Authorization = `Bearer ${latestToken}`
          return http.request(config)
        }
        const { token: newToken, stale } = await tryRefreshAccessToken(startEpoch)
        if (newToken && sessionEpoch === startEpoch) {
          config.headers.Authorization = `Bearer ${newToken}`
          return http.request(config)
        }
        if (!stale) {
          clearAuthAndNotify(startEpoch)
        }
      }
    }

    const payload = error.response?.data
    const message = payload?.message || error.message || '网络请求失败，请稍后重试'
    const code: ErrorCode =
      payload?.code ||
      (status === 401
        ? 'UNAUTHORIZED'
        : status === 403
          ? 'FORBIDDEN'
          : status === 404
            ? 'NOT_FOUND'
            : status === 409
              ? 'STATE_CONFLICT'
              : 'INTERNAL_ERROR')
    return Promise.reject(new ApiError(message, status, code, payload?.traceId))
  }
)

export async function unwrapApi<T>(request: Promise<AxiosResponse<ApiResponse<T>>>): Promise<T> {
  const response = await request
  const body = response.data
  if (!body || body.code !== 'OK') {
    throw new ApiError(
      body?.message || '服务响应异常',
      response.status,
      body?.code || 'INTERNAL_ERROR',
      body?.traceId
    )
  }
  return body.data
}

export default http
