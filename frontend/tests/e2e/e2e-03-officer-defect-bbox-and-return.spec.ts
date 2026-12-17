import { expect, test } from '@playwright/test'
import {
  apiLogin,
  apiUploadCase,
  loadDatasetManifest,
  loginViaUi,
  logoutViaUi,
  pollReviewDetailUntilStatus,
  saveDeliveryScreenshot
} from './helpers'

test.describe('E2E-03: 视觉瑕疵框图层开关与退回补正市民回看', () => {
  test('民警核验 CASE-04 非空瑕疵框并退回 CASE-02，市民端回看退回理由与瑕疵明细', async ({
    page,
    request
  }) => {
    const manifest = loadDatasetManifest()
    const case04 = manifest.cases['CASE-04-BLUR-AND-OVEREXPOSED']
    const case02 = manifest.cases['CASE-02-INTERVAL-SHORT']

    const citizenAuth = await apiLogin(request, 'citizen01', 'Citizen@2026')
    const officerAuth = await apiLogin(request, 'officer01', 'Officer@2026')

    const c4Submit = await apiUploadCase(citizenAuth.accessToken, case04)
    expect(c4Submit.httpStatus).toBe(200)
    expect(c4Submit.status).not.toBe('DUPLICATE_BLOCKED')

    const c4Detail = await pollReviewDetailUntilStatus(
      request,
      officerAuth.accessToken,
      c4Submit.packageId,
      ['QUEUED', 'PREAUDIT_FAILED'],
      120000
    )
    expect(c4Detail.status).toBe('QUEUED')
    expect(c4Detail.aiDegraded).toBe(false)
    expect(c4Detail.queueTier).toBe('MINOR_DEFECT_CHECK')
    const c4Defects = c4Detail.defects as Array<{ severity: string; bbox?: unknown }>
    expect(c4Defects.some((d) => d.bbox != null)).toBe(true)
    expect(c4Defects.filter((d) => d.severity === 'HARD').length).toBe(0)

    const c2Submit = await apiUploadCase(citizenAuth.accessToken, case02)
    expect(c2Submit.httpStatus).toBe(200)
    expect(c2Submit.status).not.toBe('DUPLICATE_BLOCKED')

    const c2Detail = await pollReviewDetailUntilStatus(
      request,
      officerAuth.accessToken,
      c2Submit.packageId,
      ['QUEUED', 'PREAUDIT_FAILED'],
      120000
    )
    expect(c2Detail.status).toBe('QUEUED')
    expect(c2Detail.aiDegraded).toBe(false)
    expect(c2Detail.queueTier).toBe('PROPOSED_REJECT')
    const c2DefectCodes = (c2Detail.defects as Array<{ defectCode: string }>).map((d) => d.defectCode)
    expect(c2DefectCodes).toContain('R02_PHOTO_MIN_INTERVAL_SEC')

    await loginViaUi(page, 'officer01', 'Officer@2026')
    await page.waitForURL(/\/officer\/queue/, { timeout: 45000 })

    await page.getByRole('tab', { name: '瑕疵重点核验' }).click()
    const c4Card = page.getByTestId('queue-card').filter({ hasText: case04.reportedPlate }).first()
    await expect(c4Card).toBeVisible()
    const claimC4RespPromise = page.waitForResponse(
      (res) =>
        res.url().includes(`/api/v1/officer/queue/${c4Submit.packageId}/claim`) &&
        res.request().method() === 'POST',
      { timeout: 45000 }
    )
    await c4Card.getByTestId('claim-package-btn').click()
    const claimC4Resp = await claimC4RespPromise
    expect(claimC4Resp.status()).toBe(200)
    await page.waitForURL(new RegExp(`/officer/reviews/${c4Submit.packageId}`), { timeout: 45000 })

    const defectBoxes = page.getByTestId('defect-box')
    await expect(defectBoxes.first()).toBeVisible()
    expect(await defectBoxes.count()).toBeGreaterThanOrEqual(1)

    await page.getByTestId('defect-item-btn').first().click()
    await expect(page.locator('[data-testid="defect-box"][data-highlighted="true"]').first()).toBeVisible()

    await saveDeliveryScreenshot(page, '04b-officer-workbench-defect-bbox.png')

    const defectSwitch = page.getByTestId('toggle-defect-layer')
    await defectSwitch.click()
    await expect(page.getByTestId('defect-layer')).toHaveCount(0)
    await defectSwitch.click()
    await expect(defectBoxes.first()).toBeVisible()

    await page.getByRole('button', { name: '释放持单退回队列' }).click()
    const confirmReleaseBtn = page.getByRole('button', { name: '确认释放' })
    await expect(confirmReleaseBtn).toBeVisible()
    const releaseRespPromise = page.waitForResponse(
      (res) =>
        res.url().includes(`/api/v1/officer/queue/${c4Submit.packageId}/release`) &&
        res.request().method() === 'POST',
      { timeout: 45000 }
    )
    await confirmReleaseBtn.click()
    const releaseResp = await releaseRespPromise
    expect(releaseResp.status()).toBe(200)
    expect((await releaseResp.json()).code).toBe('OK')
    await page.waitForURL(/\/officer\/queue/, { timeout: 45000 })

    await page.getByRole('tab', { name: '建议退回队列' }).click()
    const c2Card = page.getByTestId('queue-card').filter({ hasText: case02.reportedPlate }).first()
    await expect(c2Card).toBeVisible()
    const claimC2RespPromise = page.waitForResponse(
      (res) =>
        res.url().includes(`/api/v1/officer/queue/${c2Submit.packageId}/claim`) &&
        res.request().method() === 'POST',
      { timeout: 45000 }
    )
    await c2Card.getByTestId('claim-package-btn').click()
    const claimC2Resp = await claimC2RespPromise
    expect(claimC2Resp.status()).toBe(200)
    await page.waitForURL(new RegExp(`/officer/reviews/${c2Submit.packageId}`), { timeout: 45000 })

    const returnText = '照片拍摄时间间隔仅8秒，未满足大于10秒取证规范，请重新拍摄间隔超过10秒的两张照片后补正提交。'
    await page.getByTestId('revised-opinion-input').fill(returnText)
    await page.getByTestId('signoff-return-btn').click()
    await expect(page.getByTestId('confirm-signoff-btn')).toBeVisible()

    const signoffRespPromise = page.waitForResponse(
      (res) =>
        res.url().includes(`/api/v1/officer/reviews/${c2Submit.packageId}/signoff`) &&
        res.request().method() === 'POST',
      { timeout: 45000 }
    )
    const detailReloadPromise = page.waitForResponse(
      (res) =>
        new RegExp(`/api/v1/officer/reviews/${c2Submit.packageId}(\\?.*)?$`).test(res.url()) &&
        res.request().method() === 'GET',
      { timeout: 45000 }
    )
    await page.getByTestId('confirm-signoff-btn').click()
    const signoffResp = await signoffRespPromise
    expect(signoffResp.status()).toBe(200)
    const signoffJson = await signoffResp.json()
    expect(signoffJson.code).toBe('OK')
    expect(signoffJson.data.status).toBe('RETURNED_FOR_CORRECTION')
    const detailReloadResp = await detailReloadPromise
    expect(detailReloadResp.status()).toBe(200)

    await expect(page.getByTestId('confirm-signoff-btn')).toBeHidden()
    await expect(page.getByText('已退回补正').first()).toBeVisible()
    await expect(page.getByTestId('signoff-return-btn')).toHaveCount(0)

    await logoutViaUi(page)

    await loginViaUi(page, 'citizen01', 'Citizen@2026')
    await page.goto(`/citizen/packages/${c2Submit.packageId}`)
    const reasonCard = page.getByTestId('citizen-return-reason')
    await expect(reasonCard).toBeVisible()
    await expect(reasonCard).toContainText(returnText)

    const defectList = page.getByTestId('citizen-defect-list')
    await expect(defectList).toBeVisible()
    await expect(defectList).toContainText('R02_PHOTO_MIN_INTERVAL_SEC')
    await expect(page.getByText('JC10001')).toHaveCount(0)

    await saveDeliveryScreenshot(page, '05-citizen-return-defect-detail.png')
  })
})
