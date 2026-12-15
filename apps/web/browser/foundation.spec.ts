import { readFileSync } from 'node:fs'
import { expect, test } from '@playwright/test'

const credentials = process.env.SDU_BROWSER_CREDENTIAL_DIR!
const screenshotDir = process.env.SDU_BROWSER_SCREENSHOT_DIR!
const gateway = process.env.SDU_BROWSER_GATEWAY_URL!
const password = (role: string) => readFileSync(`${credentials}/SDU_${role}_SEED_PASSWORD`, 'utf8').trim()

async function login(page: import('@playwright/test').Page, user: string, role: string) {
  await page.getByRole('button', { name: 'Đăng nhập với SDU' }).click()
  await page.locator('#username').fill(user)
  await page.locator('#password').fill(password(role))
  await page.locator('#kc-login').click()
  await expect(page.getByRole('button', { name: 'Đăng xuất' })).toBeVisible()
}

test('real Keycloak login, role navigation, direct route denial, logout', async ({ page }) => {
  await page.goto('/student')
  await expect(page.getByRole('button', { name: 'Đăng nhập với SDU' })).toBeVisible()
  const tokenResponse = page.waitForResponse(response => response.url().endsWith('/protocol/openid-connect/token') && response.request().method() === 'POST')
  await login(page, 'sdu-test-student', 'STUDENT')
  const token = (await (await tokenResponse).json() as { access_token: string }).access_token
  const request = page.waitForRequest(request => request.url().endsWith('/api/v1/me'))
  const profile = await page.evaluate(async accessToken => {
    const { apiRequest } = await import('/src/transport.ts')
    return apiRequest<{ studentId: string }>('/api/v1/me', { token: accessToken })
  }, token)
  const sent = await request
  expect(Boolean(sent.headers()['authorization']?.startsWith('Bearer '))).toBe(true)
  expect(sent.headers()['x-correlation-id']).toMatch(/^[0-9a-f-]{36}$/)
  expect(profile.studentId).toMatch(/^[0-9a-f-]{36}$/)
  await expect(page.getByRole('button', { name: 'Sinh viên' }).first()).toBeVisible()
  await expect(page.getByRole('button', { name: 'Tài chính' })).toHaveCount(0)
  await page.screenshot({ path: `${screenshotDir}/t083-shell-desktop.png` })
  await page.evaluate(() => { history.pushState(null, '', '/finance'); dispatchEvent(new PopStateEvent('popstate')) })
  await expect(page.getByRole('heading', { name: 'Không có quyền truy cập', exact: true }).first()).toBeVisible()
  await page.screenshot({ path: `${screenshotDir}/t083-denied.png` })
  await page.getByRole('button', { name: 'Đăng xuất' }).click()
  await expect(page.getByRole('button', { name: 'Đăng nhập với SDU' })).toBeVisible()
})

test('expired session returns to login after refresh is refused', async ({ page }) => {
  await page.clock.install()
  await page.goto('/')
  await login(page, 'sdu-test-student', 'STUDENT')
  await page.route('**/protocol/openid-connect/token', route => route.fulfill({ status: 401, contentType: 'application/json', body: '{}' }))
  await page.clock.fastForward(3600_000)
  await expect(page.getByRole('button', { name: 'Đăng nhập với SDU' })).toBeVisible()
  await expect(page.getByRole('alert')).toContainText('hết hạn')
})

test('mobile keyboard access, Gateway CORS and real backend role check', async ({ page, request }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/')
  await page.screenshot({ path: `${screenshotDir}/t083-login-mobile.png` })
  const tokenResponse = page.waitForResponse(response => response.url().endsWith('/protocol/openid-connect/token') && response.request().method() === 'POST')
  await login(page, 'sdu-test-academic-admin', 'ACADEMIC_ADMIN')
  const token = (await (await tokenResponse).json() as { access_token: string }).access_token
  await page.keyboard.press('Tab')
  await expect(page.getByRole('button', { name: 'Học vụ' }).first()).toBeVisible()
  await page.screenshot({ path: `${screenshotDir}/t083-shell-mobile.png` })
  const cors = await request.fetch(`${gateway}/api/v1/me`, { method: 'OPTIONS', headers: { Origin: process.env.SDU_BROWSER_BASE_URL!, 'Access-Control-Request-Method': 'GET' }, ignoreHTTPSErrors: true })
  expect(cors.status()).toBe(200)
  expect(cors.headers()['access-control-allow-origin']).toBe(process.env.SDU_BROWSER_BASE_URL)
  const etag = await page.evaluate(async ({ accessToken, gatewayUrl }) => {
    const response = await fetch(`${gatewayUrl}/api/v1/admin/terms`, {
      method: 'POST', headers: { Authorization: `Bearer ${accessToken}`, 'Content-Type': 'application/json', 'X-Correlation-Id': crypto.randomUUID() },
      body: JSON.stringify({ code: `WEB-${crypto.randomUUID()}`, name: 'Kỳ kiểm thử trình duyệt', registrationOpenAt: '2027-01-01T00:00:00Z', registrationCloseAt: '2027-01-02T00:00:00Z', paymentDueAt: '2027-01-03T00:00:00Z' }),
    })
    return { status: response.status, etag: response.headers.get('ETag') }
  }, { accessToken: token, gatewayUrl: gateway })
  expect(etag.status).toBe(201)
  expect(etag.etag).toMatch(/^"[1-9][0-9]*"$/)
})
