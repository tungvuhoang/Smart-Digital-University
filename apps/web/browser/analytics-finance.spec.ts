import { readFileSync } from 'node:fs'
import { expect, test } from '@playwright/test'

test('D-08 exact 25-credit aggregate stays a decimal string through Gateway and browser', async ({ page }) => {
  const password = readFileSync(`${process.env.SDU_BROWSER_CREDENTIAL_DIR}/SDU_FINANCE_ADMIN_SEED_PASSWORD`, 'utf8').trim()
  await page.goto('/analytics')
  const tokenResponse = page.waitForResponse(response => response.url().endsWith('/protocol/openid-connect/token') && response.request().method() === 'POST')
  await page.getByRole('button', { name: 'Đăng nhập với SDU' }).click()
  await page.locator('#username').fill('sdu-test-finance-admin')
  await page.locator('#password').fill(password)
  await page.locator('#kc-login').click()
  await page.getByLabel('Kỳ học').selectOption(process.env.SDU_BROWSER_ANALYTICS_TERM_ID!)
  await expect(page.getByText('9.382.499.223.688.525 ₫')).toBeVisible()
  const token = (await (await tokenResponse).json() as { access_token: string }).access_token
  const value = await page.evaluate(async ({ accessToken, gateway, termId }) => {
    const response = await fetch(`${gateway}/api/v1/dashboard?termId=${termId}`, { headers: { Authorization: `Bearer ${accessToken}` } })
    const data = await response.json() as { snapshotComplete: boolean; financial?: { issuedAmountVnd: unknown } }
    return { status: response.status, amount: data.financial?.issuedAmountVnd, snapshotComplete: data.snapshotComplete }
  }, { accessToken: token, gateway: process.env.SDU_BROWSER_GATEWAY_URL!, termId: process.env.SDU_BROWSER_ANALYTICS_TERM_ID! })
  expect(value.status).toBe(200)
  expect(value.amount).toBe('9382499223688525')
  await expect(page.getByText(/Snapshot hoàn tất:/)).toContainText(value.snapshotComplete ? 'Có' : 'Chưa')
  await expect(page.getByRole('heading', { name: 'Tích hợp' })).toHaveCount(0)
  await page.screenshot({ path: `${process.env.SDU_BROWSER_SCREENSHOT_DIR}/t088-finance-exact.png` })
})
