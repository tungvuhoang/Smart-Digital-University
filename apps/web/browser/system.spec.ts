import { readFileSync } from 'node:fs'
import { expect, test } from '@playwright/test'

test('System Admin sees persisted Integration task, metadata, audit and guarded actions', async ({ page }) => {
  test.setTimeout(150_000)
  const password = readFileSync(`${process.env.SDU_BROWSER_CREDENTIAL_DIR}/SDU_SYSTEM_ADMIN_SEED_PASSWORD`, 'utf8').trim()
  await page.goto('/system')
  const tokenResponse = page.waitForResponse(response => response.url().endsWith('/protocol/openid-connect/token') && response.request().method() === 'POST')
  await page.getByRole('button', { name: 'Đăng nhập với SDU' }).click()
  await page.locator('#username').fill('sdu-test-system-admin')
  await page.locator('#password').fill(password)
  await page.locator('#kc-login').click()
  await expect(page.getByRole('heading', { name: 'Integration tasks' })).toBeVisible()
  const token = (await (await tokenResponse).json() as { access_token: string }).access_token
  const taskId = process.env.SDU_BROWSER_INTEGRATION_TASK_ID!
  await expect(page.getByRole('button', { name: new RegExp(taskId.slice(0, 8)) })).toBeVisible()
  await page.getByRole('button', { name: new RegExp(taskId.slice(0, 8)) }).click()
  await expect(page.getByRole('heading', { name: 'Chi tiết task' })).toBeVisible()
  await expect(page.locator('.detail-grid')).toContainText(taskId)
  await expect(page.locator('.detail-grid')).toContainText('Attempts / tổng / cycle')
  await page.getByLabel('Target').last().selectOption(process.env.SDU_BROWSER_INTEGRATION_TARGET!)
  await page.getByLabel('Resource key').fill(process.env.SDU_BROWSER_INTEGRATION_RESOURCE_KEY!)
  await page.getByLabel('Lý do reconcile').fill('Verified browser reconciliation request')
  await page.getByRole('button', { name: 'Lên lịch reconcile' }).click()
  await expect(page.getByText(/Reconcile được lên lịch \(202\)/)).toBeVisible()
  const audit = await page.evaluate(async ({ accessToken, gateway }) => {
    const response = await fetch(`${gateway}/api/v1/integrations/audit?size=1`, { headers: { Authorization: `Bearer ${accessToken}` } })
    return { status: response.status, body: await response.json() }
  }, { accessToken: token, gateway: process.env.SDU_BROWSER_GATEWAY_URL! })
  expect(audit.status).toBe(200)
  expect(audit.body.items[0]).toBeDefined()
  expect(Object.keys(audit.body.items[0]).sort()).toEqual(['action', 'auditId', 'correlationId', 'createdAt', 'eventId', 'outcome', 'taskId'])
  await page.getByLabel('Trạng thái').first().selectOption('FAILED_NONRETRYABLE')
  await page.getByRole('button', { name: 'Làm mới' }).click()
  await page.screenshot({ path: `${process.env.SDU_BROWSER_SCREENSHOT_DIR}/t087-system-desktop.png` })
  await page.setViewportSize({ width: 390, height: 844 })
  await page.screenshot({ path: `${process.env.SDU_BROWSER_SCREENSHOT_DIR}/t087-system-mobile.png` })
})

test('Finance cannot open System Admin route or audit API', async ({ page }) => {
  const password = readFileSync(`${process.env.SDU_BROWSER_CREDENTIAL_DIR}/SDU_FINANCE_ADMIN_SEED_PASSWORD`, 'utf8').trim()
  await page.goto('/system')
  const tokenResponse = page.waitForResponse(response => response.url().endsWith('/protocol/openid-connect/token') && response.request().method() === 'POST')
  await page.getByRole('button', { name: 'Đăng nhập với SDU' }).click()
  await page.locator('#username').fill('sdu-test-finance-admin')
  await page.locator('#password').fill(password)
  await page.locator('#kc-login').click()
  await expect(page.getByRole('heading', { name: 'Không có quyền truy cập', exact: true }).first()).toBeVisible()
  const token = (await (await tokenResponse).json() as { access_token: string }).access_token
  const status = await page.evaluate(async ({ accessToken, gateway }) => (await fetch(`${gateway}/api/v1/integrations/audit`, { headers: { Authorization: `Bearer ${accessToken}` } })).status,
    { accessToken: token, gateway: process.env.SDU_BROWSER_GATEWAY_URL! })
  expect(status).toBe(403)
})
