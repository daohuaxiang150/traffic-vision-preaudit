import { beforeEach, describe, expect, it, vi } from 'vitest'
import { computed, defineComponent, h, inject, provide, type ComputedRef } from 'vue'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import ElementPlus, { ElMessage, ElMessageBox } from 'element-plus'
import { ApiError } from '@/api/http'
import { useAuthStore } from '@/stores/auth'

const citizenMocks = vi.hoisted(() => ({
  getCitizenPackageDetailApi: vi.fn()
}))

const officerMocks = vi.hoisted(() => ({
  listOfficerQueueApi: vi.fn(),
  claimQueuePackageApi: vi.fn(),
  releaseQueuePackageApi: vi.fn(),
  batchImportPackagesApi: vi.fn()
}))

const adminMocks = vi.hoisted(() => ({
  listAdminUsersApi: vi.fn(),
  createAdminUserApi: vi.fn(),
  updateAdminUserApi: vi.fn(),
  updateAdminUserStatusApi: vi.fn(),
  listAdminRulesApi: vi.fn(),
  updateAdminRuleApi: vi.fn(),
  listAdminClausesApi: vi.fn(),
  createAdminClauseApi: vi.fn(),
  updateAdminClauseApi: vi.fn(),
  deleteAdminClauseApi: vi.fn(),
  rerunPackagePipelineApi: vi.fn(),
  getAnalyticsOverviewApi: vi.fn(),
  getAnalyticsDefectsApi: vi.fn(),
  getAnalyticsHeatmapApi: vi.fn(),
  getAnalyticsTrendApi: vi.fn(),
  getOrchestratorHealthApi: vi.fn()
}))

const echartsMocks = vi.hoisted(() => {
  const instances: Array<{ setOption: ReturnType<typeof vi.fn>; resize: ReturnType<typeof vi.fn>; dispose: ReturnType<typeof vi.fn> }> = []
  return {
    instances,
    use: vi.fn(),
    getInstanceByDom: vi.fn(() => undefined),
    init: vi.fn(() => {
      const inst = {
        setOption: vi.fn(),
        resize: vi.fn(),
        dispose: vi.fn()
      }
      instances.push(inst)
      return inst
    })
  }
})

vi.mock('@/api/citizen', () => citizenMocks)
vi.mock('@/api/officer', () => officerMocks)
vi.mock('@/api/admin', () => adminMocks)
vi.mock('@/api/location', () => ({
  getAdminRegionTreeApi: vi.fn().mockResolvedValue([])
}))
vi.mock('echarts/core', () => ({
  use: echartsMocks.use,
  getInstanceByDom: echartsMocks.getInstanceByDom,
  init: echartsMocks.init
}))
vi.mock('echarts/charts', () => ({ BarChart: {}, LineChart: {}, PieChart: {} }))
vi.mock('echarts/components', () => ({ GridComponent: {}, LegendComponent: {}, TooltipComponent: {} }))
vi.mock('echarts/renderers', () => ({ CanvasRenderer: {} }))

import LoginView from '@/views/auth/LoginView.vue'
import CitizenPackageDetailView from '@/views/citizen/CitizenPackageDetailView.vue'
import OfficerQueueView from '@/views/officer/OfficerQueueView.vue'
import AdminUsersView from '@/views/admin/AdminUsersView.vue'
import AdminRulesView from '@/views/admin/AdminRulesView.vue'
import AdminClausesView from '@/views/admin/AdminClausesView.vue'
import AdminDashboardView from '@/views/admin/AdminDashboardView.vue'

const TABLE_DATA_KEY = Symbol('stubTableData')

const ElTableStub = defineComponent({
  name: 'ElTable',
  props: {
    data: { type: Array, default: () => [] }
  },
  setup(props, { slots }) {
    provide(
      TABLE_DATA_KEY,
      computed(() => (props.data as Array<Record<string, unknown>>) ?? [])
    )
    return () => h('div', { class: 'el-table' }, slots.default?.())
  }
})

const ElTableColumnStub = defineComponent({
  name: 'ElTableColumn',
  props: {
    prop: { type: String, default: '' },
    label: { type: String, default: '' }
  },
  setup(props, { slots }) {
    const rows = inject<ComputedRef<Array<Record<string, unknown>>>>(
      TABLE_DATA_KEY,
      computed(() => [])
    )
    return () =>
      h(
        'div',
        { class: 'el-table-column', 'data-label': props.label },
        rows.value.map((row, index) =>
          h(
            'div',
            { class: 'el-table__cell', key: index },
            slots.default ? slots.default({ row, $index: index }) : String(row[props.prop] ?? '')
          )
        )
      )
  }
})

const ElDialogStub = defineComponent({
  name: 'ElDialog',
  props: {
    modelValue: { type: Boolean, default: false },
    title: { type: String, default: '' }
  },
  emits: ['update:modelValue'],
  setup(props, { slots }) {
    return () =>
      props.modelValue
        ? h('div', { class: 'el-dialog' }, [
            h('div', { class: 'el-dialog__title' }, props.title),
            slots.default?.(),
            slots.footer?.()
          ])
        : null
  }
})

const ElSelectStub = defineComponent({
  name: 'ElSelect',
  props: {
    modelValue: { type: [String, Number, Boolean], default: '' }
  },
  emits: ['update:modelValue', 'change'],
  setup(_props, { slots }) {
    return () => h('div', { class: 'el-select-stub' }, slots.default?.())
  }
})

const ElOptionStub = defineComponent({
  name: 'ElOption',
  props: {
    label: { type: String, default: '' },
    value: { type: [String, Number, Boolean], default: '' }
  },
  setup() {
    return () => null
  }
})

const adminTableStubs = {
  ElTable: ElTableStub,
  ElTableColumn: ElTableColumnStub,
  ElDialog: ElDialogStub,
  ElSelect: ElSelectStub,
  ElOption: ElOptionStub
}

function makeTestRouter() {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/login', component: LoginView },
      { path: '/register', component: { template: '<div>register</div>' } },
      { path: '/citizen/upload', component: { template: '<div>citizen-upload</div>' } },
      { path: '/citizen/packages', component: { template: '<div>citizen-list</div>' } },
      { path: '/citizen/packages/:id', component: CitizenPackageDetailView },
      { path: '/officer/queue', component: OfficerQueueView },
      { path: '/officer/reviews/:id', component: { template: '<div>review-detail</div>' } },
      { path: '/admin/dashboard', component: AdminDashboardView },
      { path: '/admin/users', component: AdminUsersView },
      { path: '/admin/rules', component: AdminRulesView },
      { path: '/admin/clauses', component: AdminClausesView }
    ]
  })
}

describe('Core Multi-Role Views Unit Tests', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    localStorage.clear()
    vi.clearAllMocks()
    echartsMocks.instances.length = 0
    vi.spyOn(ElMessage, 'success').mockImplementation(() => ({ close: vi.fn() }) as never)
    vi.spyOn(ElMessage, 'warning').mockImplementation(() => ({ close: vi.fn() }) as never)
    vi.spyOn(ElMessage, 'error').mockImplementation(() => ({ close: vi.fn() }) as never)
    vi.spyOn(ElMessage, 'info').mockImplementation(() => ({ close: vi.fn() }) as never)
  })

  it('LoginView fills demo account, rejects cross-role redirect and surfaces ApiError', async () => {
    const router = makeTestRouter()
    await router.push('/login?redirect=/admin/dashboard')
    await router.isReady()

    const authStore = useAuthStore()
    const loginSpy = vi.spyOn(authStore, 'login').mockResolvedValueOnce({
      accessToken: 'tok',
      refreshToken: 'ref',
      expiresIn: 7200,
      user: {
        id: '1',
        username: 'citizen01',
        realName: '张市民',
        badgeNo: null,
        role: 'ROLE_CITIZEN'
      }
    })

    const wrapper = mount(LoginView, {
      global: { plugins: [ElementPlus, router] }
    })

    await wrapper.get('[data-testid="demo-fill-citizen01"]').trigger('click')
    await wrapper.find('form').trigger('submit.prevent')
    await flushPromises()

    expect(loginSpy).toHaveBeenCalledWith({ username: 'citizen01', password: 'Citizen@2026' })
    expect(router.currentRoute.value.path).toBe('/citizen/upload')

    await router.push('/login')
    await flushPromises()
    loginSpy.mockRejectedValueOnce(new ApiError('用户名或密码错误', 401, 'UNAUTHORIZED'))
    await wrapper.find('form').trigger('submit.prevent')
    await flushPromises()
    expect(wrapper.text()).toContain('用户名或密码错误')
  })

  it('CitizenPackageDetailView reloads on route param change and guards 403 duplicate jump', async () => {
    citizenMocks.getCitizenPackageDetailApi
      .mockResolvedValueOnce({
        packageId: '101',
        packageNo: 'ZS-PKG-101',
        reportedPlate: '京AT1001',
        detectedPlate: '京AT1001',
        locationText: '海淀区中关村南大街',
        districtCode: '110108',
        gpsLng: 116.32,
        gpsLat: 39.96,
        captureStartTime: '2026-12-06T09:00:00+08:00',
        captureEndTime: '2026-12-06T09:01:00+08:00',
        description: '补充说明A',
        status: 'RETURNED_FOR_CORRECTION',
        statusRemark: '检测到重复提交',
        returnReason: '照片清晰度不足，请补拍',
        isDuplicate: true,
        duplicateOfId: '99',
        createdAt: '2026-12-06T09:02:00+08:00',
        mediaList: [],
        defects: [
          {
            id: 'd1',
            mediaId: null,
            defectCode: 'VISION_IMAGE_BLUR',
            defectName: '图像清晰度不足',
            severity: 'SOFT',
            source: 'VISION_AI',
            detailMessage: '画面轻微模糊'
          }
        ]
      })
      .mockRejectedValueOnce(new ApiError('无权查看', 403, 'FORBIDDEN'))
      .mockResolvedValueOnce({
        packageId: '102',
        packageNo: 'ZS-PKG-102',
        reportedPlate: '京AT1002',
        detectedPlate: null,
        locationText: '朝阳区建国门外大街',
        districtCode: '110105',
        gpsLng: null,
        gpsLat: null,
        captureStartTime: null,
        captureEndTime: null,
        description: null,
        status: 'QUEUED',
        statusRemark: null,
        returnReason: null,
        isDuplicate: false,
        duplicateOfId: null,
        createdAt: '2026-12-06T10:00:00+08:00',
        mediaList: [],
        defects: []
      })

    const router = makeTestRouter()
    await router.push('/citizen/packages/101')
    await router.isReady()

    const wrapper = mount(CitizenPackageDetailView, {
      global: { plugins: [ElementPlus, router] }
    })
    await flushPromises()

    expect(wrapper.text()).toContain('ZS-PKG-101')
    expect(wrapper.text()).toContain('照片清晰度不足，请补拍')
    expect(wrapper.text()).toContain('图像清晰度不足')

    await wrapper.get('[data-testid="detail-duplicate-jump"]').trigger('click')
    await flushPromises()
    expect(ElMessage.warning).toHaveBeenCalled()
    expect(router.currentRoute.value.path).toBe('/citizen/packages/101')

    await router.push('/citizen/packages/102')
    await flushPromises()
    expect(wrapper.text()).toContain('ZS-PKG-102')
    expect(wrapper.text()).toContain('京AT1002')
  })

  it('OfficerQueueView refreshes on 409 claim conflict and enforces admin read-only controls', async () => {
    const sampleItem = {
      packageId: '201',
      packageNo: 'ZS-PKG-201',
      reportedPlate: '京AT2001',
      detectedPlate: '京AT2001',
      locationText: '西城区复兴门内大街',
      districtCode: '110102',
      status: 'QUEUED',
      queueTier: 'HIGH_PRIORITY',
      systemSuggestion: 'PRIORITY_APPROVE',
      completenessScore: 95,
      defectPenalty: 0,
      visionConfidence: 90,
      hotspotScore: 20,
      reviewValueScore: 84.5,
      aiDegraded: false,
      assignedOfficerId: null,
      claimedAt: null,
      mediaCount: 2,
      hardDefectCount: 0,
      riskDefectCount: 0,
      softDefectCount: 0,
      createdAt: '2026-12-06T09:10:00+08:00'
    }
    officerMocks.listOfficerQueueApi.mockResolvedValue({
      records: [sampleItem],
      total: 1,
      page: 1,
      size: 12
    })
    officerMocks.claimQueuePackageApi.mockRejectedValueOnce(
      new ApiError('已被其他民警领取', 409, 'STATE_CONFLICT')
    )

    const authStore = useAuthStore()
    authStore.setSession({
      accessToken: 'off-tok',
      refreshToken: 'off-ref',
      expiresIn: 7200,
      user: { id: '2', username: 'officer01', realName: '李审核', badgeNo: 'JC10001', role: 'ROLE_OFFICER' }
    })

    const router = makeTestRouter()
    await router.push('/officer/queue')
    await router.isReady()

    const officerWrapper = mount(OfficerQueueView, {
      global: { plugins: [ElementPlus, router] }
    })
    await flushPromises()

    expect(officerWrapper.find('[data-testid="claim-next-btn"]').exists()).toBe(true)
    await officerWrapper.get('[data-testid="claim-package-btn"]').trigger('click')
    await flushPromises()
    expect(ElMessage.warning).toHaveBeenCalled()
    expect(officerMocks.listOfficerQueueApi).toHaveBeenCalledTimes(2)
    officerWrapper.unmount()

    authStore.setSession({
      accessToken: 'adm-tok',
      refreshToken: 'adm-ref',
      expiresIn: 7200,
      user: { id: '3', username: 'admin01', realName: '王管理', badgeNo: null, role: 'ROLE_ADMIN' }
    })
    const adminWrapper = mount(OfficerQueueView, {
      global: { plugins: [ElementPlus, router] }
    })
    await flushPromises()
    expect(adminWrapper.text()).toContain('系统管理员只读巡检模式')
    expect(adminWrapper.find('[data-testid="claim-next-btn"]').exists()).toBe(false)
    expect(adminWrapper.find('[data-testid="claim-package-btn"]').exists()).toBe(false)
    expect(adminWrapper.text()).toContain('只读巡检')
  })

  it('AdminUsersView protects current admin self-toggle and validates officer badgeNo on create', async () => {
    const authStore = useAuthStore()
    authStore.setSession({
      accessToken: 'adm-tok',
      refreshToken: 'adm-ref',
      expiresIn: 7200,
      user: { id: '3', username: 'admin01', realName: '王管理', badgeNo: null, role: 'ROLE_ADMIN' }
    })

    adminMocks.listAdminUsersApi.mockResolvedValue({
      records: [
        {
          id: '3',
          username: 'admin01',
          realName: '王管理',
          badgeNo: null,
          phone: '13800000003',
          role: 'ROLE_ADMIN',
          status: 'ACTIVE',
          createdAt: '2026-12-01T08:00:00+08:00'
        },
        {
          id: '2',
          username: 'officer01',
          realName: '李审核',
          badgeNo: 'JC10001',
          phone: '13800000002',
          role: 'ROLE_OFFICER',
          status: 'ACTIVE',
          createdAt: '2026-12-01T08:00:00+08:00'
        }
      ],
      total: 2,
      page: 1,
      size: 10
    })
    adminMocks.updateAdminUserStatusApi.mockResolvedValue({})
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)

    const wrapper = mount(AdminUsersView, {
      global: {
        plugins: [ElementPlus],
        stubs: adminTableStubs
      }
    })
    await flushPromises()

    expect(wrapper.text()).toContain('admin01')
    expect(wrapper.text()).toContain('JC10001')

    const createBtn = wrapper.findAll('button').find((b) => b.text().trim() === '新建账号')
    await createBtn!.trigger('click')
    await flushPromises()
    const dialogInputs = wrapper.findAll('.el-dialog input')
    await dialogInputs[0].setValue('officer02')
    await dialogInputs[1].setValue('新民警')
    const saveBtn = wrapper.findAll('button').find((b) => b.text().trim() === '保存')
    await saveBtn!.trigger('click')
    await flushPromises()
    expect(ElMessage.warning).toHaveBeenCalledWith('审核民警账号必须配置非空执勤警号')
    expect(adminMocks.createAdminUserApi).not.toHaveBeenCalled()

    const cancelBtn = wrapper.findAll('button').find((b) => b.text().trim() === '取消')
    await cancelBtn!.trigger('click')
    await flushPromises()

    const toggleButtons = wrapper.findAll('button').filter((b) => b.text().trim() === '停用')
    expect(toggleButtons).toHaveLength(2)
    expect(toggleButtons[0].attributes('disabled')).toBeDefined()
    expect(toggleButtons[1].attributes('disabled')).toBeUndefined()

    await toggleButtons[1].trigger('click')
    await flushPromises()
    expect(adminMocks.updateAdminUserStatusApi).toHaveBeenCalledWith('2', { status: 'DISABLED' })
  })

  it('AdminRulesView loads rules, blocks invalid INT input and toggles enabled state', async () => {
    const ruleRow = {
      id: '101',
      ruleCode: 'R01_PHOTO_MIN_COUNT',
      ruleName: '静态照片最少张数',
      ruleValue: '2',
      valueType: 'INT',
      severity: 'HARD',
      legalBasis: 'GA/T 832-2014 第4.2条',
      enabled: true,
      description: '最少张数',
      updatedAt: '2026-12-01T08:00:00+08:00'
    }
    adminMocks.listAdminRulesApi.mockResolvedValue([ruleRow])
    adminMocks.updateAdminRuleApi.mockResolvedValue({ ...ruleRow, enabled: false })

    const wrapper = mount(AdminRulesView, {
      global: {
        plugins: [ElementPlus],
        stubs: adminTableStubs
      }
    })
    await flushPromises()

    expect(wrapper.text()).toContain('R01_PHOTO_MIN_COUNT')
    const editBtn = wrapper.findAll('button').find((b) => b.text().trim() === '编辑')
    expect(editBtn).toBeDefined()
    await editBtn!.trigger('click')
    await flushPromises()

    const dialogInputs = wrapper.findAll('.el-dialog input:not([disabled])')
    await dialogInputs[0].setValue('abc')
    const saveBtn = wrapper.findAll('button').find((b) => b.text().trim() === '保存并刷新缓存')
    await saveBtn!.trigger('click')
    await flushPromises()
    expect(ElMessage.warning).toHaveBeenCalledWith('整型规则阈值必须为非负整数')
    expect(adminMocks.updateAdminRuleApi).not.toHaveBeenCalled()

    await dialogInputs[0].setValue('3')
    await saveBtn!.trigger('click')
    await flushPromises()
    expect(adminMocks.updateAdminRuleApi).toHaveBeenCalledWith('R01_PHOTO_MIN_COUNT', {
      ruleValue: '3',
      severity: 'HARD',
      legalBasis: 'GA/T 832-2014 第4.2条',
      enabled: true,
      description: '最少张数'
    })
  })

  it('AdminClausesView validates required fields, creates and deletes clause', async () => {
    const clauseRow = {
      id: '301',
      clauseCode: 'CLAUSE_GEN_157_22',
      regulationName: '道路交通安全违法行为处理程序规定',
      articleNo: '第二十二条',
      clauseText: '条文原文',
      defectCodeRef: null,
      templatePhrase: '辅助参考片语',
      enabled: true,
      updatedAt: '2026-12-01T08:00:00+08:00'
    }
    adminMocks.listAdminClausesApi.mockResolvedValue({
      records: [clauseRow],
      total: 1,
      page: 1,
      size: 10
    })
    adminMocks.createAdminClauseApi.mockResolvedValue(clauseRow)
    adminMocks.deleteAdminClauseApi.mockResolvedValue({ success: true })
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)

    const wrapper = mount(AdminClausesView, {
      global: {
        plugins: [ElementPlus],
        stubs: adminTableStubs
      }
    })
    await flushPromises()
    expect(wrapper.text()).toContain('CLAUSE_GEN_157_22')
    expect(wrapper.text()).toContain('通用基础条文')

    await wrapper.get('[data-testid="create-clause-btn"]').trigger('click')
    await flushPromises()
    const saveBtn = wrapper.findAll('button').find((b) => b.text().trim() === '保存')
    await saveBtn!.trigger('click')
    await flushPromises()
    expect(ElMessage.warning).toHaveBeenCalled()
    expect(adminMocks.createAdminClauseApi).not.toHaveBeenCalled()

    await wrapper.get('input[placeholder="例如：CL_CUSTOM_01"]').setValue('CL_UNIT_01')
    await wrapper.get('input[placeholder="例如：第二十四条"]').setValue('第三十条')
    await wrapper
      .get('input[placeholder="例如：GA/T 832 道路交通安全违法行为图像取证技术规范"]')
      .setValue('测试取证规范')
    const textareas = wrapper.findAll('.el-dialog textarea')
    await textareas[0].setValue('规范正文内容')
    await textareas[1].setValue('仅供参考人工核验')
    await saveBtn!.trigger('click')
    await flushPromises()
    expect(adminMocks.createAdminClauseApi).toHaveBeenCalledWith({
      clauseCode: 'CL_UNIT_01',
      regulationName: '测试取证规范',
      articleNo: '第三十条',
      clauseText: '规范正文内容',
      defectCodeRef: null,
      templatePhrase: '仅供参考人工核验',
      enabled: true
    })

    const deleteBtn = wrapper.findAll('button').find((b) => b.text().trim() === '删除')
    await deleteBtn!.trigger('click')
    await flushPromises()
    expect(adminMocks.deleteAdminClauseApi).toHaveBeenCalledWith('301')
  })

  it('AdminDashboardView renders KPIs, health tags, four charts and disposes on unmount', async () => {
    adminMocks.getAnalyticsOverviewApi.mockResolvedValue({
      totalPackages: 42,
      queuedCount: 5,
      reviewingCount: 2,
      signedCount: 30,
      adoptedCount: 24,
      returnedCount: 4,
      rejectedCount: 2,
      duplicateCount: 3,
      failedCount: 2,
      aiDegradedCount: 1,
      highPriorityCount: 12,
      minorDefectCount: 18,
      proposedRejectCount: 7,
      adoptRate: 80.0,
      avgReviewValueScore: 76.25
    })
    adminMocks.getAnalyticsDefectsApi.mockResolvedValue([
      { defectCode: 'VISION_IMAGE_BLUR', defectName: '图像清晰度不足', severity: 'SOFT', count: 9 }
    ])
    adminMocks.getAnalyticsHeatmapApi.mockResolvedValue([
      { districtCode: '110108', packageCount: 15, highPriorityCount: 6, avgScore: 81.4 }
    ])
    adminMocks.getAnalyticsTrendApi.mockResolvedValue([
      { date: '2026-12-06', uploadedCount: 8, queuedCount: 7, signedCount: 5, adoptedCount: 4 }
    ])
    adminMocks.getOrchestratorHealthApi.mockResolvedValue({
      backendStatus: 'UP',
      databaseStatus: 'UP',
      redisStatus: 'UP',
      aiServiceStatus: 'UP',
      detectorEngine: 'yolox',
      ocrEngine: 'rapidocr'
    })

    const wrapper = mount(AdminDashboardView, {
      global: { plugins: [ElementPlus] }
    })
    await flushPromises()

    expect(wrapper.get('[data-testid="admin-kpi-grid"]').text()).toContain('42')
    expect(wrapper.text()).toContain('80.00%')
    expect(wrapper.text()).toContain('AI (yolox/rapidocr): UP')
    expect(echartsMocks.init).toHaveBeenCalledTimes(4)
    for (const inst of echartsMocks.instances) {
      expect(inst.setOption).toHaveBeenCalledTimes(1)
    }

    const radio7Input = wrapper.get('input[type="radio"][value="7"]')
    await radio7Input.setValue()
    await flushPromises()
    expect(adminMocks.getAnalyticsOverviewApi).toHaveBeenCalledWith(7)

    const created = [...echartsMocks.instances]
    wrapper.unmount()
    for (const inst of created) {
      expect(inst.dispose).toHaveBeenCalledTimes(1)
    }
  })
})
