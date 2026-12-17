import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { expect, type APIRequestContext, type Page } from '@playwright/test'

const __filename = fileURLToPath(import.meta.url)
const __dirname = path.dirname(__filename)

export const REPO_ROOT = path.resolve(__dirname, '..', '..', '..')
export const DATASET_DIR = path.join(REPO_ROOT, 'scripts', 'demo', '.cache', 'dataset')
export const SCREENSHOT_DIR = path.join(REPO_ROOT, 'docs', 'delivery', 'screenshots')
export const BACKEND_URL = process.env.E2E_BACKEND_URL || 'http://127.0.0.1:8080'

export interface DatasetCaseSpec {
  reportedPlate: string
  locationText: string
  districtCode: string
  gpsLng?: number
  gpsLat?: number
  description?: string
  expectedTier?: string
  expectedStatus?: string
  files: string[]
  controlVideo?: string
  controlPlate?: string
}

export interface DatasetManifest {
  generatedAt: string
  fontUsed: string
  cases: Record<string, DatasetCaseSpec>
}

export function loadDatasetManifest(): DatasetManifest {
  const manifestPath = path.join(DATASET_DIR, 'manifest.json')
  if (!fs.existsSync(manifestPath)) {
    throw new Error(`Synthetic dataset manifest not found at ${manifestPath}`)
  }
  return JSON.parse(fs.readFileSync(manifestPath, 'utf-8')) as DatasetManifest
}

export async function saveDeliveryScreenshot(page: Page, filename: string): Promise<string> {
  fs.mkdirSync(SCREENSHOT_DIR, { recursive: true })
  const target = path.join(SCREENSHOT_DIR, filename)
  await page.screenshot({ path: target, fullPage: false })
  return target
}

export async function apiLogin(
  request: APIRequestContext,
  username: string,
  password: string
): Promise<{ accessToken: string; userId: string; role: string }> {
  const resp = await request.post(`${BACKEND_URL}/api/v1/auth/login`, {
    data: { username, password },
    timeout: 15000
  })
  expect(resp.status()).toBe(200)
  const json = await resp.json()
  expect(json.code).toBe('OK')
  expect(json.data?.accessToken).toBeTruthy()
  expect(json.data?.user?.id).toBeDefined()
  return {
    accessToken: json.data.accessToken as string,
    userId: String(json.data.user.id),
    role: json.data.user.role as string
  }
}

function resolveMimeType(filePath: string): string {
  const ext = path.extname(filePath).toLowerCase()
  switch (ext) {
    case '.jpg':
    case '.jpeg':
      return 'image/jpeg'
    case '.png':
      return 'image/png'
    case '.webp':
      return 'image/webp'
    case '.mp4':
      return 'video/mp4'
    case '.mov':
      return 'video/quicktime'
    default:
      return 'application/octet-stream'
  }
}

export async function apiUploadCase(
  citizenToken: string,
  spec: DatasetCaseSpec
): Promise<{
  httpStatus: number
  code: string
  packageId: string
  packageNo: string
  status: string
  duplicateOfId: string | null
}> {
  const form = new FormData()
  form.append('reportedPlate', spec.reportedPlate)
  form.append('locationText', spec.locationText)
  if (spec.districtCode) {
    form.append('districtCode', spec.districtCode)
  }
  if (spec.gpsLng !== undefined) {
    form.append('gpsLng', String(spec.gpsLng))
  }
  if (spec.gpsLat !== undefined) {
    form.append('gpsLat', String(spec.gpsLat))
  }
  if (spec.description) {
    form.append('description', spec.description)
  }
  for (const filePath of spec.files) {
    const buf = fs.readFileSync(filePath)
    const blob = new Blob([buf], { type: resolveMimeType(filePath) })
    form.append('files', blob, path.basename(filePath))
  }

  const resp = await fetch(`${BACKEND_URL}/api/v1/citizen/packages`, {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${citizenToken}`
    },
    body: form,
    signal: AbortSignal.timeout(30000)
  })
  const rawText = await resp.text()
  if (!resp.ok) {
    throw new Error(`apiUploadCase failed with HTTP ${resp.status}: ${rawText.slice(0, 300)}`)
  }
  const json = JSON.parse(rawText) as {
    code?: string
    message?: string
    data?: {
      packageId?: string | number
      packageNo?: string
      status?: string
      duplicateOfId?: string | number | null
    }
  }
  if (!json.data || json.data.packageId == null || !json.data.packageNo || !json.data.status) {
    throw new Error(`apiUploadCase returned invalid payload: ${rawText.slice(0, 300)}`)
  }
  return {
    httpStatus: resp.status,
    code: String(json.code ?? ''),
    packageId: String(json.data.packageId),
    packageNo: json.data.packageNo,
    status: json.data.status,
    duplicateOfId: json.data.duplicateOfId != null ? String(json.data.duplicateOfId) : null
  }
}

export async function pollReviewDetailUntilStatus(
  request: APIRequestContext,
  officerToken: string,
  packageId: string,
  expectedStatuses: string[] = ['QUEUED'],
  timeoutMs = 120000
): Promise<Record<string, unknown>> {
  let latest: Record<string, unknown> = {}
  await expect
    .poll(
      async () => {
        try {
          const resp = await request.get(`${BACKEND_URL}/api/v1/officer/reviews/${packageId}`, {
            headers: { Authorization: `Bearer ${officerToken}` },
            timeout: 10000
          })
          if (resp.status() !== 200) {
            return 'HTTP_' + resp.status()
          }
          const json = await resp.json()
          if (json.code !== 'OK' || !json.data) {
            return 'ERR'
          }
          latest = json.data as Record<string, unknown>
          return String(latest.status)
        } catch {
          return 'REQ_TIMEOUT'
        }
      },
      { timeout: timeoutMs, intervals: [500, 1000, 1500] }
    )
    .toMatch(new RegExp(`^(${expectedStatuses.join('|')})$`))
  return latest
}

export async function ensureCase01InHighPriority(
  request: APIRequestContext
): Promise<string> {
  const manifest = loadDatasetManifest()
  const case01 = manifest.cases['CASE-01-COMPLIANT']
  const officerAuth = await apiLogin(request, 'officer01', 'Officer@2026')

  const queueResp = await request.get(
    `${BACKEND_URL}/api/v1/officer/queue?tier=HIGH_PRIORITY&page=1&size=20`,
    {
      headers: { Authorization: `Bearer ${officerAuth.accessToken}` },
      timeout: 15000
    }
  )
  expect(queueResp.status()).toBe(200)
  const queueJson = await queueResp.json()
  expect(queueJson.data).toBeTruthy()
  const records = (queueJson.data?.records ?? []) as Array<{
    packageId: string
    reportedPlate: string
    status: string
    queueTier: string
  }>
  const existingQueued = records.find(
    (r) =>
      r.reportedPlate === case01.reportedPlate &&
      r.status === 'QUEUED' &&
      r.queueTier === 'HIGH_PRIORITY'
  )
  if (existingQueued) {
    expect(existingQueued.queueTier).toBe('HIGH_PRIORITY')
    return String(existingQueued.packageId)
  }

  const citizenAuth = await apiLogin(request, 'citizen01', 'Citizen@2026')
  const listResp = await request.get(`${BACKEND_URL}/api/v1/citizen/packages?page=1&size=50`, {
    headers: { Authorization: `Bearer ${citizenAuth.accessToken}` },
    timeout: 15000
  })
  expect(listResp.status()).toBe(200)
  const listJson = await listResp.json()
  const citizenRecords = (listJson.data?.records ?? []) as Array<{
    packageId: string
    reportedPlate: string
    status: string
  }>
  const existingPkg = citizenRecords.find(
    (r) => r.reportedPlate === case01.reportedPlate && r.status !== 'DUPLICATE_BLOCKED'
  )

  let packageId: string
  if (existingPkg) {
    packageId = String(existingPkg.packageId)
    const adminAuth = await apiLogin(request, 'admin01', 'Admin@2026')
    const rerunResp = await request.post(
      `${BACKEND_URL}/api/v1/internal/orchestrator/packages/${packageId}/rerun`,
      {
        headers: { Authorization: `Bearer ${adminAuth.accessToken}` },
        timeout: 15000
      }
    )
    expect([200, 409]).toContain(rerunResp.status())
  } else {
    const uploaded = await apiUploadCase(citizenAuth.accessToken, case01)
    expect(uploaded.httpStatus).toBe(200)
    expect(uploaded.status).not.toBe('DUPLICATE_BLOCKED')
    packageId = uploaded.packageId
  }

  const detail = await pollReviewDetailUntilStatus(
    request,
    officerAuth.accessToken,
    packageId,
    ['QUEUED', 'PREAUDIT_FAILED'],
    120000
  )
  expect(detail.status).toBe('QUEUED')
  expect(detail.aiDegraded).toBe(false)
  expect(detail.queueTier).toBe('HIGH_PRIORITY')
  return packageId
}

export async function loginViaUi(page: Page, username: string, password: string): Promise<void> {
  await page.goto('/login', { waitUntil: 'domcontentloaded', timeout: 45000 })
  await page.getByTestId('login-username').fill(username)
  await page.getByTestId('login-password').fill(password)
  await page.getByTestId('login-submit').click()
  await expect(page).not.toHaveURL(/\/login/, { timeout: 45000 })
}

export async function logoutViaUi(page: Page): Promise<void> {
  const logoutBtn = page.getByRole('button', { name: '退出登录' })
  if (await logoutBtn.isVisible()) {
    await logoutBtn.click()
    await expect(page).toHaveURL(/\/login/, { timeout: 45000 })
  }
}
