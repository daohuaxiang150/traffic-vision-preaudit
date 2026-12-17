import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import OfficerWorkbenchView from '@/views/officer/OfficerWorkbenchView.vue'
import { ApiError } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import type { OfficerReviewDetail } from '@/types/api'

const mockGetReviewDetail = vi.fn()
const mockSignoffPackage = vi.fn()
const mockClaimPackage = vi.fn()
const mockReleasePackage = vi.fn()

vi.mock('@/api/officer', () => ({
  getOfficerReviewDetailApi: (...args: unknown[]) => mockGetReviewDetail(...args),
  signoffPackageApi: (...args: unknown[]) => mockSignoffPackage(...args),
  claimQueuePackageApi: (...args: unknown[]) => mockClaimPackage(...args),
  releaseQueuePackageApi: (...args: unknown[]) => mockReleasePackage(...args)
}))

vi.mock('@/api/location', () => ({
  getAdminRegionTreeApi: vi.fn().mockResolvedValue([])
}))

function buildReviewDetail(overrides: Partial<OfficerReviewDetail> = {}): OfficerReviewDetail {
  return {
    packageId: '1890123456789012345',
    packageNo: 'ZS202612021890123456789012345',
    reporterId: '101',
    reportedPlate: '京A·T0001',
    detectedPlate: '京AT0001',
    locationText: '北京市海淀区中关村南大街',
    districtCode: '110108',
    gpsLng: 116.3264,
    gpsLat: 39.9612,
    captureStartTime: '2026-12-02T07:55:00+08:00',
    captureEndTime: '2026-12-02T07:55:25+08:00',
    description: null,
    status: 'REVIEWING',
    statusRemark: null,
    isDuplicate: false,
    duplicateOfId: null,
    packageHash: 'hash12345',
    completenessScore: 100,
    defectPenalty: 12,
    visionConfidence: 82.5,
    hotspotScore: 28,
    reviewValueScore: 78.4,
    queueTier: 'MINOR_DEFECT_CHECK',
    systemSuggestion: 'SUGGEST_FOCUSED_CHECK',
    aiDegraded: false,
    assignedOfficerId: '102',
    claimedAt: '2026-12-02T08:02:00+08:00',
    finalDecision: null,
    finalOfficerId: null,
    signedAt: null,
    version: 2,
    createdAt: '2026-12-02T08:00:00+08:00',
    updatedAt: '2026-12-02T08:02:00+08:00',
    mediaList: [
      {
        id: 'm1',
        mediaType: 'PHOTO',
        originalFilename: 'photo_1.jpg',
        mimeType: 'image/jpeg',
        fileSize: 204800,
        sha256Hash: 'sha-1',
        width: 1280,
        height: 720,
        durationSec: null,
        exifCaptureTime: '2026-12-02T07:55:00+08:00',
        exifGpsLng: 116.3264,
        exifGpsLat: 39.9612,
        cameraModel: 'Cam1',
        accessUrl: '/api/v1/media/m1?ticket=t1',
        keyframes: [],
        visionAnnotations: [
          {
            x: 0.2,
            y: 0.3,
            w: 0.4,
            h: 0.4,
            label: 'plate:京AT0001',
            category: 'PLATE',
            confidence: 0.95,
            keyframeIndex: null
          }
        ]
      }
    ],
    defects: [
      {
        id: 'd1',
        mediaId: 'm1',
        defectCode: 'VISION_IMAGE_BLUR',
        defectName: '图像清晰度不足',
        severity: 'SOFT',
        source: 'VISION_AI',
        ruleBasis: 'GA/T 832',
        detailMessage: '局部轻微模糊',
        bbox: { x: 0.25, y: 0.35, w: 0.3, h: 0.2, label: '模糊', keyframeIndex: null },
        confidence: 0.82
      }
    ],
    opinion: {
      summaryText: '系统预审建议重点核验图像清晰度。',
      reasoningMarkdown: '### 核验说明\n- 检测到局部模糊<script>window.__xss=1</script>',
      citedClauses: [
        { clauseCode: 'CL_01', regulationName: 'GA/T 832', articleNo: '第5.2条' }
      ],
      generationMode: 'RULE_TEMPLATE',
      guardTriggered: false,
      officerRevisedText: null
    },
    signoffLogs: [],
    ...overrides
  }
}

const mountedWrappers: VueWrapper[] = []

async function mountWorkbench(role: 'ROLE_OFFICER' | 'ROLE_ADMIN') {
  const pinia = createPinia()
  setActivePinia(pinia)
  const authStore = useAuthStore()
  authStore.setSession({
    accessToken: 'token-demo',
    refreshToken: 'refresh-demo',
    expiresIn: 7200,
    user:
      role === 'ROLE_OFFICER'
        ? { id: '102', username: 'officer01', realName: '李审核', badgeNo: 'JC10001', role: 'ROLE_OFFICER' }
        : { id: '103', username: 'admin01', realName: '王管理', badgeNo: null, role: 'ROLE_ADMIN' }
  })

  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/officer/queue', component: { template: '<div />' } },
      { path: '/officer/reviews/:packageId', component: OfficerWorkbenchView }
    ]
  })
  await router.push('/officer/reviews/1890123456789012345')
  await router.isReady()

  const wrapper = mount(OfficerWorkbenchView, {
    attachTo: document.body,
    global: {
      plugins: [pinia, router, ElementPlus]
    }
  })
  mountedWrappers.push(wrapper)
  await flushPromises()
  return wrapper
}

describe('OfficerWorkbenchView signoff, role isolation and focus guard', () => {
  afterEach(() => {
    while (mountedWrappers.length > 0) {
      mountedWrappers.pop()?.unmount()
    }
    document.body.innerHTML = ''
  })

  beforeEach(() => {
    vi.clearAllMocks()
    localStorage.clear()
    mockGetReviewDetail.mockResolvedValue(buildReviewDetail())
    mockSignoffPackage.mockResolvedValue({
      packageId: '1890123456789012345',
      packageNo: 'ZS202612021890123456789012345',
      status: 'ADOPTED',
      finalDecision: 'ADOPTED',
      finalOfficerId: '102',
      signedAt: '2026-12-02T08:05:00+08:00',
      version: 3,
      logId: '999'
    })
  })

  it('strictly hides claim and signoff controls for ROLE_ADMIN', async () => {
    const wrapper = await mountWorkbench('ROLE_ADMIN')

    expect(wrapper.find('[data-testid="admin-readonly-banner"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="officer-signoff-panel"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="signoff-adopt-btn"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="signoff-return-btn"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="signoff-reject-btn"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="workbench-claim-btn"]').exists()).toBe(false)

    wrapper.unmount()
  })

  it('sanitizes opinion markdown, highlights clicked defect and enforces return reason + signoff confirm', async () => {
    const wrapper = await mountWorkbench('ROLE_OFFICER')

    expect(wrapper.find('[data-testid="opinion-markdown"]').html()).not.toContain('<script>')
    expect(wrapper.find('[data-testid="defect-item-btn"]').exists()).toBe(true)
    await wrapper.find('[data-testid="defect-item-btn"]').trigger('click')
    expect(wrapper.find('[data-testid="defect-box"]').attributes('data-highlighted')).toBe('true')

    const textarea = wrapper.find('textarea[data-testid="revised-opinion-input"]')
    await textarea.setValue('   ')
    await wrapper.find('[data-testid="signoff-return-btn"]').trigger('click')
    await flushPromises()
    expect(mockSignoffPackage).not.toHaveBeenCalled()

    await textarea.setValue('核验后确认证据完整，予以采信通过。')
    await wrapper.find('[data-testid="signoff-adopt-btn"]').trigger('click')
    await flushPromises()

    const confirmBtn = document.body.querySelector('[data-testid="confirm-signoff-btn"]') as HTMLButtonElement | null
    expect(confirmBtn).not.toBeNull()
    confirmBtn?.click()
    await flushPromises()

    expect(mockSignoffPackage).toHaveBeenCalledWith('1890123456789012345', {
      decision: 'ADOPTED',
      revisedOpinionText: '核验后确认证据完整，予以采信通过。',
      version: 2
    })

    wrapper.unmount()
  })

  it('reloads persistent signed status after confirmSignoff and releases held package on demand', async () => {
    mockGetReviewDetail
      .mockResolvedValueOnce(buildReviewDetail())
      .mockResolvedValueOnce(
        buildReviewDetail({
          status: 'ADOPTED',
          finalDecision: 'ADOPTED',
          finalOfficerId: '102',
          signedAt: '2026-12-02T08:05:00+08:00',
          version: 3
        })
      )
    const wrapper = await mountWorkbench('ROLE_OFFICER')

    await wrapper.find('[data-testid="signoff-adopt-btn"]').trigger('click')
    await flushPromises()
    const confirmBtn = document.body.querySelector('[data-testid="confirm-signoff-btn"]') as HTMLButtonElement | null
    expect(confirmBtn).not.toBeNull()
    confirmBtn?.click()
    await flushPromises()

    expect(wrapper.text()).toContain('已采信通过')
    expect(wrapper.find('[data-testid="signoff-adopt-btn"]').exists()).toBe(false)
    wrapper.unmount()

    mockGetReviewDetail.mockResolvedValueOnce(buildReviewDetail())
    mockReleasePackage.mockResolvedValueOnce({
      packageId: '1890123456789012345',
      packageNo: 'ZS202612021890123456789012345',
      status: 'QUEUED',
      version: 3
    })
    const wrapper2 = await mountWorkbench('ROLE_OFFICER')
    const releaseBtn = wrapper2.findAll('button').find((b) => b.text().includes('释放持单退回队列'))
    expect(releaseBtn).toBeDefined()
    await releaseBtn!.trigger('click')
    await flushPromises()
    const confirmReleaseBtn = Array.from(document.body.querySelectorAll('button')).find((b) =>
      b.textContent?.includes('确认释放')
    )
    expect(confirmReleaseBtn).toBeDefined()
    confirmReleaseBtn!.click()
    await flushPromises()

    expect(mockReleasePackage).toHaveBeenCalledWith('1890123456789012345', {
      reason: '民警终审台主动释放'
    })
    wrapper2.unmount()
  })

  it('guards Alt+1/2/3 keyboard shortcuts while focus is inside textarea and triggers outside', async () => {
    const wrapper = await mountWorkbench('ROLE_OFFICER')

    const textareaEl = wrapper.find('textarea[data-testid="revised-opinion-input"]').element as HTMLTextAreaElement
    textareaEl.focus()
    const blockedEvent = new KeyboardEvent('keydown', { key: '1', altKey: true, cancelable: true, bubbles: true })
    textareaEl.dispatchEvent(blockedEvent)
    await flushPromises()
    expect(blockedEvent.defaultPrevented).toBe(false)
    expect(document.body.querySelector('[data-testid="confirm-signoff-btn"]')).toBeNull()

    textareaEl.blur()
    const triggerEvent = new KeyboardEvent('keydown', { key: '1', altKey: true, cancelable: true, bubbles: true })
    window.dispatchEvent(triggerEvent)
    await flushPromises()
    expect(triggerEvent.defaultPrevented).toBe(true)
    expect(document.body.querySelector('[data-testid="confirm-signoff-btn"]')).not.toBeNull()

    wrapper.unmount()
  })

  it('preserves officer edited opinion text on 409 optimistic lock conflict reload', async () => {
    mockGetReviewDetail
      .mockResolvedValueOnce(buildReviewDetail({ version: 2 }))
      .mockResolvedValueOnce(buildReviewDetail({ version: 3 }))
    mockSignoffPackage.mockRejectedValueOnce(new ApiError('版本冲突', 409, 'OPTIMISTIC_LOCK_FAILED'))

    const wrapper = await mountWorkbench('ROLE_OFFICER')
    const textarea = wrapper.find('textarea[data-testid="revised-opinion-input"]')
    await textarea.setValue('民警手工修订的完整复核意见')
    await wrapper.find('[data-testid="signoff-adopt-btn"]').trigger('click')
    await flushPromises()

    const confirmBtn = document.body.querySelector('[data-testid="confirm-signoff-btn"]') as HTMLButtonElement | null
    expect(confirmBtn).not.toBeNull()
    confirmBtn?.click()
    await flushPromises()

    expect((textarea.element as HTMLTextAreaElement).value).toBe('民警手工修订的完整复核意见')
    expect(wrapper.text()).toContain('v3')
  })
})
