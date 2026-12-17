import { beforeEach, describe, expect, it } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { mount } from '@vue/test-utils'
import { defineComponent } from 'vue'
import ElementPlus from 'element-plus'
import { COMPLIANCE_DISCLAIMER } from '@/utils/compliance'
import { useAuthStore } from '@/stores/auth'
import type { AuthTokenResponse, OfficerReviewDetail } from '@/types/api'

describe('Stage 1 Frontend Foundation', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    localStorage.clear()
  })

  it('stores auth session with string snowflake id', () => {
    const store = useAuthStore()
    const payload: AuthTokenResponse = {
      accessToken: 'access-token-demo',
      refreshToken: 'refresh-token-demo',
      expiresIn: 7200,
      user: {
        id: '1890123456789012345',
        username: 'officer01',
        realName: '李审核',
        badgeNo: 'JC10001',
        role: 'ROLE_OFFICER'
      }
    }

    store.setSession(payload)
    expect(store.isAuthenticated).toBe(true)
    expect(store.user?.id).toBe('1890123456789012345')
    expect(store.role).toBe('ROLE_OFFICER')

    store.clearSession()
    expect(store.isAuthenticated).toBe(false)
    expect(store.user).toBeNull()
  })

  it('renders compliance notice with Element Plus components', () => {
    const ComplianceNoticeStub = defineComponent({
      setup() {
        return { disclaimer: COMPLIANCE_DISCLAIMER }
      },
      template: '<el-card><el-alert :title="disclaimer" type="info" :closable="false" /></el-card>'
    })
    const wrapper = mount(ComplianceNoticeStub, {
      global: {
        plugins: [ElementPlus]
      }
    })
    expect(wrapper.text()).toContain('人工终审签发确定')
  })

  it('enforces frozen contract fields on OfficerReviewDetail type', () => {
    const sample: Pick<OfficerReviewDetail, 'packageId' | 'version' | 'aiDegraded'> = {
      packageId: '1890123456789012345',
      version: 0,
      aiDegraded: false
    }
    expect(typeof sample.packageId).toBe('string')
    expect(sample.version).toBe(0)
  })
})
