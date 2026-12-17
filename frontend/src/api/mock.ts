import { USER_INFO_KEY } from '@/api/http'
import type {
  ActionResult,
  AdminCreateUserRequest,
  AdminRegionLookupResponse,
  AdminRegionNode,
  AdminUpdateRuleRequest,
  AdminUpdateUserRequest,
  AdminUpdateUserStatusRequest,
  AdminUserItem,
  AnalyticsOverview,
  AuthTokenResponse,
  CitizenPackageDetail,
  CitizenPackageSummary,
  DailyTrendItem,
  DefectDistributionItem,
  DistrictHeatmapItem,
  LocationSearchResponse,
  NormClauseUpsertRequest,
  NormKnowledgeClauseItem,
  OfficerPersonalStats,
  OfficerReviewDetail,
  OrchestratorHealthResponse,
  OrchestratorRerunResponse,
  PageResult,
  PlateRecognizeResponse,
  PrecheckResponse,
  QueuePackageItem,
  RegisterRequest,
  ReviewSignoffLogItem,
  ReverseGeocodeResponse,
  RuleConfigItem,
  ScoringWeightsPayload,
  ScoringWeightsUpdateRequest,
  UserInfo
} from '@/types/api'
import { COMPLIANCE_DISCLAIMER } from '@/utils/compliance'
import { formatShanghaiIso } from '@/utils/format'

const DEMO_USERS: Record<string, UserInfo> = {
  citizen01: { id: '101', username: 'citizen01', realName: '张市民', badgeNo: null, role: 'ROLE_CITIZEN' },
  officer01: { id: '102', username: 'officer01', realName: '李审核', badgeNo: 'JC10001', role: 'ROLE_OFFICER' },
  admin01: { id: '103', username: 'admin01', realName: '王管理', badgeNo: null, role: 'ROLE_ADMIN' }
}

const mockUsersState: AdminUserItem[] = [
  { id: '101', username: 'citizen01', realName: '张市民', badgeNo: null, phone: null, role: 'ROLE_CITIZEN', status: 'ACTIVE', createdAt: '2026-12-02T08:00:00+08:00', updatedAt: '2026-12-02T08:00:00+08:00' },
  { id: '102', username: 'officer01', realName: '李审核', badgeNo: 'JC10001', phone: null, role: 'ROLE_OFFICER', status: 'ACTIVE', createdAt: '2026-12-02T08:00:00+08:00', updatedAt: '2026-12-02T08:00:00+08:00' },
  { id: '103', username: 'admin01', realName: '王管理', badgeNo: null, phone: null, role: 'ROLE_ADMIN', status: 'ACTIVE', createdAt: '2026-12-02T08:00:00+08:00', updatedAt: '2026-12-02T08:00:00+08:00' }
]

const mockRulesState: RuleConfigItem[] = [
  { id: '1', ruleCode: 'R01_PHOTO_MIN_COUNT', ruleName: '纯照片最少张数', ruleValue: '2', valueType: 'INT', severity: 'HARD', legalBasis: 'GA/T 832', enabled: true, description: '纯照片包至少上传张数', updatedAt: '2026-12-02T08:00:00+08:00' }
]

let mockWeightsState: ScoringWeightsPayload = {
  wCompleteness: 0.3,
  wDefect: 0.35,
  wVision: 0.2,
  wHotspot: 0.15,
  tierHighMin: 75,
  tierMinorMin: 40,
  items: []
}

const mockClausesState: NormKnowledgeClauseItem[] = []
let mockIdSeq = 2000

const DEMO_IMAGE_SVG =
  'data:image/svg+xml;charset=UTF-8,' +
  encodeURIComponent(
    '<svg xmlns="http://www.w3.org/2000/svg" width="800" height="450" viewBox="0 0 800 450"><rect width="800" height="450" fill="#e2e8f0"/><rect x="120" y="120" width="420" height="220" rx="12" fill="#94a3b8"/><rect x="250" y="275" width="160" height="42" rx="4" fill="#1d4ed8"/><text x="330" y="303" text-anchor="middle" fill="#ffffff" font-size="22" font-family="sans-serif">京A·T0001</text><circle cx="660" cy="110" r="36" fill="#dc2626"/><circle cx="660" cy="110" r="24" fill="#ffffff"/></svg>'
  )

function buildTokenResponse(user: UserInfo): AuthTokenResponse {
  return {
    accessToken: `mock-access-${user.username}`,
    refreshToken: `mock-refresh-${user.username}`,
    expiresIn: 7200,
    user
  }
}

export function mockLogin(username: string): AuthTokenResponse {
  const existing = mockUsersState.find((u) => u.username === username)
  const user: UserInfo = existing
    ? { id: existing.id, username: existing.username, realName: existing.realName, badgeNo: existing.badgeNo, role: existing.role }
    : (DEMO_USERS[username] ?? DEMO_USERS.citizen01)
  return buildTokenResponse(user)
}

export function mockRegister(payload: RegisterRequest): AuthTokenResponse {
  const now = formatShanghaiIso()
  const newUser: AdminUserItem = {
    id: String(++mockIdSeq),
    username: payload.username.trim(),
    realName: payload.realName.trim(),
    badgeNo: null,
    phone: payload.phone ?? null,
    role: 'ROLE_CITIZEN',
    status: 'ACTIVE',
    createdAt: now,
    updatedAt: now
  }
  mockUsersState.push(newUser)
  return buildTokenResponse({
    id: newUser.id,
    username: newUser.username,
    realName: newUser.realName,
    badgeNo: null,
    role: 'ROLE_CITIZEN'
  })
}

export function mockCurrentUser(): UserInfo {
  try {
    const raw = localStorage.getItem(USER_INFO_KEY)
    if (raw) {
      const parsed = JSON.parse(raw) as UserInfo
      if (parsed?.username && parsed?.role) {
        return parsed
      }
    }
  } catch {
    return DEMO_USERS.citizen01
  }
  return DEMO_USERS.citizen01
}

export function mockPrecheck(): PrecheckResponse {
  return { passed: true, warnings: [] }
}

export function mockReverseGeocode(): ReverseGeocodeResponse {
  return {
    locationText: '北京市海淀区中关村南大街演示路段',
    districtCode: '110108',
    districtName: '海淀区',
    city: '北京市',
    province: '北京市',
    source: 'MOCK'
  }
}

export function mockRecognizePlate(files: File[]): PlateRecognizeResponse {
  const first = files[0]
  const isVideo = Boolean(first && (first.type.startsWith('video/') || /\.(mp4|mov)$/i.test(first.name)))
  return {
    recognized: true,
    degraded: false,
    bestPlate: '京AT0001',
    bestConfidence: 0.962,
    candidates: [
      {
        plate: '京AT0001',
        confidence: 0.962,
        sourceFileIndex: 0,
        sourceFileName: first?.name || 'sample.jpg',
        mediaType: isVideo ? 'VIDEO' : 'PHOTO',
        keyframeIndex: isVideo ? 0 : null,
        timestampSec: isVideo ? 0.5 : null,
        bbox: { x: 0.32, y: 0.54, w: 0.24, h: 0.1 },
        framePreviewBase64: null
      }
    ],
    sampledFrameCount: Math.max(1, files.length),
    truncated: false,
    message: `已从 ${Math.max(1, files.length)} 帧画面中识别出 1 个候选号牌，请核对实拍画面后确认填入。`
  }
}

export function mockAdminRegionTree(): AdminRegionNode[] {
  return [
    {
      code: '110000',
      name: '北京市',
      level: 1,
      centerLng: 116.399042,
      centerLat: 39.903585,
      children: [
        { code: '110101', name: '东城区', level: 3, centerLng: 116.412516, centerLat: 39.916142, children: [] },
        { code: '110105', name: '朝阳区', level: 3, centerLng: 116.480327, centerLat: 39.920209, children: [] },
        { code: '110108', name: '海淀区', level: 3, centerLng: 116.304228, centerLat: 39.954805, children: [] }
      ]
    },
    {
      code: '310000',
      name: '上海市',
      level: 1,
      centerLng: 121.468098,
      centerLat: 31.233638,
      children: [
        { code: '310101', name: '黄浦区', level: 3, centerLng: 121.485836, centerLat: 31.22475, children: [] },
        { code: '310115', name: '浦东新区', level: 3, centerLng: 121.563286, centerLat: 31.223354, children: [] }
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
        },
        { code: '441900', name: '东莞市', level: 2, centerLng: 113.741062, centerLat: 23.048949, children: [] }
      ]
    }
  ]
}

export function mockAdminRegionLookup(code: string): AdminRegionLookupResponse {
  if (code === '110105') {
    return {
      code: '110105',
      name: '朝阳区',
      parentCode: '110000',
      level: 3,
      fullName: '北京市朝阳区',
      province: '北京市',
      city: '北京市',
      district: '朝阳区',
      pathCodes: ['110000', '110105'],
      pathNames: ['北京市', '朝阳区'],
      centerLng: 116.480327,
      centerLat: 39.920209
    }
  }
  return {
    code: '110108',
    name: '海淀区',
    parentCode: '110000',
    level: 3,
    fullName: '北京市海淀区',
    province: '北京市',
    city: '北京市',
    district: '海淀区',
    pathCodes: ['110000', '110108'],
    pathNames: ['北京市', '海淀区'],
    centerLng: 116.304228,
    centerLat: 39.954805
  }
}

export function mockLocationSearch(keyword: string): LocationSearchResponse {
  const q = keyword.trim()
  const samples = [
    {
      name: '中关村大街',
      address: '北京市海淀区中关村大街附近',
      districtCode: '110108',
      districtName: '海淀区',
      city: '北京市',
      province: '北京市',
      lng: 116.3105,
      lat: 39.9821
    },
    {
      name: '建国门外大街',
      address: '北京市朝阳区建国门外大街附近',
      districtCode: '110105',
      districtName: '朝阳区',
      city: '北京市',
      province: '北京市',
      lng: 116.4552,
      lat: 39.9087
    },
    {
      name: '南山科技园',
      address: '广东省深圳市南山区深南大道附近',
      districtCode: '440305',
      districtName: '南山区',
      city: '深圳市',
      province: '广东省',
      lng: 113.9438,
      lat: 22.5405
    }
  ]
  const filtered = q ? samples.filter((s) => s.name.includes(q) || s.address.includes(q) || s.districtCode.includes(q)) : samples
  return {
    items: filtered.length > 0 ? filtered : samples.slice(0, 1),
    source: 'MOCK'
  }
}

export function mockCitizenPackages(): PageResult<CitizenPackageSummary> {
  return {
    total: 1,
    page: 1,
    size: 20,
    records: [
      {
        packageId: '1890123456789012345',
        packageNo: 'ZS202612021890123456789012345',
        reportedPlate: '京A·T0001',
        detectedPlate: '京AT0001',
        locationText: '北京市海淀区中关村南大街演示路段',
        districtCode: '110108',
        status: 'QUEUED',
        statusRemark: null,
        isDuplicate: false,
        duplicateOfId: null,
        mediaCount: 2,
        createdAt: '2026-12-02T08:00:00+08:00',
        updatedAt: '2026-12-02T08:01:00+08:00'
      }
    ]
  }
}

export function mockCitizenDetail(id: string): CitizenPackageDetail {
  return {
    packageId: id,
    packageNo: `ZS20261202${id}`,
    reportedPlate: '京A·T0001',
    detectedPlate: '京AT0001',
    locationText: '北京市海淀区中关村南大街演示路段',
    districtCode: '110108',
    gpsLng: 116.3264,
    gpsLat: 39.9612,
    captureStartTime: '2026-12-02T07:55:00+08:00',
    captureEndTime: '2026-12-02T07:55:25+08:00',
    description: '演示样本证据包',
    status: 'QUEUED',
    statusRemark: null,
    isDuplicate: false,
    duplicateOfId: null,
    returnReason: null,
    createdAt: '2026-12-02T08:00:00+08:00',
    updatedAt: '2026-12-02T08:01:00+08:00',
    mediaList: [
      {
        id: '1890123456789012351',
        mediaType: 'PHOTO',
        originalFilename: 'photo_1.jpg',
        mimeType: 'image/jpeg',
        fileSize: 245760,
        width: 800,
        height: 450,
        durationSec: null,
        exifCaptureTime: '2026-12-02T07:55:00+08:00',
        accessUrl: DEMO_IMAGE_SVG,
        keyframes: []
      },
      {
        id: '1890123456789012352',
        mediaType: 'PHOTO',
        originalFilename: 'photo_2.jpg',
        mimeType: 'image/jpeg',
        fileSize: 248320,
        width: 800,
        height: 450,
        durationSec: null,
        exifCaptureTime: '2026-12-02T07:55:25+08:00',
        accessUrl: DEMO_IMAGE_SVG,
        keyframes: []
      }
    ],
    defects: []
  }
}

export function mockQueueList(): PageResult<QueuePackageItem> {
  return {
    total: 1,
    page: 1,
    size: 20,
    records: [
      {
        packageId: '1890123456789012345',
        packageNo: 'ZS202612021890123456789012345',
        reportedPlate: '京A·T0001',
        detectedPlate: '京AT0001',
        locationText: '北京市海淀区中关村南大街演示路段',
        districtCode: '110108',
        captureStartTime: '2026-12-02T07:55:00+08:00',
        captureEndTime: '2026-12-02T07:55:25+08:00',
        status: 'QUEUED',
        completenessScore: 100,
        defectPenalty: 0,
        visionConfidence: 91.5,
        hotspotScore: 28,
        reviewValueScore: 87.5,
        queueTier: 'HIGH_PRIORITY',
        systemSuggestion: 'SUGGEST_PRIORITY_REVIEW',
        aiDegraded: false,
        hardDefectCount: 0,
        riskDefectCount: 0,
        softDefectCount: 0,
        mediaCount: 2,
        assignedOfficerId: null,
        claimedAt: null,
        createdAt: '2026-12-02T08:00:00+08:00',
        version: 1
      }
    ]
  }
}

export function mockOfficerReviewDetail(packageId: string): OfficerReviewDetail {
  return {
    packageId,
    packageNo: `ZS20261202${packageId}`,
    reporterId: '101',
    reportedPlate: '京A·T0001',
    detectedPlate: '京AT0001',
    locationText: '北京市海淀区中关村南大街演示路段',
    districtCode: '110108',
    gpsLng: 116.3264,
    gpsLat: 39.9612,
    captureStartTime: '2026-12-02T07:55:00+08:00',
    captureEndTime: '2026-12-02T07:55:25+08:00',
    description: '演示样本证据包',
    status: 'REVIEWING',
    statusRemark: null,
    isDuplicate: false,
    duplicateOfId: null,
    packageHash: 'mocksha256hash0001',
    completenessScore: 100,
    defectPenalty: 0,
    visionConfidence: 91.5,
    hotspotScore: 28,
    reviewValueScore: 87.5,
    queueTier: 'HIGH_PRIORITY',
    systemSuggestion: 'SUGGEST_PRIORITY_REVIEW',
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
        id: '1890123456789012351',
        mediaType: 'PHOTO',
        originalFilename: 'photo_1.jpg',
        mimeType: 'image/jpeg',
        fileSize: 245760,
        sha256Hash: 'aabbccdd11223344',
        width: 800,
        height: 450,
        durationSec: null,
        exifCaptureTime: '2026-12-02T07:55:00+08:00',
        exifGpsLng: 116.3264,
        exifGpsLat: 39.9612,
        cameraModel: 'DemoCam',
        accessUrl: DEMO_IMAGE_SVG,
        keyframes: [],
        visionAnnotations: [
          { x: 0.15, y: 0.26, w: 0.52, h: 0.49, label: 'vehicle:car', category: 'VEHICLE', confidence: 0.93, keyframeIndex: null },
          { x: 0.31, y: 0.61, w: 0.2, h: 0.09, label: 'plate:京AT0001', category: 'PLATE', confidence: 0.96, keyframeIndex: null }
        ]
      },
      {
        id: '1890123456789012352',
        mediaType: 'PHOTO',
        originalFilename: 'photo_2.jpg',
        mimeType: 'image/jpeg',
        fileSize: 248320,
        sha256Hash: 'eeff001122334455',
        width: 800,
        height: 450,
        durationSec: null,
        exifCaptureTime: '2026-12-02T07:55:25+08:00',
        exifGpsLng: 116.3264,
        exifGpsLat: 39.9612,
        cameraModel: 'DemoCam',
        accessUrl: DEMO_IMAGE_SVG,
        keyframes: [],
        visionAnnotations: [
          { x: 0.16, y: 0.26, w: 0.52, h: 0.49, label: 'vehicle:car', category: 'VEHICLE', confidence: 0.92, keyframeIndex: null },
          { x: 0.32, y: 0.61, w: 0.2, h: 0.09, label: 'plate:京AT0001', category: 'PLATE', confidence: 0.95, keyframeIndex: null }
        ]
      }
    ],
    defects: [],
    opinion: {
      summaryText: `证据形式完整，号牌清晰可见。${COMPLIANCE_DISCLAIMER}`,
      reasoningMarkdown: `### 预审要点\n- 照片数量与拍摄间隔满足规范要求\n- 号牌识别结果与申报号牌一致\n\n${COMPLIANCE_DISCLAIMER}`,
      citedClauses: [
        { clauseCode: 'CL_GEN_01', regulationName: '道路交通安全违法行为处理程序规定', articleNo: '第二十三条' }
      ],
      generationMode: 'RULE_TEMPLATE',
      guardTriggered: false,
      officerRevisedText: null
    },
    signoffLogs: []
  }
}

export function mockOfficerLogs(): PageResult<ReviewSignoffLogItem> {
  return { records: [], total: 0, page: 1, size: 20 }
}

export function mockOfficerStats(): OfficerPersonalStats {
  return {
    totalSigned: 12,
    adoptedCount: 8,
    returnedCount: 3,
    rejectedCount: 1,
    reviewingCount: 1,
    todaySignedCount: 2,
    avgReviewMinutes: 3.5
  }
}

export function mockAnalyticsOverview(): AnalyticsOverview {
  return {
    totalPackages: 24,
    queuedCount: 5,
    reviewingCount: 2,
    signedCount: 15,
    adoptedCount: 10,
    returnedCount: 4,
    rejectedCount: 1,
    duplicateCount: 2,
    failedCount: 0,
    aiDegradedCount: 0,
    avgReviewValueScore: 76.4,
    adoptRate: 66.67,
    highPriorityCount: 12,
    minorDefectCount: 7,
    proposedRejectCount: 5
  }
}

export function mockAnalyticsDefects(): DefectDistributionItem[] {
  return [
    { defectCode: 'VISION_IMAGE_BLUR', defectName: '图像清晰度不足', severity: 'SOFT', source: 'VISION_AI', count: 5, ratio: 0.5 },
    { defectCode: 'R02_PHOTO_MIN_INTERVAL_SEC', defectName: '照片拍摄间隔不足', severity: 'HARD', source: 'RULE_ENGINE', count: 3, ratio: 0.3 }
  ]
}

export function mockAnalyticsHeatmap(): DistrictHeatmapItem[] {
  return [{ districtCode: '110108', packageCount: 14, validCount: 12, highPriorityCount: 7, avgScore: 78.2 }]
}

export function mockAnalyticsTrend(): DailyTrendItem[] {
  return [
    { date: '2026-12-01', uploadedCount: 10, queuedCount: 9, signedCount: 7, adoptedCount: 5, returnedCount: 2, rejectedCount: 0 },
    { date: '2026-12-02', uploadedCount: 14, queuedCount: 12, signedCount: 8, adoptedCount: 5, returnedCount: 2, rejectedCount: 1 }
  ]
}

export function mockOrchestratorHealth(): OrchestratorHealthResponse {
  return {
    backendStatus: 'UP',
    databaseStatus: 'UP',
    redisStatus: 'UP',
    aiServiceStatus: 'UP',
    detectorEngine: 'mock',
    detectorReady: true,
    ocrEngine: 'mock',
    ocrReady: true,
    queuedCount: 5,
    failedCount: 0
  }
}

export function mockRules(): RuleConfigItem[] {
  return mockRulesState.map((item) => ({ ...item }))
}

export function mockUpdateRule(ruleCode: string, payload: AdminUpdateRuleRequest): RuleConfigItem {
  const now = formatShanghaiIso()
  const existing = mockRulesState.find((item) => item.ruleCode === ruleCode)
  if (existing) {
    existing.ruleValue = payload.ruleValue
    existing.severity = payload.severity ?? existing.severity
    existing.legalBasis = payload.legalBasis ?? existing.legalBasis
    existing.enabled = payload.enabled
    existing.description = payload.description ?? existing.description
    existing.updatedAt = now
    return { ...existing }
  }
  const created: RuleConfigItem = {
    id: String(++mockIdSeq),
    ruleCode,
    ruleName: ruleCode,
    ruleValue: payload.ruleValue,
    valueType: 'STRING',
    severity: payload.severity ?? 'SOFT',
    legalBasis: payload.legalBasis ?? null,
    enabled: payload.enabled,
    description: payload.description ?? null,
    updatedAt: now
  }
  mockRulesState.push(created)
  return { ...created }
}

export function mockWeights(): ScoringWeightsPayload {
  return { ...mockWeightsState, items: [...mockWeightsState.items] }
}

export function mockUpdateWeights(payload: ScoringWeightsUpdateRequest): ScoringWeightsPayload {
  mockWeightsState = {
    wCompleteness: payload.wCompleteness,
    wDefect: payload.wDefect,
    wVision: payload.wVision,
    wHotspot: payload.wHotspot,
    tierHighMin: payload.tierHighMin,
    tierMinorMin: payload.tierMinorMin,
    items: []
  }
  return mockWeights()
}

export function mockClauses(): PageResult<NormKnowledgeClauseItem> {
  return {
    records: mockClausesState.map((item) => ({ ...item })),
    total: mockClausesState.length,
    page: 1,
    size: 20
  }
}

export function mockCreateClause(payload: NormClauseUpsertRequest): NormKnowledgeClauseItem {
  const item: NormKnowledgeClauseItem = {
    id: String(++mockIdSeq),
    clauseCode: payload.clauseCode,
    regulationName: payload.regulationName,
    articleNo: payload.articleNo,
    clauseText: payload.clauseText,
    defectCodeRef: payload.defectCodeRef ?? null,
    templatePhrase: payload.templatePhrase,
    enabled: payload.enabled,
    updatedAt: formatShanghaiIso()
  }
  mockClausesState.unshift(item)
  return { ...item }
}

export function mockUpdateClause(id: string, payload: NormClauseUpsertRequest): NormKnowledgeClauseItem {
  const now = formatShanghaiIso()
  const existing = mockClausesState.find((item) => item.id === id)
  if (existing) {
    existing.clauseCode = payload.clauseCode
    existing.regulationName = payload.regulationName
    existing.articleNo = payload.articleNo
    existing.clauseText = payload.clauseText
    existing.defectCodeRef = payload.defectCodeRef ?? null
    existing.templatePhrase = payload.templatePhrase
    existing.enabled = payload.enabled
    existing.updatedAt = now
    return { ...existing }
  }
  return {
    id,
    clauseCode: payload.clauseCode,
    regulationName: payload.regulationName,
    articleNo: payload.articleNo,
    clauseText: payload.clauseText,
    defectCodeRef: payload.defectCodeRef ?? null,
    templatePhrase: payload.templatePhrase,
    enabled: payload.enabled,
    updatedAt: now
  }
}

export function mockDeleteClause(id: string): ActionResult {
  const idx = mockClausesState.findIndex((item) => item.id === id)
  if (idx !== -1) {
    mockClausesState.splice(idx, 1)
  }
  return { success: true }
}

export function mockUsers(): PageResult<AdminUserItem> {
  return {
    total: mockUsersState.length,
    page: 1,
    size: 20,
    records: mockUsersState.map((item) => ({ ...item }))
  }
}

export function mockCreateUser(payload: AdminCreateUserRequest): AdminUserItem {
  const now = formatShanghaiIso()
  const created: AdminUserItem = {
    id: String(++mockIdSeq),
    username: payload.username,
    realName: payload.realName,
    badgeNo: payload.role === 'ROLE_OFFICER' ? (payload.badgeNo ?? null) : null,
    phone: payload.phone ?? null,
    role: payload.role,
    status: 'ACTIVE',
    createdAt: now,
    updatedAt: now
  }
  mockUsersState.push(created)
  return { ...created }
}

export function mockUpdateUser(id: string, payload: AdminUpdateUserRequest): AdminUserItem {
  const now = formatShanghaiIso()
  const existing = mockUsersState.find((item) => item.id === id)
  if (existing) {
    existing.realName = payload.realName
    existing.role = payload.role
    existing.badgeNo = payload.role === 'ROLE_OFFICER' ? (payload.badgeNo ?? null) : null
    existing.phone = payload.phone ?? null
    existing.updatedAt = now
    return { ...existing }
  }
  return {
    id,
    username: `mock_${id}`,
    realName: payload.realName,
    badgeNo: payload.role === 'ROLE_OFFICER' ? (payload.badgeNo ?? null) : null,
    phone: payload.phone ?? null,
    role: payload.role,
    status: 'ACTIVE',
    createdAt: now,
    updatedAt: now
  }
}

export function mockUpdateUserStatus(id: string, payload: AdminUpdateUserStatusRequest): AdminUserItem {
  const now = formatShanghaiIso()
  const existing = mockUsersState.find((item) => item.id === id)
  if (existing) {
    existing.status = payload.status
    existing.updatedAt = now
    return { ...existing }
  }
  return {
    id,
    username: `mock_${id}`,
    realName: '演示用户',
    badgeNo: null,
    phone: null,
    role: 'ROLE_CITIZEN',
    status: payload.status,
    createdAt: now,
    updatedAt: now
  }
}

export function mockRerunPackage(packageId: string): OrchestratorRerunResponse {
  return {
    packageId,
    packageNo: `ZS20261202${packageId}`,
    previousStatus: 'QUEUED',
    status: 'METADATA_PARSED',
    executionMode: 'ASYNC',
    triggeredAt: formatShanghaiIso()
  }
}
