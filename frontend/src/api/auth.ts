import http, { isMockMode, unwrapApi } from '@/api/http'
import { mockCurrentUser, mockLogin, mockRegister } from '@/api/mock'
import type {
  ApiResponse,
  AuthTokenResponse,
  LoginRequest,
  RegisterRequest,
  UserInfo
} from '@/types/api'

export async function loginApi(payload: LoginRequest): Promise<AuthTokenResponse> {
  if (isMockMode()) {
    return mockLogin(payload.username)
  }
  return unwrapApi(http.post<ApiResponse<AuthTokenResponse>>('/auth/login', payload))
}

export async function registerApi(payload: RegisterRequest): Promise<AuthTokenResponse> {
  if (isMockMode()) {
    return mockRegister(payload)
  }
  return unwrapApi(http.post<ApiResponse<AuthTokenResponse>>('/auth/register', payload))
}

export async function getMeApi(): Promise<UserInfo> {
  if (isMockMode()) {
    return mockCurrentUser()
  }
  return unwrapApi(http.get<ApiResponse<UserInfo>>('/auth/me'))
}
