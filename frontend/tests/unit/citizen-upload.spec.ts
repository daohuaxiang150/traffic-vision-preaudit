import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { resetRegionCache } from '@/utils/regions'
import CitizenUploadView from '@/views/citizen/CitizenUploadView.vue'

const mockPrecheck = vi.fn()
const mockRecognizePlate = vi.fn()
const mockReverseGeocode = vi.fn()
const mockSearchLocation = vi.fn()
const mockSubmitPackage = vi.fn()
const mockGetRegionTree = vi.fn()

vi.mock('@/api/citizen', () => ({
  precheckCitizenPackageApi: (...args: unknown[]) => mockPrecheck(...args),
  recognizeCitizenPlateApi: (...args: unknown[]) => mockRecognizePlate(...args),
  reverseGeocodeApi: (...args: unknown[]) => mockReverseGeocode(...args),
  searchCitizenLocationApi: (...args: unknown[]) => mockSearchLocation(...args),
  submitCitizenPackageApi: (...args: unknown[]) => mockSubmitPackage(...args)
}))

vi.mock('@/api/location', () => ({
  getAdminRegionTreeApi: (...args: unknown[]) => mockGetRegionTree(...args)
}))

vi.mock('@/utils/amapLoader', () => ({
  hasAmapJsKey: () => false,
  loadAmapJsApi: vi.fn()
}))

async function mountUploadView() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/citizen/upload', component: CitizenUploadView },
      { path: '/citizen/packages', component: { template: '<div />' } },
      { path: '/citizen/packages/:id', component: { template: '<div />' } }
    ]
  })
  await router.push('/citizen/upload')
  await router.isReady()

  const wrapper = mount(CitizenUploadView, {
    global: {
      plugins: [router, ElementPlus]
    }
  })
  return { wrapper, router }
}

describe('CitizenUploadView precheck, geolocation degradation and duplicate handling', () => {
  const originalIsSecureContext = Object.getOwnPropertyDescriptor(window, 'isSecureContext')
  const originalGeolocation = Object.getOwnPropertyDescriptor(navigator, 'geolocation')
  const mountedWrappers: VueWrapper[] = []

  afterEach(() => {
    while (mountedWrappers.length > 0) {
      mountedWrappers.pop()?.unmount()
    }
    if (originalIsSecureContext) {
      Object.defineProperty(window, 'isSecureContext', originalIsSecureContext)
    } else {
      Reflect.deleteProperty(window, 'isSecureContext')
    }
    if (originalGeolocation) {
      Object.defineProperty(navigator, 'geolocation', originalGeolocation)
    } else {
      Reflect.deleteProperty(navigator, 'geolocation')
    }
  })

  beforeEach(() => {
    vi.clearAllMocks()
    resetRegionCache()
    mockGetRegionTree.mockResolvedValue([
      {
        code: '110000',
        name: '北京市',
        level: 1,
        centerLng: 116.399042,
        centerLat: 39.903585,
        children: [
          { code: '110105', name: '朝阳区', level: 3, centerLng: 116.480327, centerLat: 39.920209, children: [] },
          { code: '110108', name: '海淀区', level: 3, centerLng: 116.304228, centerLat: 39.954805, children: [] }
        ]
      },
      {
        code: '440000',
        name: '广东省',
        level: 1,
        centerLng: 113.27536,
        centerLat: 23.127762,
        children: [
          {
            code: '440300',
            name: '深圳市',
            level: 2,
            centerLng: 114.080876,
            centerLat: 22.549944,
            children: [
              { code: '440305', name: '南山区', level: 3, centerLng: 113.924569, centerLat: 22.534263, children: [] }
            ]
          }
        ]
      }
    ])
    mockRecognizePlate.mockResolvedValue({
      recognized: true,
      degraded: false,
      bestPlate: '京AT0001',
      bestConfidence: 0.962,
      candidates: [
        {
          plate: '京AT0001',
          confidence: 0.962,
          sourceFileIndex: 0,
          sourceFileName: 'sample.jpg',
          mediaType: 'PHOTO',
          keyframeIndex: null,
          timestampSec: null,
          bbox: { x: 0.25, y: 0.5, w: 0.25, h: 0.1 },
          framePreviewBase64: null
        },
        {
          plate: '沪B88888',
          confidence: 0.78,
          sourceFileIndex: 0,
          sourceFileName: 'sample.jpg',
          mediaType: 'PHOTO',
          keyframeIndex: null,
          timestampSec: null,
          bbox: { x: 0.6, y: 0.5, w: 0.2, h: 0.08 },
          framePreviewBase64: null
        }
      ],
      sampledFrameCount: 1,
      truncated: false,
      message: '已从 1 帧画面中识别出 2 个候选号牌，请核对实拍画面后确认填入。'
    })
    mockSearchLocation.mockResolvedValue({
      source: 'MOCK',
      items: [
        {
          name: '南山区',
          address: '广东省深圳市南山区中心附近',
          districtCode: '440305',
          districtName: '南山区',
          city: '深圳市',
          province: '广东省',
          lng: 113.924569,
          lat: 22.534263
        }
      ]
    })
    mockPrecheck.mockResolvedValue({
      passed: false,
      warnings: [
        { code: 'R01_PHOTO_MIN_COUNT', severity: 'HARD', message: '纯照片模式建议至少上传 2 张照片' }
      ]
    })
    mockReverseGeocode.mockResolvedValue({
      locationText: '北京市海淀区中关村南大街演示路段',
      districtCode: '110108',
      districtName: '海淀区',
      city: '北京市',
      province: '北京市',
      source: 'MOCK'
    })
    mockSubmitPackage.mockResolvedValue({
      packageId: '1890123456789012999',
      packageNo: 'ZS202612021890123456789012999',
      status: 'DUPLICATE_BLOCKED',
      statusRemark: '命中媒体哈希重复拦截，已关联原证据包',
      isDuplicate: true,
      duplicateOfId: '1890123456789012111'
    })
  })

  it('runs precheck on file selection and handles geolocation permission denial gracefully', async () => {
    Object.defineProperty(window, 'isSecureContext', { value: true, configurable: true })
    Object.defineProperty(navigator, 'geolocation', {
      value: {
        getCurrentPosition: (_ok: PositionCallback, err?: PositionErrorCallback) => {
          err?.({ code: 1, message: 'User denied Geolocation' } as GeolocationPositionError)
        }
      },
      configurable: true
    })

    const { wrapper } = await mountUploadView()
    mountedWrappers.push(wrapper)
    const inputEl = wrapper.find('[data-testid="upload-file-input"]').element as HTMLInputElement
    const file = new File([new Uint8Array([0xff, 0xd8, 0xff])], 'sample.jpg', {
      type: 'image/jpeg',
      lastModified: 1700000000000
    })
    Object.defineProperty(inputEl, 'files', { value: [file], configurable: true })
    await wrapper.find('[data-testid="upload-file-input"]').trigger('change')
    await flushPromises()

    expect(mockPrecheck).toHaveBeenCalledTimes(1)
    expect(mockPrecheck.mock.calls[0][0].mediaItems[0].captureTime).toBeUndefined()
    expect(wrapper.find('[data-testid="precheck-bar"]').text()).toContain('纯照片模式建议至少上传 2 张照片')

    await wrapper.find('[data-testid="auto-locate-btn"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-testid="location-notice"]').text()).toContain('不影响手动填报')
  })

  it('auto-fills address from reverse geocode and renders HTTP 200 DUPLICATE_BLOCKED prompt card', async () => {
    Object.defineProperty(window, 'isSecureContext', { value: true, configurable: true })
    Object.defineProperty(navigator, 'geolocation', {
      value: {
        getCurrentPosition: (ok: PositionCallback) => {
          ok({
            coords: { longitude: 116.3264, latitude: 39.9612 }
          } as GeolocationPosition)
        }
      },
      configurable: true
    })

    const { wrapper, router } = await mountUploadView()
    mountedWrappers.push(wrapper)
    await wrapper.find('[data-testid="auto-locate-btn"]').trigger('click')
    await flushPromises()

    expect(mockReverseGeocode).toHaveBeenCalledWith(116.3264, 39.9612)
    expect(
      (wrapper.find('[data-testid="input-location-text"]').element as HTMLInputElement).value
    ).toBe('北京市海淀区中关村南大街演示路段')

    await wrapper.find('[data-testid="input-reported-plate"]').setValue('京A·T0001')

    const inputEl = wrapper.find('[data-testid="upload-file-input"]').element as HTMLInputElement
    const file = new File([new Uint8Array([0xff, 0xd8, 0xff])], 'dup.jpg', { type: 'image/jpeg' })
    Object.defineProperty(inputEl, 'files', { value: [file], configurable: true })
    await wrapper.find('[data-testid="upload-file-input"]').trigger('change')
    await flushPromises()

    await wrapper.find('[data-testid="submit-package-btn"]').trigger('click')
    await flushPromises()

    expect(mockSubmitPackage).toHaveBeenCalledTimes(1)
    expect(wrapper.find('[data-testid="duplicate-result-card"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="duplicate-result-card"]').text()).toContain('重复证据拦截')

    await wrapper.find('[data-testid="duplicate-jump-detail"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/citizen/packages/1890123456789012111')
  })

  it('requires secondary confirmation for plate recognition, supports manual correction and flags stale media', async () => {
    const { wrapper } = await mountUploadView()
    mountedWrappers.push(wrapper)
    await flushPromises()

    const inputEl = wrapper.find('[data-testid="upload-file-input"]').element as HTMLInputElement
    const file = new File([new Uint8Array([0xff, 0xd8, 0xff])], 'sample.jpg', { type: 'image/jpeg' })
    Object.defineProperty(inputEl, 'files', { value: [file], configurable: true })
    await wrapper.find('[data-testid="upload-file-input"]').trigger('change')
    await flushPromises()

    await wrapper.find('[data-testid="recognize-plate-btn"]').trigger('click')
    await flushPromises()
    expect(mockRecognizePlate).toHaveBeenCalledTimes(1)

    const cancelBtn = wrapper.find('[data-testid="plate-confirm-cancel-btn"]')
    expect(cancelBtn.exists()).toBe(true)
    await cancelBtn.trigger('click')
    await flushPromises()
    expect((wrapper.find('[data-testid="input-reported-plate"]').element as HTMLInputElement).value).toBe('')

    await wrapper.find('[data-testid="recognize-plate-btn"]').trigger('click')
    await flushPromises()
    const confirmInput = wrapper.find('[data-testid="plate-confirm-input"]')
    expect((confirmInput.element as HTMLInputElement).value).toBe('京AT0001')
    await confirmInput.setValue('京AT0009')
    await flushPromises()
    await wrapper.find('[data-testid="plate-confirm-submit-btn"]').trigger('click')
    await flushPromises()

    expect((wrapper.find('[data-testid="input-reported-plate"]').element as HTMLInputElement).value).toBe('京AT0009')
    expect(wrapper.find('[data-testid="plate-confirm-badge"]').text()).toContain('人工修正')

    const file2 = new File([new Uint8Array([0xff, 0xd8, 0xff])], 'second.jpg', { type: 'image/jpeg' })
    Object.defineProperty(inputEl, 'files', { value: [file2], configurable: true })
    await wrapper.find('[data-testid="upload-file-input"]').trigger('change')
    await flushPromises()
    expect(wrapper.find('[data-testid="plate-stale-notice"]').exists()).toBe(true)
  })

  it('opens offline map picker, searches location and fills WGS-84 and district code on confirm', async () => {
    const { wrapper } = await mountUploadView()
    mountedWrappers.push(wrapper)
    await flushPromises()

    await wrapper.find('[data-testid="open-map-picker-btn"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-testid="offline-map-canvas"]').exists()).toBe(true)

    const searchInput = wrapper.find('[data-testid="map-search-input"]')
    expect(searchInput.exists()).toBe(true)
    await searchInput.setValue('南山区')
    await flushPromises()

    await wrapper.find('[data-testid="map-search-btn"]').trigger('click')
    await flushPromises()
    expect(mockSearchLocation).toHaveBeenCalledWith('南山区', undefined, 10)

    const firstResult = wrapper.find('[data-testid="map-search-item-0"]')
    expect(firstResult.exists()).toBe(true)
    await firstResult.trigger('click')
    await flushPromises()

    await wrapper.find('[data-testid="map-confirm-btn"]').trigger('click')
    await flushPromises()

    expect((wrapper.find('[data-testid="input-location-text"]').element as HTMLInputElement).value).toBe(
      '广东省深圳市南山区中心附近'
    )
    expect((wrapper.find('[data-testid="input-district-code"]').element as HTMLInputElement).value).toBe('440305')
  })

  it('displays EXIF GPS prompt banner when photo contains GPS and auto-fills address and district code on click', async () => {
    const tiffLen = 200
    const segLen = 2 + 6 + tiffLen
    const buf = new ArrayBuffer(2 + 2 + segLen + 2)
    const view = new DataView(buf)
    const bytes = new Uint8Array(buf)
    view.setUint16(0, 0xffd8, false)
    view.setUint16(2, 0xffe1, false)
    view.setUint16(4, segLen, false)
    bytes.set([0x45, 0x78, 0x69, 0x66, 0x00, 0x00], 6)
    const base = 12
    view.setUint16(base, 0x4949, false)
    view.setUint16(base + 2, 0x002a, true)
    view.setUint32(base + 4, 8, true)
    view.setUint16(base + 8, 1, true)
    view.setUint16(base + 10, 0x8825, true)
    view.setUint16(base + 12, 4, true)
    view.setUint32(base + 14, 1, true)
    view.setUint32(base + 18, 32, true)
    view.setUint16(base + 32, 4, true)
    view.setUint16(base + 34, 0x0001, true)
    view.setUint16(base + 36, 2, true)
    view.setUint32(base + 38, 2, true)
    view.setUint8(base + 42, 'N'.charCodeAt(0))
    view.setUint16(base + 46, 0x0002, true)
    view.setUint16(base + 48, 5, true)
    view.setUint32(base + 50, 3, true)
    view.setUint32(base + 54, 100, true)
    view.setUint16(base + 58, 0x0003, true)
    view.setUint16(base + 60, 2, true)
    view.setUint32(base + 62, 2, true)
    view.setUint8(base + 66, 'E'.charCodeAt(0))
    view.setUint16(base + 70, 0x0004, true)
    view.setUint16(base + 72, 5, true)
    view.setUint32(base + 74, 3, true)
    view.setUint32(base + 78, 124, true)
    const latVals = [39, 57, 17]
    const lngVals = [116, 18, 15]
    for (let i = 0; i < 3; i += 1) {
      view.setUint32(base + 100 + i * 8, latVals[i], true)
      view.setUint32(base + 100 + i * 8 + 4, 1, true)
      view.setUint32(base + 124 + i * 8, lngVals[i], true)
      view.setUint32(base + 124 + i * 8 + 4, 1, true)
    }
    view.setUint16(buf.byteLength - 2, 0xffd9, false)

    const { wrapper } = await mountUploadView()
    mountedWrappers.push(wrapper)
    await flushPromises()

    const file = new File([bytes], 'gps_photo.jpg', { type: 'image/jpeg' })
    Object.defineProperty(file, 'slice', {
      value: () => ({ arrayBuffer: async () => buf })
    })
    const inputEl = wrapper.find('[data-testid="upload-file-input"]').element as HTMLInputElement
    Object.defineProperty(inputEl, 'files', { value: [file], configurable: true })
    await wrapper.find('[data-testid="upload-file-input"]').trigger('change')
    await flushPromises()

    expect(wrapper.find('[data-testid="exif-gps-hint"]').exists()).toBe(true)
    await wrapper.find('[data-testid="apply-exif-gps-btn"]').trigger('click')
    await flushPromises()

    expect(mockReverseGeocode).toHaveBeenCalledTimes(1)
    expect((wrapper.find('[data-testid="input-district-code"]').element as HTMLInputElement).value).toBe('110108')
  })

  it('flushes pending debounced reverse geocode before confirming offline map click', async () => {
    mockReverseGeocode
      .mockResolvedValueOnce({
        locationText: '北京市海淀区初始位置',
        districtCode: '110108',
        districtName: '海淀区',
        city: '北京市',
        province: '北京市',
        source: 'MOCK'
      })
      .mockResolvedValueOnce({
        locationText: '北京市朝阳区新落点位置',
        districtCode: '110105',
        districtName: '朝阳区',
        city: '北京市',
        province: '北京市',
        source: 'MOCK'
      })

    const { wrapper } = await mountUploadView()
    mountedWrappers.push(wrapper)
    await flushPromises()

    await wrapper.find('[data-testid="open-map-picker-btn"]').trigger('click')
    await flushPromises()
    expect(mockReverseGeocode).toHaveBeenCalledTimes(1)

    const canvas = wrapper.find('[data-testid="offline-map-canvas"]')
    vi.spyOn(canvas.element, 'getBoundingClientRect').mockReturnValue({
      x: 0,
      y: 0,
      left: 0,
      top: 0,
      width: 400,
      height: 200,
      right: 400,
      bottom: 200,
      toJSON: () => ({})
    })

    await canvas.trigger('mousedown', { clientX: 360, clientY: 100 })
    await canvas.trigger('mouseup')
    expect(mockReverseGeocode).toHaveBeenCalledTimes(1)

    await wrapper.find('[data-testid="map-confirm-btn"]').trigger('click')
    await flushPromises()

    expect(mockReverseGeocode).toHaveBeenCalledTimes(2)
    expect((wrapper.find('[data-testid="input-location-text"]').element as HTMLInputElement).value).toBe(
      '北京市朝阳区新落点位置'
    )
    expect((wrapper.find('[data-testid="input-district-code"]').element as HTMLInputElement).value).toBe('110105')
  })
})
