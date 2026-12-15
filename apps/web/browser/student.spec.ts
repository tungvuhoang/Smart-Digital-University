import { readFileSync } from 'node:fs'
import { expect, test } from '@playwright/test'

test.describe.configure({ mode: 'serial' })
const credentials = process.env.SDU_BROWSER_CREDENTIAL_DIR!
const screenshotDir = process.env.SDU_BROWSER_SCREENSHOT_DIR!
const gateway = process.env.SDU_BROWSER_GATEWAY_URL!
const termId = process.env.SDU_BROWSER_TERM_ID!
const sections = process.env.SDU_BROWSER_SECTIONS!.split(',')
const paidInvoice = process.env.SDU_BROWSER_PAID_INVOICE_ID!
const priorRegistration = process.env.SDU_BROWSER_PRIOR_REGISTRATION_ID!
const password = (role: string) => readFileSync(`${credentials}/SDU_${role}_SEED_PASSWORD`, 'utf8').trim()

async function login(page: import('@playwright/test').Page, username: string, role: string) {
  await page.goto('/student/profile')
  const tokenResponse = page.waitForResponse(response => response.url().endsWith('/protocol/openid-connect/token') && response.request().method() === 'POST')
  await page.getByRole('button', { name: 'Đăng nhập với SDU' }).click()
  await page.locator('#username').fill(username)
  await page.locator('#password').fill(password(role))
  await page.locator('#kc-login').click()
  await expect(page.getByRole('heading', { name: 'Thông tin sinh viên' })).toBeVisible()
  return (await (await tokenResponse).json() as { access_token: string }).access_token
}

async function openSection(page: import('@playwright/test').Page, sectionId: string) {
  const card = page.locator(`[data-section-id="${sectionId}"]`)
  await expect(card).toBeVisible()
  await card.getByRole('button', { name: 'Xem ghế và đăng ký' }).click()
  await expect(card.getByText('Ghế quan sát:')).toBeVisible()
  return card
}

test('Student profile, registration, business errors, retry, cancellation, invoices and independent sync', async ({ page }) => {
  const token = await login(page, 'sdu-test-student', 'STUDENT')
  await expect(page.getByText('Đang hoạt động')).toBeVisible()
  await page.screenshot({ path: `${screenshotDir}/t084-profile-desktop.png` })
  await page.getByRole('button', { name: 'Kỳ và lớp' }).click()
  await page.locator(`[data-term-id="${termId}"]`).click()
  await page.screenshot({ path: `${screenshotDir}/t084-terms-desktop.png` })

  const primary = await openSection(page, sections[0])
  let posts = 0
  page.on('request', request => { if (request.method() === 'POST' && request.url().endsWith('/api/v1/registrations')) posts++ })
  const created = page.waitForResponse(response => response.url().endsWith('/api/v1/registrations') && response.request().method() === 'POST')
  await primary.getByRole('button', { name: 'Xác nhận đăng ký' }).evaluate(button => {
    button.dispatchEvent(new MouseEvent('click', { bubbles: true }))
    button.dispatchEvent(new MouseEvent('click', { bubbles: true }))
  })
  await expect(primary.getByRole('button', { name: 'Đã đăng ký' })).toBeVisible()
  expect(posts).toBe(1)
  expect((await (await created).json() as { externalSyncStatus: string }).externalSyncStatus).toBe('PENDING')

  const conflict = await openSection(page, sections[4])
  await conflict.getByRole('button', { name: 'Xác nhận đăng ký' }).click()
  await expect(conflict.getByText('Lịch học bị trùng.')).toBeVisible()

  for (const id of sections.slice(1, 4)) {
    const card = await openSection(page, id)
    await card.getByRole('button', { name: 'Xác nhận đăng ký' }).click()
    await expect(card.getByRole('button', { name: 'Đã đăng ký' })).toBeVisible()
  }
  const excess = await openSection(page, sections[5])
  await excess.getByRole('button', { name: 'Xác nhận đăng ký' }).click()
  await expect(excess.getByText('Vượt giới hạn tín chỉ.')).toBeVisible()

  await page.getByRole('button', { name: 'Đăng ký của tôi' }).click()
  await expect(page.getByText('24 tín chỉ')).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Lịch học hiện tại' })).toBeVisible()
  await page.screenshot({ path: `${screenshotDir}/t084-registrations-desktop.png` })
  const before = await page.evaluate(async ({ token, gatewayUrl }) => {
    const response = await fetch(`${gatewayUrl}/api/v1/registrations/me?status=ACTIVE&size=100`, { headers: { Authorization: `Bearer ${token}` } })
    return response.json() as Promise<{ items: { registrationId: string; sectionId: string }[] }>
  }, { token, gatewayUrl: gateway })
  const oldPrimary = before.items.find(item => item.sectionId === sections[0])?.registrationId
  expect(oldPrimary).toBeTruthy()
  const row = page.locator('tr').filter({ hasText: sections[0] }).first()
  await row.getByRole('button', { name: 'Hủy đăng ký' }).click()
  await expect(row.getByText('Đã hủy')).toBeVisible()

  await page.getByRole('button', { name: 'Kỳ và lớp' }).click()
  await page.locator(`[data-term-id="${termId}"]`).click()
  const retryCard = await openSection(page, sections[0])
  let firstKey = ''
  let secondKey = ''
  let intercepted = false
  await page.route('**/api/v1/registrations', async route => {
    if (route.request().method() !== 'POST') return route.continue()
    if (!intercepted) { intercepted = true; firstKey = route.request().headers()['idempotency-key']; return route.abort('timedout') }
    secondKey = route.request().headers()['idempotency-key']
    return route.continue()
  })
  await retryCard.getByRole('button', { name: 'Xác nhận đăng ký' }).click()
  await expect(retryCard.getByText('Chưa xác định được kết quả.')).toBeVisible()
  await retryCard.getByRole('button', { name: 'Gửi lại cùng yêu cầu' }).click()
  await expect(retryCard.getByRole('button', { name: 'Đã đăng ký' })).toBeVisible()
  expect(firstKey).toBeTruthy()
  expect(secondKey).toBe(firstKey)
  await page.unroute('**/api/v1/registrations')

  await expect.poll(async () => {
    const response = await page.request.get(`${gateway}/api/v1/registrations/${oldPrimary}/sync-status`, {
      headers: { Authorization: `Bearer ${token}` },
    })
    return response.ok() ? (await response.json() as { syncStatus: string }).syncStatus : `HTTP_${response.status()}`
  }, { timeout: 20_000 }).toBe('SUPERSEDED')

  await page.getByRole('button', { name: 'Đăng ký của tôi' }).click()
  await expect(page.getByText('24 tín chỉ')).toBeVisible()
  const activeRow = page.locator('tr').filter({ hasText: sections[0] }).filter({ hasText: 'Đang đăng ký' })
  await expect(activeRow).toBeVisible()
  await page.route('**/api/v1/registrations/*/sync-status', route => route.fulfill({ status: 503, contentType: 'application/json', body: JSON.stringify({ code: 'DEPENDENCY_UNAVAILABLE', message: 'Unavailable', traceId: crypto.randomUUID() }) }))
  await activeRow.getByRole('button', { name: 'Làm mới trạng thái đồng bộ' }).click()
  await expect(activeRow.getByText('Chưa xác định')).toBeVisible()
  await expect(activeRow.getByText('Đang đăng ký')).toBeVisible()
  await page.screenshot({ path: `${screenshotDir}/t084-sync-unknown.png` })
  await page.unroute('**/api/v1/registrations/*/sync-status')

  await page.getByRole('button', { name: 'Hóa đơn của tôi' }).click()
  const paid = page.locator('.invoice-card').filter({ hasText: paidInvoice })
  await expect(paid.getByText('Đã thanh toán')).toBeVisible()
  await paid.getByRole('button', { name: 'Xem chi tiết' }).click()
  await expect(paid.getByRole('table')).toBeVisible()
  await expect(page.getByRole('button', { name: /thanh toán/i })).toHaveCount(0)
  await page.screenshot({ path: `${screenshotDir}/t084-invoice-paid.png` })
  const draft = page.locator('.invoice-card').filter({ hasText: 'Bản nháp' })
  await expect(draft).toBeVisible({ timeout: 15_000 })
  await draft.getByRole('button', { name: 'Xem chi tiết' }).click()
  await expect(draft.getByText('Chưa áp dụng')).toBeVisible()
})

test('Student ownership, full section, empty invoices and forbidden payment API', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  const token = await login(page, 'sdu-test-student-002', 'STUDENT')
  await page.getByRole('button', { name: 'Hóa đơn của tôi' }).click()
  await expect(page.getByText('Hiện chưa có mục nào để hiển thị.')).toBeVisible()
  await page.screenshot({ path: `${screenshotDir}/t084-invoices-empty-mobile.png` })

  const outcomes = await page.evaluate(async ({ accessToken, gatewayUrl, invoiceId, registrationId }) => {
    const headers = { Authorization: `Bearer ${accessToken}`, 'Idempotency-Key': crypto.randomUUID(), 'Content-Type': 'application/json' }
    const payment = await fetch(`${gatewayUrl}/api/v1/invoices/${invoiceId}/simulate-payment`, { method: 'POST', headers, body: '{}' })
    const invoiceSync = await fetch(`${gatewayUrl}/api/v1/invoices/${invoiceId}/sync-status`, { headers })
    const registrationSync = await fetch(`${gatewayUrl}/api/v1/registrations/${registrationId}/sync-status`, { headers })
    return { payment: payment.status, invoiceSync: invoiceSync.status, registrationSync: registrationSync.status }
  }, { accessToken: token, gatewayUrl: gateway, invoiceId: paidInvoice, registrationId: priorRegistration })
  expect(outcomes).toEqual({ payment: 403, invoiceSync: 404, registrationSync: 404 })

  await page.getByRole('button', { name: 'Kỳ và lớp' }).click()
  await page.locator(`[data-term-id="${termId}"]`).click()
  const full = await openSection(page, sections[0])
  await full.getByRole('button', { name: 'Xác nhận đăng ký' }).click()
  await expect(full.getByText('Lớp đã hết chỗ.')).toBeVisible()
})
