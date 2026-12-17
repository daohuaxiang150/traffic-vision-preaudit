import { expect, test } from '@playwright/test'
import { apiLogin, BACKEND_URL, loginViaUi, logoutViaUi } from './helpers'

test.describe('E2E-05: 角色越权拦截 403 与管理员只读巡检红线', () => {
  test('市民越权访问民警/管理端与批量导入返 403，管理员隐藏签发按钮且直调 signoff 返 403', async ({
    page,
    request
  }) => {
    await loginViaUi(page, 'citizen01', 'Citizen@2026')
    await page.waitForURL(/\/citizen\/upload/, { timeout: 45000 })

    await page.goto('/officer/queue', { waitUntil: 'domcontentloaded', timeout: 45000 })
    await page.waitForURL(/\/403/, { timeout: 45000 })
    await expect(page.getByText('403')).toBeVisible()

    await page.goto('/admin/dashboard', { waitUntil: 'domcontentloaded', timeout: 45000 })
    await page.waitForURL(/\/403/, { timeout: 45000 })
    await expect(page.getByText('无权访问当前页面')).toBeVisible()

    const citizenAuth = await apiLogin(request, 'citizen01', 'Citizen@2026')
    const officerQueueResp = await request.get(`${BACKEND_URL}/api/v1/officer/queue`, {
      headers: { Authorization: `Bearer ${citizenAuth.accessToken}` },
      timeout: 15000
    })
    expect(officerQueueResp.status()).toBe(403)

    const adminRulesResp = await request.get(`${BACKEND_URL}/api/v1/admin/rules`, {
      headers: { Authorization: `Bearer ${citizenAuth.accessToken}` },
      timeout: 15000
    })
    expect(adminRulesResp.status()).toBe(403)

    const batchImportResp = await request.post(`${BACKEND_URL}/api/v1/officer/packages/batch-import`, {
      headers: { Authorization: `Bearer ${citizenAuth.accessToken}` },
      timeout: 15000
    })
    expect(batchImportResp.status()).toBe(403)

    await page.goto('/citizen/upload', { waitUntil: 'domcontentloaded', timeout: 45000 })
    await logoutViaUi(page)

    await loginViaUi(page, 'admin01', 'Admin@2026')
    await page.waitForURL(/\/admin\/dashboard/, { timeout: 45000 })
    await expect(page.getByTestId('admin-kpi-grid')).toBeVisible({ timeout: 45000 })
    await page.waitForLoadState('networkidle').catch(() => undefined)

    const queueInspectBtn = page.getByRole('button', { name: '终审队列巡检' })
    await expect(queueInspectBtn).toBeVisible({ timeout: 45000 })
    const queuePageRespPromise = page.waitForResponse(
      (res) => res.url().includes('/api/v1/officer/queue') && res.request().method() === 'GET',
      { timeout: 45000 }
    )
    await queueInspectBtn.click()
    await page.waitForURL(/\/officer\/queue/, { timeout: 45000 })
    const queuePageResp = await queuePageRespPromise
    expect(queuePageResp.status()).toBe(200)

    const allTabRespPromise = page.waitForResponse(
      (res) => res.url().includes('/api/v1/officer/queue') && res.request().method() === 'GET',
      { timeout: 45000 }
    )
    await page.getByRole('tab', { name: '全部三级队列' }).click()
    const allTabResp = await allTabRespPromise
    expect(allTabResp.status()).toBe(200)

    await expect(page.getByTestId('claim-next-btn')).toHaveCount(0)
    await expect(page.getByTestId('claim-package-btn')).toHaveCount(0)

    const adminAuth = await apiLogin(request, 'admin01', 'Admin@2026')
    const queueListResp = await request.get(`${BACKEND_URL}/api/v1/officer/queue?page=1&size=10`, {
      headers: { Authorization: `Bearer ${adminAuth.accessToken}` },
      timeout: 15000
    })
    expect(queueListResp.status()).toBe(200)
    const queueListJson = await queueListResp.json()
    const firstItem = (queueListJson.data.records as Array<{ packageId: string }>)[0]
    expect(firstItem).toBeDefined()
    const targetPackageId = String(firstItem.packageId)

    await page.goto(`/officer/reviews/${targetPackageId}`, {
      waitUntil: 'domcontentloaded',
      timeout: 45000
    })
    await expect(page.getByTestId('admin-readonly-banner')).toBeVisible({ timeout: 45000 })
    await expect(page.getByTestId('officer-signoff-panel')).toHaveCount(0)
    await expect(page.getByTestId('signoff-adopt-btn')).toHaveCount(0)
    await expect(page.getByTestId('signoff-return-btn')).toHaveCount(0)
    await expect(page.getByTestId('signoff-reject-btn')).toHaveCount(0)
    await expect(page.getByTestId('workbench-claim-btn')).toHaveCount(0)

    const adminSignoffResp = await request.post(
      `${BACKEND_URL}/api/v1/officer/reviews/${targetPackageId}/signoff`,
      {
        headers: { Authorization: `Bearer ${adminAuth.accessToken}` },
        timeout: 15000,
        data: {
          decision: 'ADOPTED',
          revisedOpinionText: '越权测试',
          version: 0
        }
      }
    )
    expect(adminSignoffResp.status()).toBe(403)
  })
})
