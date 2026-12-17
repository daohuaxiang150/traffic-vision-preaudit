export type ErrorCode =
  | 'OK'
  | 'BAD_REQUEST'
  | 'UNAUTHORIZED'
  | 'FORBIDDEN'
  | 'NOT_FOUND'
  | 'FILE_TYPE_INVALID'
  | 'FILE_TOO_LARGE'
  | 'DUPLICATE_EVIDENCE'
  | 'STATE_CONFLICT'
  | 'OPTIMISTIC_LOCK_FAILED'
  | 'WEIGHT_SUM_INVALID'
  | 'AI_SERVICE_UNAVAILABLE'
  | 'COMPLIANCE_GUARD_BLOCKED'
  | 'INTERNAL_ERROR'

export type UserRole = 'ROLE_CITIZEN' | 'ROLE_OFFICER' | 'ROLE_ADMIN'
export type UserStatus = 'ACTIVE' | 'DISABLED'

export type PackageStatus =
  | 'UPLOADED'
  | 'DUPLICATE_BLOCKED'
  | 'METADATA_PARSED'
  | 'RULE_CHECKED'
  | 'PREAUDIT_COMPLETED'
  | 'PREAUDIT_FAILED'
  | 'QUEUED'
  | 'REVIEWING'
  | 'ADOPTED'
  | 'RETURNED_FOR_CORRECTION'
  | 'REJECTED'

export type MediaType = 'PHOTO' | 'VIDEO'
export type DefectSeverity = 'HARD' | 'SOFT' | 'RISK'
export type DefectSource = 'RULE_ENGINE' | 'VISION_AI' | 'METADATA'
export type QueueTier = 'HIGH_PRIORITY' | 'MINOR_DEFECT_CHECK' | 'PROPOSED_REJECT'
export type SystemSuggestion =
  | 'SUGGEST_PRIORITY_REVIEW'
  | 'SUGGEST_FOCUSED_CHECK'
  | 'SUGGEST_RETURN'
export type FinalDecision = 'ADOPTED' | 'RETURNED_FOR_CORRECTION' | 'REJECTED'
export type ReviewAction = 'CLAIM' | 'RELEASE' | 'SIGN_OFF' | 'REVISE_OPINION'
export type GenerationMode = 'RULE_TEMPLATE' | 'BACKEND_FALLBACK'
export type AnnotationCategory = 'VEHICLE' | 'PLATE' | 'REFERENCE' | 'SCREEN'
export type GeocodeSource = 'AMAP' | 'MOCK' | 'FALLBACK'
export type RuleValueType = 'INT' | 'DECIMAL' | 'BOOLEAN' | 'STRING'

export type DefectCode =
  | 'R01_PHOTO_MIN_COUNT'
  | 'R02_PHOTO_MIN_INTERVAL_SEC'
  | 'R03_VIDEO_MIN_DURATION_SEC'
  | 'MEDIA_MODE_INVALID'
  | 'R04_REPORT_DELAY_EXCEEDED'
  | 'R04_FUTURE_CAPTURE_TIME'
  | 'R05_EXIF_TIME_MISSING'
  | 'R05_SOFTWARE_EDITED'
  | 'R06_GPS_MISSING'
  | 'R06_GPS_DRIFT_EXCEEDED'
  | 'VISION_IMAGE_BLUR'
  | 'VISION_OVEREXPOSED'
  | 'VISION_UNDEREXPOSED'
  | 'VISION_BACKLIGHT'
  | 'VISION_OCCLUSION_RISK'
  | 'VISION_SUSPECTED_RESHOOT'
  | 'VISION_PLATE_MISMATCH'
  | 'VISION_PLATE_UNCLEAR'
  | 'VISION_VEHICLE_NOT_DETECTED'
  | 'VISION_VEHICLE_INCONSISTENT'
  | 'VISION_REFERENCE_MISSING'
  | 'AI_SERVICE_DEGRADED'

export interface ApiResponse<T> {
  code: ErrorCode
  message: string
  data: T
  traceId: string
  timestamp: string
}

export interface PageResult<T> {
  records: T[]
  total: number
  page: number
  size: number
}

export interface UserInfo {
  id: string
  username: string
  realName: string
  badgeNo: string | null
  role: UserRole
}

export interface AuthTokenResponse {
  accessToken: string
  refreshToken: string
  expiresIn: number
  user: UserInfo
}

export interface LoginRequest {
  username: string
  password: string
}

export interface RegisterRequest {
  username: string
  password: string
  realName: string
  phone?: string | null
}

export interface RefreshRequest {
  refreshToken: string
}

export interface PackageSubmitResponse {
  packageId: string
  packageNo: string
  status: PackageStatus
  statusRemark: string | null
  isDuplicate: boolean
  duplicateOfId: string | null
}

export interface PrecheckMediaItem {
  mediaType: MediaType
  fileSizeBytes: number
  mimeType: string
  captureTime?: string | null
  durationSec?: number | null
}

export interface PrecheckRequest {
  mediaItems: PrecheckMediaItem[]
}

export interface PrecheckWarning {
  code: string
  severity: DefectSeverity
  message: string
}

export interface PrecheckResponse {
  passed: boolean
  warnings: PrecheckWarning[]
}

export interface KeyframeItem {
  index: number
  timestampSec: number
  url: string
}

export interface VisionAnnotationItem {
  x: number
  y: number
  w: number
  h: number
  label: string
  category: AnnotationCategory
  confidence: number
  keyframeIndex: number | null
}

export interface DefectBboxItem {
  x: number
  y: number
  w: number
  h: number
  label: string
  keyframeIndex?: number | null
}

export interface CitizenPackageSummary {
  packageId: string
  packageNo: string
  reportedPlate: string
  detectedPlate: string | null
  locationText: string
  districtCode: string | null
  status: PackageStatus
  statusRemark: string | null
  isDuplicate: boolean
  duplicateOfId: string | null
  mediaCount: number
  createdAt: string
  updatedAt: string
}

export interface CitizenMediaItem {
  id: string
  mediaType: MediaType
  originalFilename: string
  mimeType: string
  fileSize: number
  width: number | null
  height: number | null
  durationSec: number | null
  exifCaptureTime: string | null
  accessUrl: string
  keyframes: KeyframeItem[]
}

export interface CitizenDefectItem {
  id: string
  mediaId: string | null
  defectCode: DefectCode
  defectName: string
  severity: DefectSeverity
  detailMessage: string
  bbox: DefectBboxItem | null
}

export interface CitizenPackageDetail {
  packageId: string
  packageNo: string
  reportedPlate: string
  detectedPlate: string | null
  locationText: string
  districtCode: string | null
  gpsLng: number | null
  gpsLat: number | null
  captureStartTime: string | null
  captureEndTime: string | null
  description: string | null
  status: PackageStatus
  statusRemark: string | null
  isDuplicate: boolean
  duplicateOfId: string | null
  returnReason: string | null
  createdAt: string
  updatedAt: string
  mediaList: CitizenMediaItem[]
  defects: CitizenDefectItem[]
}

export interface ReverseGeocodeResponse {
  locationText: string
  districtCode: string
  districtName: string
  city: string
  province: string
  source: GeocodeSource
}

export interface PlateRecognizeBbox {
  x: number
  y: number
  w: number
  h: number
}

export interface PlateRecognizeCandidate {
  plate: string
  confidence: number
  sourceFileIndex: number
  sourceFileName: string
  mediaType: MediaType
  keyframeIndex: number | null
  timestampSec: number | null
  bbox: PlateRecognizeBbox | null
  framePreviewBase64: string | null
}

export interface PlateRecognizeResponse {
  recognized: boolean
  degraded: boolean
  bestPlate: string | null
  bestConfidence: number
  candidates: PlateRecognizeCandidate[]
  sampledFrameCount: number
  truncated: boolean
  message: string
}

export interface LocationSearchItem {
  name: string
  address: string
  districtCode: string
  districtName: string
  city: string
  province: string
  lng: number
  lat: number
}

export interface LocationSearchResponse {
  items: LocationSearchItem[]
  source: GeocodeSource
}

export interface AdminRegionNode {
  code: string
  name: string
  level: number
  centerLng: number
  centerLat: number
  children: AdminRegionNode[]
}

export interface AdminRegionLookupResponse {
  code: string
  name: string
  parentCode: string | null
  level: number
  fullName: string
  province: string
  city: string
  district: string
  pathCodes: string[]
  pathNames: string[]
  centerLng: number
  centerLat: number
}

export interface BatchImportResultItem {
  index: number
  packageId: string | null
  packageNo: string | null
  status: string
  statusRemark: string | null
}

export interface BatchImportResponse {
  imported: number
  results: BatchImportResultItem[]
}

export interface QueuePackageItem {
  packageId: string
  packageNo: string
  reportedPlate: string
  detectedPlate: string | null
  locationText: string
  districtCode: string | null
  captureStartTime: string | null
  captureEndTime: string | null
  status: PackageStatus
  completenessScore: number | null
  defectPenalty: number | null
  visionConfidence: number | null
  hotspotScore: number | null
  reviewValueScore: number | null
  queueTier: QueueTier | null
  systemSuggestion: SystemSuggestion | null
  aiDegraded: boolean
  hardDefectCount: number
  riskDefectCount: number
  softDefectCount: number
  mediaCount: number
  assignedOfficerId: string | null
  claimedAt: string | null
  createdAt: string
  version: number
}

export interface QueueClaimResponse {
  packageId: string
  packageNo: string
  status: PackageStatus
  assignedOfficerId: string
  claimedAt: string
  version: number
}

export interface QueueReleaseResponse {
  packageId: string
  packageNo: string
  status: PackageStatus
  version: number
}

export interface OfficerMediaItem {
  id: string
  mediaType: MediaType
  originalFilename: string
  mimeType: string
  fileSize: number
  sha256Hash: string
  width: number | null
  height: number | null
  durationSec: number | null
  exifCaptureTime: string | null
  exifGpsLng: number | null
  exifGpsLat: number | null
  cameraModel: string | null
  accessUrl: string
  keyframes: KeyframeItem[]
  visionAnnotations: VisionAnnotationItem[]
}

export interface OfficerDefectItem {
  id: string
  mediaId: string | null
  defectCode: DefectCode
  defectName: string
  severity: DefectSeverity
  source: DefectSource
  ruleBasis: string | null
  detailMessage: string
  bbox: DefectBboxItem | null
  confidence: number | null
}

export interface CitedClauseRef {
  clauseCode: string
  regulationName: string
  articleNo: string
}

export interface PreauditOpinionItem {
  summaryText: string
  reasoningMarkdown: string
  citedClauses: CitedClauseRef[]
  generationMode: GenerationMode
  guardTriggered: boolean
  officerRevisedText: string | null
}

export interface ReviewSignoffLogItem {
  id: string
  packageId: string
  officerId: string
  officerName: string
  officerBadgeNo: string | null
  action: ReviewAction
  decision: FinalDecision | null
  opinionSnapshot: string | null
  evidenceHashSnapshot: string | null
  clientIp: string | null
  operatedAt: string
}

export interface OfficerReviewDetail {
  packageId: string
  packageNo: string
  reporterId: string
  reportedPlate: string
  detectedPlate: string | null
  locationText: string
  districtCode: string | null
  gpsLng: number | null
  gpsLat: number | null
  captureStartTime: string | null
  captureEndTime: string | null
  description: string | null
  status: PackageStatus
  statusRemark: string | null
  isDuplicate: boolean
  duplicateOfId: string | null
  packageHash: string | null
  completenessScore: number | null
  defectPenalty: number | null
  visionConfidence: number | null
  hotspotScore: number | null
  reviewValueScore: number | null
  queueTier: QueueTier | null
  systemSuggestion: SystemSuggestion | null
  aiDegraded: boolean
  assignedOfficerId: string | null
  claimedAt: string | null
  finalDecision: FinalDecision | null
  finalOfficerId: string | null
  signedAt: string | null
  version: number
  createdAt: string
  updatedAt: string
  mediaList: OfficerMediaItem[]
  defects: OfficerDefectItem[]
  opinion: PreauditOpinionItem | null
  signoffLogs: ReviewSignoffLogItem[]
}

export interface SignoffRequest {
  decision: FinalDecision
  revisedOpinionText?: string | null
  version: number
}

export interface SignoffResponse {
  packageId: string
  packageNo: string
  status: PackageStatus
  finalDecision: FinalDecision
  finalOfficerId: string
  signedAt: string
  version: number
  logId: string
}

export interface OfficerPersonalStats {
  totalSigned: number
  adoptedCount: number
  returnedCount: number
  rejectedCount: number
  reviewingCount: number
  todaySignedCount: number
  avgReviewMinutes: number
}

export interface AdminUserItem {
  id: string
  username: string
  realName: string
  badgeNo: string | null
  phone: string | null
  role: UserRole
  status: UserStatus
  createdAt: string
  updatedAt: string
}

export interface RuleConfigItem {
  id: string
  ruleCode: string
  ruleName: string
  ruleValue: string
  valueType: RuleValueType
  severity: DefectSeverity
  legalBasis: string | null
  enabled: boolean
  description: string | null
  updatedAt: string
}

export interface ScoringWeightEntry {
  id: string
  weightKey: string
  weightValue: number
  description: string | null
}

export interface ScoringWeightsPayload {
  wCompleteness: number
  wDefect: number
  wVision: number
  wHotspot: number
  tierHighMin: number
  tierMinorMin: number
  items: ScoringWeightEntry[]
}

export interface NormKnowledgeClauseItem {
  id: string
  clauseCode: string
  regulationName: string
  articleNo: string
  clauseText: string
  defectCodeRef: string | null
  templatePhrase: string
  enabled: boolean
  updatedAt: string
}

export interface AnalyticsOverview {
  totalPackages: number
  queuedCount: number
  reviewingCount: number
  signedCount: number
  adoptedCount: number
  returnedCount: number
  rejectedCount: number
  duplicateCount: number
  failedCount: number
  aiDegradedCount: number
  avgReviewValueScore: number
  adoptRate: number
  highPriorityCount: number
  minorDefectCount: number
  proposedRejectCount: number
}

export interface DefectDistributionItem {
  defectCode: DefectCode
  defectName: string
  severity: DefectSeverity
  source: DefectSource
  count: number
  ratio: number
}

export interface DistrictHeatmapItem {
  districtCode: string
  packageCount: number
  validCount: number
  highPriorityCount: number
  avgScore: number
}

export interface DailyTrendItem {
  date: string
  uploadedCount: number
  queuedCount: number
  signedCount: number
  adoptedCount: number
  returnedCount: number
  rejectedCount: number
}

export interface OrchestratorHealthResponse {
  backendStatus: string
  databaseStatus: string
  redisStatus: string
  aiServiceStatus: string
  detectorEngine: string
  detectorReady: boolean
  ocrEngine: string
  ocrReady: boolean
  queuedCount: number
  failedCount: number
}

export interface OrchestratorRerunResponse {
  packageId: string
  packageNo: string
  previousStatus: PackageStatus
  status: PackageStatus
  executionMode: 'ASYNC'
  triggeredAt: string
}

export interface QueueReleaseRequest {
  reason?: string | null
}

export interface AdminCreateUserRequest {
  username: string
  password: string
  realName: string
  badgeNo?: string | null
  phone?: string | null
  role: UserRole
}

export interface AdminUpdateUserRequest {
  realName: string
  badgeNo?: string | null
  phone?: string | null
  role: UserRole
  password?: string | null
}

export interface AdminUpdateUserStatusRequest {
  status: UserStatus
}

export interface AdminUpdateRuleRequest {
  ruleValue: string
  severity?: DefectSeverity
  legalBasis?: string | null
  enabled: boolean
  description?: string | null
}

export interface ScoringWeightsUpdateRequest {
  wCompleteness: number
  wDefect: number
  wVision: number
  wHotspot: number
  tierHighMin: number
  tierMinorMin: number
}

export interface NormClauseUpsertRequest {
  clauseCode: string
  regulationName: string
  articleNo: string
  clauseText: string
  defectCodeRef?: string | null
  templatePhrase: string
  enabled: boolean
}

export interface ActionResult {
  success: boolean
}
