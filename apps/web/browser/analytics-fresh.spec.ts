import { readFileSync } from 'node:fs'
import { expect, test } from '@playwright/test'

const password = (role: string) => readFileSync(`${process.env.SDU_BROWSER_CREDENTIAL_DIR}/SDU_${role}_SEED_PASSWORD`, 'utf8').trim()
async function login(page: import('@playwright/test').Page, user: string, role: string) {
  await page.goto('/analytics')
  await page.getByRole('button', { name: 'Đăng nhập với SDU' }).click()
  await page.locator('#username').fill(user)
  await page.locator('#password').fill(password(role))
  await page.locator('#kc-login').click()
  await expect(page.getByRole('heading', { name: 'Chọn kỳ phân tích' })).toBeVisible()
}

test('AT-141 latest SUCCESS and resolved alert stay visible after stale failure', async ({ page }) => {
  const tokenResponse = page.waitForResponse(response => response.url().endsWith('/protocol/openid-connect/token') && response.request().method() === 'POST')
  await login(page, 'sdu-test-system-admin', 'SYSTEM_ADMIN')
  const token = (await (await tokenResponse).json() as { access_token: string }).access_token
  await page.getByLabel('Kỳ học').selectOption(process.env.SDU_BROWSER_ANALYTICS_TERM_ID!)
  await expect(page.getByText('FRESH', { exact: true })).toBeVisible()
  await expect(page.getByText(/Quan sát lúc:/)).toBeVisible()
  await expect(page.getByText('Task thành công')).toBeVisible()
  await expect(page.getByText('Task thất bại')).toBeVisible()
  await expect(page.locator('.metric-card')).toContainText('1')
  await page.getByLabel('Trạng thái').selectOption('RESOLVED')
  await expect(page.locator('.alert-card')).toHaveCount(1)
  await expect(page.locator('.alert-card')).toContainText('RESOLVED')
  await expect(page.locator('.alert-card')).toContainText('1 / 4')
  await expect(page.locator('.alert-card')).toContainText('INTEGRATION_FAILURE')
  const api = await page.evaluate(async ({ accessToken, gateway, termId }) => {
    const headers = { Authorization: `Bearer ${accessToken}` }
    const dashboard = await (await fetch(`${gateway}/api/v1/dashboard?termId=${termId}`, { headers })).json() as { integration?: { successfulTasks: number; failedTasks: number } }
    const alerts = await (await fetch(`${gateway}/api/v1/alerts?termId=${termId}&ruleCode=INTEGRATION_FAILURE&status=RESOLVED`, { headers })).json() as { items: Array<{ evidence: { statusVersion: number }; status: string }> }
    return { dashboard: dashboard.integration, alert: alerts.items[0] }
  }, { accessToken: token, gateway: process.env.SDU_BROWSER_GATEWAY_URL!, termId: process.env.SDU_BROWSER_ANALYTICS_TERM_ID! })
  expect(api.dashboard).toMatchObject({ successfulTasks: 1, failedTasks: 0 })
  expect(api.alert).toMatchObject({ status: 'RESOLVED', evidence: { statusVersion: 4 } })
  await page.screenshot({ path: `${process.env.SDU_BROWSER_SCREENSHOT_DIR}/t088-system-fresh.png` })
  await page.setViewportSize({ width: 390, height: 844 })
  await page.screenshot({ path: `${process.env.SDU_BROWSER_SCREENSHOT_DIR}/t088-system-mobile.png` })
})

test('Academic role sees only academic metrics and allowed rule', async ({ page }) => {
  await login(page, 'sdu-test-academic-admin', 'ACADEMIC_ADMIN')
  await page.getByLabel('Kỳ học').selectOption(process.env.SDU_BROWSER_ANALYTICS_TERM_ID!)
  await expect(page.getByRole('heading', { name: 'Học vụ' })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Tích hợp' })).toHaveCount(0)
  await expect(page.getByRole('heading', { name: 'Tài chính' })).toHaveCount(0)
  await expect(page.getByRole('option', { name: 'Đồng bộ thất bại' })).toHaveCount(0)
})

test('Finance role keeps unobserved term INCOMPLETE and does not turn omission into zero', async ({ page }) => {
  await login(page, 'sdu-test-finance-admin', 'FINANCE_ADMIN')
  await page.getByLabel('Kỳ học').selectOption(process.env.SDU_BROWSER_UNOBSERVED_TERM_ID!)
  await expect(page.getByText('INCOMPLETE', { exact: true })).toBeVisible()
  await expect(page.getByText(/Snapshot hoàn tất:/)).toContainText('Chưa')
  await expect(page.getByText('Chưa đủ dữ liệu tài chính cho kỳ này.')).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Tích hợp' })).toHaveCount(0)
})

test('Student cannot open Analytics route or read the Analytics API', async ({ page }) => {
  const tokenResponse = page.waitForResponse(response => response.url().endsWith('/protocol/openid-connect/token') && response.request().method() === 'POST')
  await page.goto('/analytics')
  await page.getByRole('button', { name: 'Đăng nhập với SDU' }).click()
  await page.locator('#username').fill('sdu-test-student')
  await page.locator('#password').fill(password('STUDENT'))
  await page.locator('#kc-login').click()
  await expect(page.getByRole('heading', { name: 'Không có quyền truy cập', exact: true }).first()).toBeVisible()
  const token = (await (await tokenResponse).json() as { access_token: string }).access_token
  const status = await page.evaluate(async ({ accessToken, gateway, termId }) =>
    (await fetch(`${gateway}/api/v1/dashboard?termId=${termId}`, { headers: { Authorization: `Bearer ${accessToken}` } })).status,
  { accessToken: token, gateway: process.env.SDU_BROWSER_GATEWAY_URL!, termId: process.env.SDU_BROWSER_ANALYTICS_TERM_ID! })
  expect(status).toBe(403)
})
