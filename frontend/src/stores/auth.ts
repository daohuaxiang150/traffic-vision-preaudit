import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { getMeApi, loginApi, registerApi } from '@/api/auth'
import { ACCESS_TOKEN_KEY, REFRESH_TOKEN_KEY, USER_INFO_KEY, resetSessionEpoch } from '@/api/http'
import type { AuthTokenResponse, LoginRequest, RegisterRequest, UserInfo, UserRole } from '@/types/api'

export function getHomePathByRole(role: UserRole | null | undefined): string {
  switch (role) {
    case 'ROLE_CITIZEN':
      return '/citizen/upload'
    case 'ROLE_OFFICER':
      return '/officer/queue'
    case 'ROLE_ADMIN':
      return '/admin/dashboard'
    default:
      return '/login'
  }
}

export const useAuthStore = defineStore('auth', () => {
  const accessToken = ref<string>(localStorage.getItem(ACCESS_TOKEN_KEY) || '')
  const refreshToken = ref<string>(localStorage.getItem(REFRESH_TOKEN_KEY) || '')
  const user = ref<UserInfo | null>(parseStoredUser())
  const sessionVerified = ref<boolean>(false)
  let pendingProfilePromise: Promise<UserInfo | null> | null = null

  const isAuthenticated = computed(() => Boolean(accessToken.value && user.value))
  const role = computed<UserRole | null>(() => user.value?.role ?? null)
  const isOfficer = computed(() => user.value?.role === 'ROLE_OFFICER')
  const isAdmin = computed(() => user.value?.role === 'ROLE_ADMIN')
  const isCitizen = computed(() => user.value?.role === 'ROLE_CITIZEN')

  function syncSession(payload: AuthTokenResponse) {
    accessToken.value = payload.accessToken
    refreshToken.value = payload.refreshToken
    user.value = payload.user
    sessionVerified.value = true
  }

  function setSession(payload: AuthTokenResponse) {
    resetSessionEpoch()
    accessToken.value = payload.accessToken
    refreshToken.value = payload.refreshToken
    user.value = payload.user
    sessionVerified.value = true
    localStorage.setItem(ACCESS_TOKEN_KEY, payload.accessToken)
    localStorage.setItem(REFRESH_TOKEN_KEY, payload.refreshToken)
    localStorage.setItem(USER_INFO_KEY, JSON.stringify(payload.user))
  }

  function clearSession(syncStorage = true) {
    accessToken.value = ''
    refreshToken.value = ''
    user.value = null
    sessionVerified.value = false
    pendingProfilePromise = null
    if (syncStorage) {
      resetSessionEpoch()
      localStorage.removeItem(ACCESS_TOKEN_KEY)
      localStorage.removeItem(REFRESH_TOKEN_KEY)
      localStorage.removeItem(USER_INFO_KEY)
    }
  }

  async function login(payload: LoginRequest): Promise<AuthTokenResponse> {
    const res = await loginApi(payload)
    setSession(res)
    return res
  }

  async function register(payload: RegisterRequest): Promise<AuthTokenResponse> {
    const res = await registerApi(payload)
    setSession(res)
    return res
  }

  async function fetchCurrentUser(): Promise<UserInfo | null> {
    const tokenAtStart = accessToken.value
    if (!tokenAtStart) {
      sessionVerified.value = false
      return null
    }
    if (!pendingProfilePromise) {
      pendingProfilePromise = getMeApi()
        .then((profile) => {
          if (!accessToken.value) {
            return null
          }
          user.value = profile
          sessionVerified.value = true
          localStorage.setItem(USER_INFO_KEY, JSON.stringify(profile))
          return profile
        })
        .catch(() => {
          if (accessToken.value === tokenAtStart) {
            clearSession()
          }
          return null
        })
        .finally(() => {
          pendingProfilePromise = null
        })
    }
    return pendingProfilePromise
  }

  return {
    accessToken,
    refreshToken,
    user,
    sessionVerified,
    isAuthenticated,
    role,
    isOfficer,
    isAdmin,
    isCitizen,
    syncSession,
    setSession,
    clearSession,
    login,
    register,
    fetchCurrentUser
  }
})

function parseStoredUser(): UserInfo | null {
  const raw = localStorage.getItem(USER_INFO_KEY)
  if (!raw) {
    return null
  }
  try {
    return JSON.parse(raw) as UserInfo
  } catch {
    return null
  }
}
