import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import BboxOverlay from '@/components/BboxOverlay.vue'
import type { OfficerDefectItem, VisionAnnotationItem } from '@/types/api'

const sampleVision: VisionAnnotationItem[] = [
  {
    x: 0.12,
    y: 0.2,
    w: 0.5,
    h: 0.45,
    label: 'vehicle:car',
    category: 'VEHICLE',
    confidence: 0.91,
    keyframeIndex: null
  },
  {
    x: 0.28,
    y: 0.55,
    w: 0.18,
    h: 0.08,
    label: 'plate:京AT0001',
    category: 'PLATE',
    confidence: 0.96,
    keyframeIndex: null
  },
  {
    x: 0.1,
    y: 0.1,
    w: 0.3,
    h: 0.3,
    label: 'vehicle:bus',
    category: 'VEHICLE',
    confidence: 0.88,
    keyframeIndex: 1
  }
]

const sampleDefects: OfficerDefectItem[] = [
  {
    id: 'def-1',
    mediaId: 'media-1',
    defectCode: 'VISION_IMAGE_BLUR',
    defectName: '图像清晰度不足',
    severity: 'SOFT',
    source: 'VISION_AI',
    ruleBasis: 'GA/T 832',
    detailMessage: '画面存在运动模糊',
    bbox: { x: 0.15, y: 0.25, w: 0.4, h: 0.3, label: '模糊区域', keyframeIndex: null },
    confidence: 0.85
  },
  {
    id: 'def-2',
    mediaId: 'media-2',
    defectCode: 'VISION_OVEREXPOSED',
    defectName: '高光过曝',
    severity: 'SOFT',
    source: 'VISION_AI',
    ruleBasis: null,
    detailMessage: '号牌区域反光过曝',
    bbox: { x: 0.2, y: 0.2, w: 0.2, h: 0.2, label: '过曝区域', keyframeIndex: null },
    confidence: 0.8
  },
  {
    id: 'def-kf1',
    mediaId: 'media-video',
    defectCode: 'VISION_OCCLUSION_RISK',
    defectName: '遮挡风险',
    severity: 'SOFT',
    source: 'VISION_AI',
    ruleBasis: null,
    detailMessage: '关键帧1边缘存在遮挡',
    bbox: { x: 0.05, y: 0.05, w: 0.2, h: 0.2, label: '遮挡区域', keyframeIndex: 1 },
    confidence: 0.77
  }
]

describe('BboxOverlay dual-layer rendering', () => {
  it('renders both vision annotations and defect boxes independently for target media', async () => {
    const wrapper = mount(BboxOverlay, {
      props: {
        src: 'http://localhost:8080/api/v1/media/media-1?ticket=t1',
        mediaId: 'media-1',
        visionAnnotations: sampleVision,
        defects: sampleDefects,
        showVisionLayer: true,
        showDefectLayer: true,
        highlightedDefectId: 'def-1'
      }
    })

    expect(wrapper.find('[data-testid="vision-layer"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="defect-layer"]').exists()).toBe(true)
    expect(wrapper.findAll('[data-testid="vision-box"]')).toHaveLength(2)
    expect(wrapper.findAll('[data-testid="defect-box"]')).toHaveLength(1)
    expect(wrapper.find('[data-testid="defect-box"]').attributes('data-highlighted')).toBe('true')

    await wrapper.setProps({ showVisionLayer: false })
    expect(wrapper.find('[data-testid="vision-layer"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="defect-layer"]').exists()).toBe(true)

    await wrapper.setProps({ showVisionLayer: true, showDefectLayer: false })
    expect(wrapper.find('[data-testid="vision-layer"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="defect-layer"]').exists()).toBe(false)
  })

  it('isolates video annotations and defects by keyframeIndex', () => {
    const wrapper = mount(BboxOverlay, {
      props: {
        src: 'http://localhost:8080/api/v1/media/media-video/keyframes/1?ticket=t2',
        mediaId: 'media-video',
        keyframeIndex: 1,
        visionAnnotations: sampleVision,
        defects: sampleDefects,
        showVisionLayer: true,
        showDefectLayer: true
      }
    })

    expect(wrapper.findAll('[data-testid="vision-box"]')).toHaveLength(1)
    expect(wrapper.findAll('[data-testid="defect-box"]')).toHaveLength(1)
    expect(wrapper.text()).toContain('vehicle:bus')
    expect(wrapper.text()).toContain('遮挡区域')
    expect(wrapper.text()).not.toContain('plate:京AT0001')
  })
})
