import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import axios, { AxiosError, AxiosHeaders, type AxiosAdapter, type InternalAxiosRequestConfig } from 'axios'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import http, {
  ACCESS_TOKEN_KEY,
  REFRESH_TOKEN_KEY,
  USER_INFO_KEY,
  resetSessionEpoch
} from '@/api/http'
import router from '@/router'
import { useAuthStore } from '@/stores/auth'
import { parseJpegExifCaptureTimeFromBuffer } from '@/utils/exif'
import {
  formatDateTime,
  getAnnotationCategoryLabel,
  getAnnotationColor,
  getReviewActionLabel,
  getSeverityMeta,
  getSourceLabel,
  resolveMediaUrl
} from '@/utils/format'
import { renderSafeMarkdown } from '@/utils/markdown'
import { validateScoringWeights } from '@/utils/weights'
import ForbiddenView from '@/views/auth/ForbiddenView.vue'

function makeUnauthorizedError(config: InternalAxiosRequestConfig): AxiosError {
  return new AxiosError('Unauthorized', 'ERR_BAD_REQUEST', config, undefined, {
    status: 401,
    statusText: 'Unauthorized',
    headers: {},
    config,
    data: { code: 'UNAUTHORIZED', message: '登录凭证已失效', data: null, traceId: 't-401', timestamp: '' }
  })
}

function buildMinimalExifJpeg(dateTimeOriginal: string, littleEndian: boolean): ArrayBuffer {
  const buf = new ArrayBuffer(128)
  const view = new DataView(buf)
  view.setUint16(0, 0xffd8, false)
  view.setUint16(2, 0xffe1, false)
  view.setUint16(4, 96, false)
  const exifHeader = [0x45, 0x78, 0x69, 0x66, 0x00, 0x00]
  exifHeader.forEach((b, i) => view.setUint8(6 + i, b))

  const tiff = 12
  view.setUint16(tiff, littleEndian ? 0x4949 : 0x4d4d, false)
  view.setUint16(tiff + 2, 0x002a, littleEndian)
  view.setUint32(tiff + 4, 8, littleEndian)

  const ifd0 = tiff + 8
  view.setUint16(ifd0, 1, littleEndian)
  view.setUint16(ifd0 + 2, 0x8769, littleEndian)
  view.setUint16(ifd0 + 4, 4, littleEndian)
  view.setUint32(ifd0 + 6, 1, littleEndian)
  view.setUint32(ifd0 + 10, 26, littleEndian)
  view.setUint32(ifd0 + 14, 0, littleEndian)

  const exifIfd = tiff + 26
  view.setUint16(exifIfd, 1, littleEndian)
  view.setUint16(exifIfd + 2, 0x9003, littleEndian)
  view.setUint16(exifIfd + 4, 2, littleEndian)
  view.setUint32(exifIfd + 6, 20, littleEndian)
  view.setUint32(exifIfd + 10, 44, littleEndian)
  view.setUint32(exifIfd + 14, 0, littleEndian)

  for (let i = 0; i < dateTimeOriginal.length; i += 1) {
    view.setUint8(tiff + 44 + i, dateTimeOriginal.charCodeAt(i))
  }
  view.setUint8(tiff + 44 + dateTimeOriginal.length, 0)
  view.setUint16(102, 0xffd9, false)
  return buf
}

describe('ForbiddenView switch account flow', () => {
  beforeEach(async () => {
    setActivePinia(createPinia())
    localStorage.clear()
    await router.push('/login')
    await router.isReady()
  })

  it('clears auth session before navigating to /login so guestOnly guard does not bounce back', async () => {
    const authStore = useAuthStore()
    authStore.setSession({
      accessToken: 'tok-cit',
      refreshToken: 'ref-cit',
      expiresIn: 7200,
      user: { id: '101', username: 'citizen01', realName: '张市民', badgeNo: null, role: 'ROLE_CITIZEN' }
    })

    await router.push('/403')
    expect(router.currentRoute.value.path).toBe('/403')

    const wrapper = mount(ForbiddenView, {
      global: {
        plugins: [router, ElementPlus]
      }
    })
    await wrapper.find('[data-testid="switch-account-btn"]').trigger('click')
    await flushPromises()

    expect(authStore.isAuthenticated).toBe(false)
    expect(localStorage.getItem(ACCESS_TOKEN_KEY)).toBeNull()
    expect(router.currentRoute.value.path).toBe('/login')
    wrapper.unmount()
  })
})

describe('http.ts refresh concurrency, stale token retry and logout epoch isolation', () => {
  const originalAdapter = http.defaults.adapter

  beforeEach(() => {
    localStorage.clear()
    resetSessionEpoch()
    vi.restoreAllMocks()
  })

  afterEach(() => {
    http.defaults.adapter = originalAdapter
    vi.restoreAllMocks()
  })

  it('shares a single refresh request across concurrent 401s and retries with new token', async () => {
    localStorage.setItem(ACCESS_TOKEN_KEY, 'old-token')
    localStorage.setItem(REFRESH_TOKEN_KEY, 'old-refresh')
    localStorage.setItem(
      USER_INFO_KEY,
      JSON.stringify({ id: '102', username: 'officer01', realName: '李审核', badgeNo: 'JC10001', role: 'ROLE_OFFICER' })
    )

    let resolveRefresh!: (value: unknown) => void
    const refreshPostSpy = vi.spyOn(axios, 'post').mockImplementation(
      () =>
        new Promise((resolve) => {
          resolveRefresh = resolve
        })
    )

    const adapter: AxiosAdapter = async (config) => {
      const authHeader = AxiosHeaders.from(config.headers).get('Authorization')
      if (authHeader === 'Bearer old-token') {
        throw makeUnauthorizedError(config)
      }
      return {
        status: 200,
        statusText: 'OK',
        headers: {},
        config,
        data: { code: 'OK', message: 'ok', data: { path: config.url, authHeader }, traceId: 't-ok', timestamp: '' }
      }
    }
    http.defaults.adapter = adapter

    const p1 = http.get('/officer/queue')
    const p2 = http.get('/officer/reviews/logs')
    await flushPromises()

    expect(refreshPostSpy).toHaveBeenCalledTimes(1)

    resolveRefresh({
      status: 200,
      data: {
        code: 'OK',
        data: {
          accessToken: 'new-token',
          refreshToken: 'new-refresh',
          expiresIn: 7200,
          user: { id: '102', username: 'officer01', realName: '李审核', badgeNo: 'JC10001', role: 'ROLE_OFFICER' }
        }
      }
    })

    const [r1, r2] = await Promise.all([p1, p2])
    expect(r1.data.data.authHeader).toBe('Bearer new-token')
    expect(r2.data.data.authHeader).toBe('Bearer new-token')
    expect(localStorage.getItem(ACCESS_TOKEN_KEY)).toBe('new-token')
  })

  it('retries directly with latest localStorage token when 401 header is stale without calling refresh', async () => {
    localStorage.setItem(ACCESS_TOKEN_KEY, 'stale-token')
    localStorage.setItem(REFRESH_TOKEN_KEY, 'ref-1')
    const refreshPostSpy = vi.spyOn(axios, 'post')

    const adapter: AxiosAdapter = async (config) => {
      const authHeader = AxiosHeaders.from(config.headers).get('Authorization')
      if (authHeader === 'Bearer stale-token') {
        localStorage.setItem(ACCESS_TOKEN_KEY, 'fresh-token')
        throw makeUnauthorizedError(config)
      }
      return {
        status: 200,
        statusText: 'OK',
        headers: {},
        config,
        data: { code: 'OK', message: 'ok', data: { authHeader }, traceId: 't-ok', timestamp: '' }
      }
    }
    http.defaults.adapter = adapter

    const res = await http.get('/citizen/packages')
    expect(refreshPostSpy).not.toHaveBeenCalled()
    expect(res.data.data.authHeader).toBe('Bearer fresh-token')
  })

  it('dispatches zhengshen:auth-expired only once when shared refresh fails', async () => {
    localStorage.setItem(ACCESS_TOKEN_KEY, 'expired-token')
    localStorage.setItem(REFRESH_TOKEN_KEY, 'expired-refresh')

    vi.spyOn(axios, 'post').mockRejectedValue(new Error('refresh failed'))
    const expiredListener = vi.fn()
    window.addEventListener('zhengshen:auth-expired', expiredListener)

    http.defaults.adapter = async (config) => {
      throw makeUnauthorizedError(config)
    }

    const results = await Promise.allSettled([http.get('/a'), http.get('/b')])
    window.removeEventListener('zhengshen:auth-expired', expiredListener)

    expect(results.every((r) => r.status === 'rejected')).toBe(true)
    expect(expiredListener).toHaveBeenCalledTimes(1)
    expect(localStorage.getItem(ACCESS_TOKEN_KEY)).toBeNull()
  })

  it('discards in-flight refresh response after logout resets sessionEpoch', async () => {
    localStorage.setItem(ACCESS_TOKEN_KEY, 'old-token')
    localStorage.setItem(REFRESH_TOKEN_KEY, 'old-refresh')

    let resolveRefresh!: (value: unknown) => void
    vi.spyOn(axios, 'post').mockImplementation(
      () =>
        new Promise((resolve) => {
          resolveRefresh = resolve
        })
    )
    const updatedListener = vi.fn()
    const expiredListener = vi.fn()
    window.addEventListener('zhengshen:auth-updated', updatedListener)
    window.addEventListener('zhengshen:auth-expired', expiredListener)

    http.defaults.adapter = async (config) => {
      throw makeUnauthorizedError(config)
    }

    const reqPromise = http.get('/officer/queue').catch((err) => err)
    await flushPromises()

    localStorage.removeItem(ACCESS_TOKEN_KEY)
    localStorage.removeItem(REFRESH_TOKEN_KEY)
    localStorage.removeItem(USER_INFO_KEY)
    resetSessionEpoch()

    resolveRefresh({
      status: 200,
      data: {
        code: 'OK',
        data: {
          accessToken: 'resurrected-token',
          refreshToken: 'resurrected-refresh',
          expiresIn: 7200,
          user: { id: '102', username: 'officer01', realName: '李审核', badgeNo: 'JC10001', role: 'ROLE_OFFICER' }
        }
      }
    })

    const err = await reqPromise
    window.removeEventListener('zhengshen:auth-updated', updatedListener)
    window.removeEventListener('zhengshen:auth-expired', expiredListener)

    expect(err).toBeInstanceOf(Error)
    expect(localStorage.getItem(ACCESS_TOKEN_KEY)).toBeNull()
    expect(updatedListener).not.toHaveBeenCalled()
    expect(expiredListener).not.toHaveBeenCalled()
  })
})

describe('format.ts timezone, relative URL and enum default branches', () => {
  it('formats UTC Z, +08:00 and naive timestamps consistently in Asia/Shanghai', () => {
    expect(formatDateTime('2026-12-02T00:05:09Z')).toBe('2026-12-02 08:05:09')
    expect(formatDateTime('2026-12-02T16:30:00Z')).toBe('2026-12-03 00:30:00')
    expect(formatDateTime('2026-12-02T08:05:09+08:00')).toBe('2026-12-02 08:05:09')
    expect(formatDateTime('2026-12-02T08:05:09')).toBe('2026-12-02 08:05:09')
    expect(formatDateTime(null)).toBe('-')
    expect(formatDateTime('not-a-date')).toBe('not-a-date')
  })

  it('handles unknown enum values safely via default branches', () => {
    expect(getSeverityMeta('UNKNOWN_SEV')).toEqual({ label: 'UNKNOWN_SEV', type: 'info' })
    expect(getSourceLabel('UNKNOWN_SRC')).toBe('UNKNOWN_SRC')
    expect(getReviewActionLabel('UNKNOWN_ACT')).toBe('UNKNOWN_ACT')
    expect(getAnnotationColor('UNKNOWN_CAT')).toBe('#64748b')
    expect(getAnnotationCategoryLabel('UNKNOWN_CAT')).toBe('UNKNOWN_CAT')
    expect(resolveMediaUrl('api/v1/media/1')).toBe('http://localhost:8080/api/v1/media/1')
  })
})

describe('weights.ts rounds each weight to 4 decimals before checking sum', () => {
  it('accepts four weights whose rounded values sum to 1.0000 and rejects rounded drift > 0.0001', () => {
    const roundedOk = validateScoringWeights({
      wCompleteness: 0.25004,
      wDefect: 0.25004,
      wVision: 0.25004,
      wHotspot: 0.25004,
      tierHighMin: 75,
      tierMinorMin: 40
    })
    expect(roundedOk.valid).toBe(true)
    expect(roundedOk.weightSum).toBe(1)

    const roundedDrift = validateScoringWeights({
      wCompleteness: 0.25006,
      wDefect: 0.25006,
      wVision: 0.25006,
      wHotspot: 0.25006,
      tierHighMin: 75,
      tierMinorMin: 40
    })
    expect(roundedDrift.valid).toBe(false)
    expect(roundedDrift.weightSum).toBe(1.0004)
  })
})

describe('markdown.ts XSS sanitization and link hardening', () => {
  it('strips script, onerror and javascript: URLs while hardening external links', () => {
    const html = renderSafeMarkdown(
      '正文 <script>window.__evil=1</script><img src="x" onerror="alert(1)"> [bad](javascript:alert(1)) [safe](https://example.com)'
    )
    expect(html).not.toContain('<script')
    expect(html).not.toContain('onerror')
    expect(html).not.toContain('javascript:')
    expect(html).toContain('href="https://example.com"')
    expect(html).toContain('target="_blank"')
    expect(html).toContain('rel="noopener noreferrer"')
  })
})

describe('exif.ts JPEG DateTimeOriginal parsing', () => {
  it('parses genuine EXIF DateTimeOriginal in both little-endian and big-endian JPEGs', () => {
    const leBuf = buildMinimalExifJpeg('2026:12:02 07:55:00', true)
    const beBuf = buildMinimalExifJpeg('2026:12:02 07:55:25', false)
    expect(parseJpegExifCaptureTimeFromBuffer(leBuf)).toBe('2026-12-02T07:55:00+08:00')
    expect(parseJpegExifCaptureTimeFromBuffer(beBuf)).toBe('2026-12-02T07:55:25+08:00')
    expect(parseJpegExifCaptureTimeFromBuffer(new Uint8Array([0xff, 0xd8, 0xff, 0xd9]).buffer)).toBeUndefined()
  })
})
