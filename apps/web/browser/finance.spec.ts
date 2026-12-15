import { readFileSync } from 'node:fs'
import { expect, test } from '@playwright/test'

test('Finance reads policy ETag, finalizes, pays with original key and keeps PAID independent of Accounting', async ({ page }) => {
  test.setTimeout(150_000)
  const password = readFileSync(`${process.env.SDU_BROWSER_CREDENTIAL_DIR}/SDU_FINANCE_ADMIN_SEED_PASSWORD`, 'utf8').trim()
  const draft = process.env.SDU_BROWSER_DRAFT_TERM_ID!
  const closed = process.env.SDU_BROWSER_CLOSED_TERM_ID!
  await page.goto('/finance')
  const tokenResponse = page.waitForResponse(response => response.url().endsWith('/protocol/openid-connect/token') && response.request().method() === 'POST')
  await page.getByRole('button', { name: 'Đăng nhập với SDU' }).click()
  await page.locator('#username').fill('sdu-test-finance-admin')
  await page.locator('#password').fill(password)
  await page.locator('#kc-login').click()
  await expect(page.getByRole('heading', { name: 'Chọn kỳ học' })).toBeVisible()
  const token = (await (await tokenResponse).json() as { access_token: string }).access_token

  await page.getByLabel('Kỳ học').selectOption(draft)
  await expect(page.getByText('Chưa có fee policy cho kỳ này (404).')).toBeVisible()
  await page.getByLabel('Đơn giá mỗi tín chỉ (VND)').fill('480000')
  await page.getByRole('button', { name: 'Tạo fee policy' }).click()
  await expect(page.getByText(/DRAFT · 480/)).toBeVisible()
  await page.reload()
  await expect(page.getByRole('button', { name: 'Đăng nhập với SDU' })).toBeVisible()
  await page.getByRole('button', { name: 'Đăng nhập với SDU' }).click()
  await expect(page.getByRole('heading', { name: 'Chọn kỳ học' })).toBeVisible()
  await page.getByLabel('Kỳ học').selectOption(draft)
  await expect(page.getByText(/ETag hiện tại: "1"/)).toBeVisible()
  const browserEtag = await page.evaluate(async ({ accessToken, gateway, termId }) => {
    const response = await fetch(`${gateway}/api/v1/admin/terms/${termId}/fee-policy`, { headers: { Authorization: `Bearer ${accessToken}` } })
    return { status: response.status, etag: response.headers.get('ETag') }
  }, { accessToken: token, gateway: process.env.SDU_BROWSER_GATEWAY_URL!, termId: draft })
  expect(browserEtag).toEqual({ status: 200, etag: '"1"' })
  await page.getByLabel('Đơn giá mỗi tín chỉ (VND)').fill('490000')
  const update = page.waitForRequest(request => request.url().endsWith(`/api/v1/admin/terms/${draft}/fee-policy`) && request.method() === 'PUT')
  await page.getByRole('button', { name: 'Cập nhật fee policy' }).click()
  expect((await update).headers()['if-match']).toBe('"1"')
  await expect(page.getByText(/DRAFT · 490/)).toBeVisible()

  await page.getByLabel('Kỳ học').selectOption(closed)
  await expect(page.getByText(/FROZEN/)).toBeVisible()
  await expect(page.getByRole('button', { name: 'Cập nhật fee policy' })).toHaveCount(0)
  await page.getByRole('button', { name: 'Yêu cầu finalization' }).click()
  await expect(page.getByText('Đã nhận yêu cầu finalization;')).toBeVisible()
  await expect.poll(async () => { await page.getByRole('button', { name: 'Làm mới tiến độ' }).click(); return await page.locator('[role="status"]').last().textContent() }, { timeout: 90_000 }).toContain('SUCCESS')
  await page.getByRole('button', { name: 'Làm mới hóa đơn' }).click()
  const invoice = page.locator('.finance-invoice').filter({ hasText: 'Đã phát hành' })
  await expect(invoice).toBeVisible()
  const invoiceId = await invoice.getAttribute('data-invoice-id')
  expect(invoiceId).toBeTruthy()
  const sameInvoice = page.locator(`[data-invoice-id="${invoiceId}"]`)
  await expect(invoice).toContainText('1.350.000')
  await invoice.getByRole('button', { name: 'Xem chi tiết' }).click()
  await expect(invoice.getByRole('table')).toBeVisible()
  let firstKey = ''
  let secondKey = ''
  let intercepted = false
  await page.route('**/api/v1/invoices/*/simulate-payment', route => {
    if (!intercepted) { intercepted = true; firstKey = route.request().headers()['idempotency-key']; return route.abort('timedout') }
    secondKey = route.request().headers()['idempotency-key']; return route.continue()
  })
  await invoice.getByRole('button', { name: 'Xác nhận thanh toán mô phỏng' }).click()
  await expect(invoice.getByText('Kết quả chưa chắc chắn.')).toBeVisible()
  await invoice.getByRole('button', { name: 'Gửi lại cùng yêu cầu thanh toán' }).click()
  expect(firstKey).toBeTruthy(); expect(secondKey).toBe(firstKey)
  await expect(sameInvoice).toContainText('Đã thanh toán')
  await page.unroute('**/api/v1/invoices/*/simulate-payment')
  await page.route('**/api/v1/invoices/*/sync-status', route => route.fulfill({ status: 503, contentType: 'application/json', body: JSON.stringify({ code: 'DEPENDENCY_UNAVAILABLE', message: 'Unavailable', traceId: crypto.randomUUID() }) }))
  await sameInvoice.getByRole('button', { name: 'Xem Accounting sync' }).click()
  await expect(sameInvoice.getByText('Accounting sync: Chưa xác định')).toBeVisible()
  await expect(sameInvoice).toContainText('Đã thanh toán')
  await page.screenshot({ path: `${process.env.SDU_BROWSER_SCREENSHOT_DIR}/t086-finance-desktop.png` })
  await page.setViewportSize({ width: 390, height: 844 })
  await page.screenshot({ path: `${process.env.SDU_BROWSER_SCREENSHOT_DIR}/t086-finance-mobile.png` })
})
