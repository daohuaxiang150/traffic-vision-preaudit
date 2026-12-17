import { expect, test } from '@playwright/test'
import { ensureCase01InHighPriority, loginViaUi, saveDeliveryScreenshot } from './helpers'

test.describe('E2E-02: 民警高优队列领单、双层标注框核验与采信签发', () => {
  test('民警领取 CASE-01 验证要素框双层开关并完成采信终审及日志核验', async ({
    page,
    request
  }) => {
    await ensureCase01InHighPriority(request)

    await loginViaUi(page, 'officer01', 'Officer@2026')
    await page.waitForURL(/\/officer\/queue/, { timeout: 45000 })

    const targetCard = page.getByTestId('queue-card').filter({ hasText: '京A·T0001' }).first()
    await expect(targetCard).toBeVisible()
    await expect(targetCard).toContainText('高优复核')

    await saveDeliveryScreenshot(page, '03-officer-priority-queue.png')

    const claimRespPromise = page.waitForResponse(
      (res) =>
        /\/api\/v1\/officer\/queue\/\d+\/claim/.test(res.url()) &&
        res.request().method() === 'POST',
      { timeout: 45000 }
    )
    await targetCard.getByTestId('claim-package-btn').click()
    const claimResp = await claimRespPromise
    expect(claimResp.status()).toBe(200)
    await page.waitForURL(/\/officer\/reviews\/\d+/, { timeout: 45000 })

    const plateBoxes = page.locator('[data-testid="vision-box"][data-category="PLATE"]')
    await expect(plateBoxes.first()).toBeVisible()
    expect(await plateBoxes.count()).toBeGreaterThanOrEqual(1)

    const visionSwitch = page.getByTestId('toggle-vision-layer')
    await visionSwitch.click()
    await expect(page.getByTestId('vision-layer')).toHaveCount(0)
    await visionSwitch.click()
    await expect(plateBoxes.first()).toBeVisible()

    const defectSwitch = page.getByTestId('toggle-defect-layer')
    await defectSwitch.click()
    await expect(page.getByTestId('defect-layer')).toHaveCount(0)
    await defectSwitch.click()
    await expect(page.getByTestId('defect-layer')).toHaveCount(1)

    await page.getByText('双图对比').click()
    await expect(page.getByTestId('dual-compare-container')).toBeVisible()
    await expect(plateBoxes.first()).toBeVisible()

    await page.getByTestId('signoff-adopt-btn').click()
    await expect(page.getByTestId('confirm-signoff-btn')).toBeVisible()
    await saveDeliveryScreenshot(page, '04-officer-workbench-overlay-dialog.png')

    const signoffRespPromise = page.waitForResponse(
      (res) =>
        /\/api\/v1\/officer\/reviews\/\d+\/signoff/.test(res.url()) &&
        res.request().method() === 'POST',
      { timeout: 45000 }
    )
    const detailReloadPromise = page.waitForResponse(
      (res) =>
        /\/api\/v1\/officer\/reviews\/\d+(\?.*)?$/.test(res.url()) &&
        res.request().method() === 'GET',
      { timeout: 45000 }
    )
    await page.getByTestId('confirm-signoff-btn').click()
    const signoffResp = await signoffRespPromise
    expect(signoffResp.status()).toBe(200)
    const signoffJson = await signoffResp.json()
    expect(signoffJson.code).toBe('OK')
    expect(signoffJson.data.status).toBe('ADOPTED')
    const detailReloadResp = await detailReloadPromise
    expect(detailReloadResp.status()).toBe(200)

    await expect(page.getByTestId('confirm-signoff-btn')).toBeHidden()
    await expect(page.getByText('已采信通过').first()).toBeVisible()
    await expect(page.getByTestId('signoff-adopt-btn')).toHaveCount(0)
    await expect(page.getByText('JC10001').first()).toBeVisible()

    const logsRespPromise = page.waitForResponse(
      (res) => res.url().includes('/api/v1/officer/reviews/logs') && res.request().method() === 'GET',
      { timeout: 45000 }
    )
    await page.getByRole('button', { name: '签发日志与效能' }).click()
    await page.waitForURL(/\/officer\/logs/, { timeout: 45000 })
    const logsResp = await logsRespPromise
    expect(logsResp.status()).toBe(200)
    await expect(page.locator('.el-table').getByText('人工终审签发').first()).toBeVisible()
    await expect(page.locator('.el-table').getByText('采信通过').first()).toBeVisible()
    await expect(page.locator('.el-table').getByText('JC10001').first()).toBeVisible()
  })
})
