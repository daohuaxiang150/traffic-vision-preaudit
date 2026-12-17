import { expect, test } from '@playwright/test'
import {
  apiLogin,
  loadDatasetManifest,
  loginViaUi,
  pollReviewDetailUntilStatus,
  saveDeliveryScreenshot
} from './helpers'

test.describe('E2E-01: 市民上传预检、自动定位与重复查重闭环', () => {
  test('市民上传 CASE-01 预检通过入高优队列，复传 CASE-06 命中 HTTP 200 查重提示', async ({
    page,
    context,
    request
  }) => {
    const manifest = loadDatasetManifest()
    const case01 = manifest.cases['CASE-01-COMPLIANT']
    expect(case01.files.length).toBe(2)

    await context.grantPermissions(['geolocation'])
    await context.setGeolocation({ latitude: 39.99, longitude: 116.31 })

    await loginViaUi(page, 'citizen01', 'Citizen@2026')
    await expect(page).toHaveURL(/\/citizen\/upload/)

    await page.getByTestId('open-map-picker-btn').click()
    await expect(page.getByTestId('offline-map-canvas')).toBeVisible()
    await page.getByTestId('map-search-input').fill('深圳市南山区')
    await page.getByTestId('map-search-btn').click()
    await page.getByTestId('map-search-item-0').click()
    await page.getByTestId('map-confirm-btn').click()
    await expect(page.getByTestId('input-district-code')).toHaveValue('440305')

    await page.getByTestId('auto-locate-btn').click()
    await expect(page.getByTestId('location-notice')).toContainText('定位成功')
    await expect(page.getByTestId('input-location-text')).not.toHaveValue('')
    await expect(page.getByTestId('input-district-code')).toHaveValue('110108')

    await page.getByTestId('upload-file-input').setInputFiles(case01.files)
    const precheckBar = page.getByTestId('precheck-bar')
    await expect(precheckBar).toBeVisible()
    await expect(precheckBar).toContainText('拍摄前轻量预检通过')

    await page.getByTestId('recognize-plate-btn').click()
    await expect(page.getByTestId('plate-confirm-input')).toHaveValue('京AT0001', { timeout: 30000 })
    await page.getByTestId('plate-confirm-submit-btn').click()
    await expect(page.getByTestId('input-reported-plate')).toHaveValue('京AT0001')
    await expect(page.getByTestId('plate-confirm-badge')).toBeVisible()

    await page.getByTestId('input-reported-plate').fill(case01.reportedPlate)
    await page.getByTestId('input-location-text').fill(case01.locationText)
    await page.getByTestId('input-district-code').fill(case01.districtCode)

    await saveDeliveryScreenshot(page, '01-citizen-upload-precheck-locate.png')

    const firstSubmitRespPromise = page.waitForResponse(
      (res) =>
        /\/api\/v1\/citizen\/packages(?:\?.*)?$/.test(res.url()) &&
        res.request().method() === 'POST',
      { timeout: 45000 }
    )
    await page.getByTestId('submit-package-btn').click()
    const firstSubmitResp = await firstSubmitRespPromise
    expect(firstSubmitResp.status()).toBe(200)
    const firstSubmitJson = await firstSubmitResp.json()
    expect(firstSubmitJson.code).toBe('OK')
    expect(firstSubmitJson.data.status).not.toBe('DUPLICATE_BLOCKED')
    const case01PackageId = String(firstSubmitJson.data.packageId)

    await expect(page.getByTestId('upload-success-card')).toBeVisible()
    await page.getByRole('button', { name: '继续上传下一组' }).click()

    const officerAuth = await apiLogin(request, 'officer01', 'Officer@2026')
    const queuedDetail = await pollReviewDetailUntilStatus(
      request,
      officerAuth.accessToken,
      case01PackageId,
      ['QUEUED', 'PREAUDIT_FAILED'],
      120000
    )
    expect(queuedDetail.status, 'CASE-01 预审未成功入队').toBe('QUEUED')
    expect(queuedDetail.aiDegraded, 'CASE-01 视觉阶段发生降级，未按预期进入高优队列').toBe(false)
    expect(queuedDetail.queueTier).toBe('HIGH_PRIORITY')
    expect(Number(queuedDetail.reviewValueScore)).toBeGreaterThanOrEqual(75)
    expect((queuedDetail.defects as unknown[]).length).toBe(0)

    await page.getByTestId('upload-file-input').setInputFiles(case01.files)
    await expect(page.getByTestId('precheck-bar')).toContainText('拍摄前轻量预检通过')
    await page.getByTestId('input-reported-plate').fill(case01.reportedPlate)
    await page.getByTestId('input-location-text').fill(case01.locationText)
    await page.getByTestId('input-district-code').fill(case01.districtCode)

    const dupSubmitRespPromise = page.waitForResponse(
      (res) =>
        /\/api\/v1\/citizen\/packages(?:\?.*)?$/.test(res.url()) &&
        res.request().method() === 'POST',
      { timeout: 45000 }
    )
    await page.getByTestId('submit-package-btn').click()
    const dupSubmitResp = await dupSubmitRespPromise
    expect(dupSubmitResp.status()).toBe(200)
    const dupSubmitJson = await dupSubmitResp.json()
    expect(dupSubmitJson.code).toBe('OK')
    expect(dupSubmitJson.data.status).toBe('DUPLICATE_BLOCKED')
    expect(String(dupSubmitJson.data.duplicateOfId)).toBe(case01PackageId)

    await expect(page.getByTestId('duplicate-result-card')).toBeVisible()
    await saveDeliveryScreenshot(page, '02-citizen-duplicate-card.png')

    await page.getByTestId('duplicate-jump-detail').click()
    await page.waitForURL(new RegExp(`/citizen/packages/${case01PackageId}`), { timeout: 45000 })
    await expect(page.getByText(case01.reportedPlate)).toBeVisible()
  })
})
