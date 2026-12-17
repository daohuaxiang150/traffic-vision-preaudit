import { beforeEach, describe, expect, it } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import router from '@/router'
import { useAuthStore } from '@/stores/auth'
import { resolveMediaUrl } from '@/utils/format'

describe('Router role isolation and media URL resolution', () => {
  beforeEach(async () => {
    setActivePinia(createPinia())
    localStorage.clear()
    await router.push('/login')
    await router.isReady()
  })

  it('redirects unauthenticated users to /login and blocks cross-role routes with /403', async () => {
    await router.push('/officer/queue')
    expect(router.currentRoute.value.path).toBe('/login')

    const authStore = useAuthStore()
    authStore.setSession({
      accessToken: 'tok-cit',
      refreshToken: 'ref-cit',
      expiresIn: 7200,
      user: { id: '101', username: 'citizen01', realName: '张市民', badgeNo: null, role: 'ROLE_CITIZEN' }
    })

    await router.push('/officer/queue')
    expect(router.currentRoute.value.path).toBe('/403')

    await router.push('/admin/dashboard')
    expect(router.currentRoute.value.path).toBe('/403')

    await router.push('/citizen/upload')
    expect(router.currentRoute.value.path).toBe('/citizen/upload')
  })

  it('resolves relative backend media ticket URLs against API origin without mutating absolute URLs', () => {
    expect(resolveMediaUrl('/api/v1/media/1890123456789012345?ticket=abc')).toBe(
      'http://localhost:8080/api/v1/media/1890123456789012345?ticket=abc'
    )
    expect(resolveMediaUrl('https://cdn.example.com/demo.jpg')).toBe('https://cdn.example.com/demo.jpg')
    expect(resolveMediaUrl('data:image/png;base64,AAA')).toBe('data:image/png;base64,AAA')
  })
})
