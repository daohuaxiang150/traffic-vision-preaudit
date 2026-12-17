import type {
  AnnotationCategory,
  DefectSeverity,
  DefectSource,
  FinalDecision,
  PackageStatus,
  QueueTier,
  ReviewAction,
  SystemSuggestion,
  UserRole
} from '@/types/api'

export type TagType = 'primary' | 'success' | 'warning' | 'danger' | 'info'

const shanghaiDateTimeFormatter = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false
})

export function formatShanghaiIso(date: Date = new Date()): string {
  const parts = shanghaiDateTimeFormatter.formatToParts(date)
  const getPart = (type: Intl.DateTimeFormatPartTypes) => parts.find((p) => p.type === type)?.value ?? ''
  const hour = getPart('hour') === '24' ? '00' : getPart('hour')
  return `${getPart('year')}-${getPart('month')}-${getPart('day')}T${hour}:${getPart('minute')}:${getPart('second')}+08:00`
}

export function resolveMediaUrl(url: string | null | undefined): string {
  if (!url) {
    return ''
  }
  if (/^(https?:|data:|blob:)/i.test(url)) {
    return url
  }
  const apiBase = import.meta.env.VITE_API_BASE_URL || 'http://localhost:8080/api/v1'
  if (/^https?:\/\//i.test(apiBase)) {
    const origin = new URL(apiBase).origin
    return url.startsWith('/') ? `${origin}${url}` : `${origin}/${url}`
  }
  if (url.startsWith('/')) {
    return url
  }
  const normalizedBase = apiBase.replace(/\/+$/, '')
  const prefixedBase = normalizedBase.startsWith('/') ? normalizedBase : `/${normalizedBase}`
  return `${prefixedBase}/${url.replace(/^\/+/, '')}`
}

export function formatDateTime(value: string | null | undefined): string {
  if (!value) {
    return '-'
  }
  const trimmed = value.trim()
  if (!trimmed) {
    return '-'
  }
  const hasOffset = /(?:Z|[+-]\d{2}:?\d{2})$/i.test(trimmed)
  const isoCandidate = /^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}/.test(trimmed)
    ? `${trimmed.replace(' ', 'T')}${hasOffset ? '' : '+08:00'}`
    : trimmed
  const parsed = new Date(isoCandidate)
  if (Number.isNaN(parsed.getTime())) {
    const normalized = trimmed.replace('T', ' ')
    return normalized.length >= 19 ? normalized.slice(0, 19) : normalized
  }
  const parts = shanghaiDateTimeFormatter.formatToParts(parsed)
  const getPart = (type: Intl.DateTimeFormatPartTypes) => parts.find((p) => p.type === type)?.value ?? ''
  const hour = getPart('hour') === '24' ? '00' : getPart('hour')
  return `${getPart('year')}-${getPart('month')}-${getPart('day')} ${hour}:${getPart('minute')}:${getPart('second')}`
}

export function formatFileSize(bytes: number | null | undefined): string {
  if (bytes == null || Number.isNaN(bytes)) {
    return '-'
  }
  if (bytes < 1024) {
    return `${bytes} B`
  }
  if (bytes < 1024 * 1024) {
    return `${(bytes / 1024).toFixed(1)} KB`
  }
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`
}

export function formatScore(value: number | null | undefined): string {
  if (value == null || Number.isNaN(value)) {
    return '-'
  }
  return Number(value).toFixed(2)
}

export function getRoleLabel(role: UserRole | null | undefined): string {
  switch (role) {
    case 'ROLE_CITIZEN':
      return '市民举报端'
    case 'ROLE_OFFICER':
      return '审核民警'
    case 'ROLE_ADMIN':
      return '系统管理员'
    default:
      return '访客'
  }
}

export function getStatusMeta(status: PackageStatus | string): { label: string; type: TagType } {
  switch (status) {
    case 'UPLOADED':
      return { label: '已上传', type: 'info' }
    case 'DUPLICATE_BLOCKED':
      return { label: '重复拦截', type: 'warning' }
    case 'METADATA_PARSED':
      return { label: '元数据已解析', type: 'info' }
    case 'RULE_CHECKED':
      return { label: '规则校验完成', type: 'info' }
    case 'PREAUDIT_COMPLETED':
      return { label: '预审已完成', type: 'primary' }
    case 'PREAUDIT_FAILED':
      return { label: '预审异常', type: 'danger' }
    case 'QUEUED':
      return { label: '待人工复核', type: 'primary' }
    case 'REVIEWING':
      return { label: '民警复核中', type: 'warning' }
    case 'ADOPTED':
      return { label: '已采信通过', type: 'success' }
    case 'RETURNED_FOR_CORRECTION':
      return { label: '已退回补正', type: 'warning' }
    case 'REJECTED':
      return { label: '不予采纳', type: 'danger' }
    default:
      return { label: status || '-', type: 'info' }
  }
}

export function getQueueTierMeta(tier: QueueTier | null | undefined): { label: string; type: TagType } {
  switch (tier) {
    case 'HIGH_PRIORITY':
      return { label: '高优复核队列', type: 'success' }
    case 'MINOR_DEFECT_CHECK':
      return { label: '瑕疵重点核验', type: 'warning' }
    case 'PROPOSED_REJECT':
      return { label: '建议退回队列', type: 'danger' }
    default:
      return { label: '未分级', type: 'info' }
  }
}

export function getSuggestionLabel(suggestion: SystemSuggestion | null | undefined): string {
  switch (suggestion) {
    case 'SUGGEST_PRIORITY_REVIEW':
      return '建议优先复核'
    case 'SUGGEST_FOCUSED_CHECK':
      return '建议重点核验瑕疵'
    case 'SUGGEST_RETURN':
      return '建议退回补正或不予采纳'
    default:
      return '暂无建议'
  }
}

export function getSeverityMeta(severity: DefectSeverity | string): { label: string; type: TagType } {
  switch (severity) {
    case 'HARD':
      return { label: '硬性瑕疵', type: 'danger' }
    case 'RISK':
      return { label: '风险预警', type: 'warning' }
    case 'SOFT':
      return { label: '一般瑕疵', type: 'info' }
    default:
      return { label: severity || '-', type: 'info' }
  }
}

export function getSourceLabel(source: DefectSource | string): string {
  switch (source) {
    case 'RULE_ENGINE':
      return '合规规则引擎'
    case 'VISION_AI':
      return 'YOLO/OCR 视觉引擎'
    case 'METADATA':
      return '元数据解析'
    default:
      return source || '-'
  }
}

export function getDecisionMeta(decision: FinalDecision | null | undefined): { label: string; type: TagType } {
  switch (decision) {
    case 'ADOPTED':
      return { label: '采信通过', type: 'success' }
    case 'RETURNED_FOR_CORRECTION':
      return { label: '退回补正', type: 'warning' }
    case 'REJECTED':
      return { label: '不予采纳', type: 'danger' }
    default:
      return { label: '-', type: 'info' }
  }
}

export function getReviewActionLabel(action: ReviewAction | string): string {
  switch (action) {
    case 'CLAIM':
      return '领取复核'
    case 'RELEASE':
      return '释放退回队列'
    case 'SIGN_OFF':
      return '人工终审签发'
    case 'REVISE_OPINION':
      return '修订预审意见'
    default:
      return action || '-'
  }
}

export function getAnnotationColor(category: AnnotationCategory | string): string {
  switch (category) {
    case 'VEHICLE':
      return '#2563eb'
    case 'PLATE':
      return '#059669'
    case 'REFERENCE':
      return '#d97706'
    case 'SCREEN':
      return '#9333ea'
    default:
      return '#64748b'
  }
}

export function getAnnotationCategoryLabel(category: AnnotationCategory | string): string {
  switch (category) {
    case 'VEHICLE':
      return '车辆'
    case 'PLATE':
      return '号牌'
    case 'REFERENCE':
      return '参照物'
    case 'SCREEN':
      return '屏幕特征'
    default:
      return category || '未知类别'
  }
}
