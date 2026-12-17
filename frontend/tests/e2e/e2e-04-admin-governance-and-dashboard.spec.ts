import { expect, test } from '@playwright/test'
import { apiLogin, BACKEND_URL, loginViaUi, saveDeliveryScreenshot } from './helpers'

test.describe('E2E-04: 管理员 ECharts 看板、权重和校验与规则条文治理', () => {
  test('管理员校验 ECharts 6 看板渲染、四维权重和拦截与规则条文增删改', async ({
    page,
    request
  }) => {
    await loginViaUi(page, 'admin01', 'Admin@2026')
    await page.waitForURL(/\/admin\/dashboard/, { timeout: 45000 })

    await expect(page.getByTestId('admin-kpi-grid')).toBeVisible({ timeout: 45000 })
    for (const chartId of ['chart-trend', 'chart-tier', 'chart-defects', 'chart-heatmap']) {
      const canvas = page.getByTestId(chartId).locator('canvas').first()
      await expect(canvas).toBeVisible({ timeout: 45000 })
      const box = await canvas.boundingBox()
      expect(box).not.toBeNull()
      expect((box?.width ?? 0) > 100).toBe(true)
      expect((box?.height ?? 0) > 100).toBe(true)
    }

    await page.waitForLoadState('networkidle').catch(() => undefined)
    await saveDeliveryScreenshot(page, '06-admin-echarts-dashboard.png')

    const loadWeightsRespPromise = page.waitForResponse(
      (res) => res.url().includes('/api/v1/admin/weights') && res.request().method() === 'GET',
      { timeout: 45000 }
    )
    await page.getByRole('button', { name: '复核评分权重' }).click()
    await page.waitForURL(/\/admin\/weights/, { timeout: 45000 })
    const loadWeightsResp = await loadWeightsRespPromise
    expect(loadWeightsResp.status()).toBe(200)

    const w1Input = page.getByTestId('input-w-completeness').locator('input')
    await expect(w1Input).toBeVisible({ timeout: 45000 })
    await w1Input.fill('0.5000')
    await w1Input.blur()
    await expect(page.getByTestId('weight-validation-error')).toBeVisible()
    await expect(page.getByTestId('save-weights-btn')).toBeDisabled()

    await page.getByRole('button', { name: '恢复推荐默认值' }).click()
    await expect(page.getByTestId('weight-sum-tag')).toContainText('1.0000')
    await expect(page.getByTestId('save-weights-btn')).toBeEnabled()
    const saveWeightsRespPromise = page.waitForResponse(
      (res) => res.url().includes('/api/v1/admin/weights') && res.request().method() === 'PUT',
      { timeout: 45000 }
    )
    await page.getByTestId('save-weights-btn').click()
    const saveWeightsResp = await saveWeightsRespPromise
    expect(saveWeightsResp.status()).toBe(200)
    expect((await saveWeightsResp.json()).code).toBe('OK')
    await expect(page.getByTestId('weight-sum-tag')).toContainText('1.0000')
    await expect(page.getByTestId('save-weights-btn')).toBeEnabled()

    await saveDeliveryScreenshot(page, '07-admin-weights-config.png')

    const loadRulesRespPromise = page.waitForResponse(
      (res) => res.url().includes('/api/v1/admin/rules') && res.request().method() === 'GET',
      { timeout: 45000 }
    )
    await page.getByRole('button', { name: '合规规则阈值' }).click()
    await page.waitForURL(/\/admin\/rules/, { timeout: 45000 })
    const loadRulesResp = await loadRulesRespPromise
    expect(loadRulesResp.status()).toBe(200)
    const r01Row = page.locator('.el-table__row').filter({ hasText: 'R01_PHOTO_MIN_COUNT' }).first()
    await expect(r01Row).toBeVisible({ timeout: 45000 })
    await r01Row.getByRole('button', { name: '编辑' }).click()
    const ruleDialog = page.locator('.el-dialog').filter({ hasText: '编辑规则：R01_PHOTO_MIN_COUNT' })
    await expect(ruleDialog).toBeVisible()
    const updateRuleRespPromise = page.waitForResponse(
      (res) =>
        res.url().includes('/api/v1/admin/rules/R01_PHOTO_MIN_COUNT') &&
        res.request().method() === 'PUT',
      { timeout: 45000 }
    )
    await ruleDialog.getByRole('button', { name: '保存并刷新缓存' }).click()
    const updateRuleResp = await updateRuleRespPromise
    expect(updateRuleResp.status()).toBe(200)
    expect((await updateRuleResp.json()).code).toBe('OK')
    await expect(ruleDialog).toBeHidden()
    await expect(r01Row).toBeVisible()

    const loadClausesRespPromise = page.waitForResponse(
      (res) => res.url().includes('/api/v1/admin/clauses') && res.request().method() === 'GET',
      { timeout: 45000 }
    )
    await page.getByRole('button', { name: '规范条文知识库' }).click()
    await page.waitForURL(/\/admin\/clauses/, { timeout: 45000 })
    const loadClausesResp = await loadClausesRespPromise
    expect(loadClausesResp.status()).toBe(200)
    await expect(page.getByTestId('create-clause-btn')).toBeVisible({ timeout: 45000 })
    await page.getByTestId('create-clause-btn').click()

    const dialog = page.locator('.el-dialog').filter({ hasText: '新增规范条文' })
    await expect(dialog).toBeVisible()
    await dialog.getByPlaceholder('例如：CL_CUSTOM_01').fill('CL_E2E_TMP_01')
    await dialog.getByPlaceholder('例如：第二十四条').fill('第九十九条')
    await dialog.getByPlaceholder('例如：GA/T 832 道路交通安全违法行为图像取证技术规范').fill('违法停车取证辅助测试规范')
    const textareas = dialog.locator('textarea')
    await textareas.nth(0).fill('自动化验证条文原文，用于确认条文知识库动态维护生效。')
    await textareas.nth(1).fill('自动化验证预审辅助片语，仅供民警人工核验参考。')
    let createdClauseId: string | null = null
    let clauseDeleted = false
    try {
      const createClauseRespPromise = page.waitForResponse(
        (res) => /\/api\/v1\/admin\/clauses(\?.*)?$/.test(res.url()) && res.request().method() === 'POST',
        { timeout: 45000 }
      )
      await dialog.getByRole('button', { name: '保存' }).click()
      const createClauseResp = await createClauseRespPromise
      expect(createClauseResp.status()).toBe(200)
      const createClauseJson = await createClauseResp.json()
      expect(createClauseJson.code).toBe('OK')
      createdClauseId = String(createClauseJson.data.id)
      await expect(dialog).toBeHidden()

      await page.getByPlaceholder('搜索法规/条文关键词').fill('CL_E2E_TMP_01')
      const searchRespPromise = page.waitForResponse(
        (res) => res.url().includes('/api/v1/admin/clauses') && res.request().method() === 'GET',
        { timeout: 45000 }
      )
      await page.getByRole('button', { name: '查询' }).click()
      const searchResp = await searchRespPromise
      expect(searchResp.status()).toBe(200)

      const clauseRow = page.locator('.el-table__row').filter({ hasText: 'CL_E2E_TMP_01' }).first()
      await expect(clauseRow).toBeVisible()
      await clauseRow.getByRole('button', { name: '删除' }).click()
      const confirmDeleteBtn = page.getByRole('button', { name: '确认删除' })
      await expect(confirmDeleteBtn).toBeVisible()
      const deleteClauseRespPromise = page.waitForResponse(
        (res) =>
          res.url().includes(`/api/v1/admin/clauses/${createdClauseId}`) &&
          res.request().method() === 'DELETE',
        { timeout: 45000 }
      )
      const reloadAfterDeletePromise = page.waitForResponse(
        (res) => res.url().includes('/api/v1/admin/clauses') && res.request().method() === 'GET',
        { timeout: 45000 }
      )
      await confirmDeleteBtn.click()
      const deleteClauseResp = await deleteClauseRespPromise
      expect(deleteClauseResp.status()).toBe(200)
      expect((await deleteClauseResp.json()).code).toBe('OK')
      clauseDeleted = true
      const reloadAfterDeleteResp = await reloadAfterDeletePromise
      expect(reloadAfterDeleteResp.status()).toBe(200)
      await expect(page.locator('.el-table__row').filter({ hasText: 'CL_E2E_TMP_01' })).toHaveCount(0)
    } finally {
      if (createdClauseId && !clauseDeleted) {
        try {
          const adminAuth = await apiLogin(request, 'admin01', 'Admin@2026')
          await request.delete(`${BACKEND_URL}/api/v1/admin/clauses/${createdClauseId}`, {
            headers: { Authorization: `Bearer ${adminAuth.accessToken}` },
            timeout: 15000
          })
        } catch {
          undefined
        }
      }
    }
  })
})
