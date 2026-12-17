import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import AdminWeightsView from '@/views/admin/AdminWeightsView.vue'
import { validateScoringWeights } from '@/utils/weights'

const mockGetWeights = vi.fn()
const mockUpdateWeights = vi.fn()

vi.mock('@/api/admin', () => ({
  getAdminWeightsApi: (...args: unknown[]) => mockGetWeights(...args),
  updateAdminWeightsApi: (...args: unknown[]) => mockUpdateWeights(...args)
}))

describe('Scoring weights validation and AdminWeightsView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mockGetWeights.mockResolvedValue({
      wCompleteness: 0.3,
      wDefect: 0.35,
      wVision: 0.2,
      wHotspot: 0.15,
      tierHighMin: 75,
      tierMinorMin: 40,
      items: []
    })
    mockUpdateWeights.mockResolvedValue({
      wCompleteness: 0.25,
      wDefect: 0.35,
      wVision: 0.25,
      wHotspot: 0.15,
      tierHighMin: 80,
      tierMinorMin: 45,
      items: []
    })
  })

  it('validates sum == 1.0000 +- 0.0001 and threshold monotonicity', () => {
    expect(
      validateScoringWeights({
        wCompleteness: 0.3,
        wDefect: 0.35,
        wVision: 0.2,
        wHotspot: 0.15,
        tierHighMin: 75,
        tierMinorMin: 40
      }).valid
    ).toBe(true)

    const badSum = validateScoringWeights({
      wCompleteness: 0.4,
      wDefect: 0.35,
      wVision: 0.2,
      wHotspot: 0.15,
      tierHighMin: 75,
      tierMinorMin: 40
    })
    expect(badSum.valid).toBe(false)
    expect(badSum.weightSumValid).toBe(false)

    const badTier = validateScoringWeights({
      wCompleteness: 0.3,
      wDefect: 0.35,
      wVision: 0.2,
      wHotspot: 0.15,
      tierHighMin: 40,
      tierMinorMin: 40
    })
    expect(badTier.valid).toBe(false)
    expect(badTier.thresholdValid).toBe(false)
  })

  it('blocks saving when weight sum != 1.0000 and submits valid payload', async () => {
    const wrapper = mount(AdminWeightsView, {
      global: {
        plugins: [ElementPlus]
      }
    })
    await flushPromises()

    expect(wrapper.find('[data-testid="weight-sum-tag"]').text()).toContain('1.0000')
    expect(wrapper.find('[data-testid="weight-validation-error"]').exists()).toBe(false)

    const completenessInput = wrapper.find('[data-testid="input-w-completeness"] input')
    await completenessInput.setValue('0.50')
    await completenessInput.trigger('change')
    await flushPromises()

    expect(wrapper.find('[data-testid="weight-validation-error"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="save-weights-btn"]').attributes('disabled')).toBeDefined()

    await completenessInput.setValue('0.30')
    await completenessInput.trigger('change')
    await flushPromises()

    expect(wrapper.find('[data-testid="weight-validation-error"]').exists()).toBe(false)
    await wrapper.find('[data-testid="save-weights-btn"]').trigger('click')
    await flushPromises()

    expect(mockUpdateWeights).toHaveBeenCalledTimes(1)
    expect(mockUpdateWeights).toHaveBeenCalledWith({
      wCompleteness: 0.3,
      wDefect: 0.35,
      wVision: 0.2,
      wHotspot: 0.15,
      tierHighMin: 75,
      tierMinorMin: 40
    })
  })
})
