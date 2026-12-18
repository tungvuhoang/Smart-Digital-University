import { readFileSync } from 'node:fs'
import { expect, test } from '@playwright/test'

test('Academic manages draft resources and observes lifecycle through Gateway', async ({ page }) => {
  const password = readFileSync(`${process.env.SDU_BROWSER_CREDENTIAL_DIR}/SDU_ACADEMIC_ADMIN_SEED_PASSWORD`, 'utf8').trim()
  const termId = process.env.SDU_BROWSER_TERM_ID!
  await page.goto('/academic')
  await page.getByRole('button', { name: 'Đăng nhập với SDU' }).click()
  await page.locator('#username').fill('sdu-test-academic-admin')
  await page.locator('#password').fill(password)
  await page.locator('#kc-login').click()
  await expect(page.getByRole('heading', { name: 'Kỳ học', exact: true })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Môn học', exact: true })).toBeVisible()

  const code = `WEB-${crypto.randomUUID()}`
  await page.getByLabel('Mã môn').fill(code)
  await page.getByLabel('Tên môn').fill('Môn thử nghiệm học vụ')
  await page.getByLabel('Tín chỉ mặc định').fill('3')
  await page.getByRole('button', { name: 'Tạo môn', exact: true }).click()
  await expect(page.locator('[data-course-id]').filter({ hasText: code })).toBeVisible()
  await page.locator('[data-course-id]').filter({ hasText: code }).getByRole('button', { name: 'Sửa môn' }).click()
  await page.getByLabel('Tên môn').fill('Môn học đã sửa')
  await page.getByRole('button', { name: 'Lưu thay đổi môn' }).click()
  await expect(page.locator('[data-course-id]').filter({ hasText: code })).toContainText('Môn học đã sửa')

  await page.locator(`[data-term-id="${termId}"]`).getByRole('button').first().click()
  await expect(page.getByRole('heading', { name: /Quản lý/ })).toBeVisible()
  await page.getByLabel('Môn học').selectOption({ label: `${code} · Môn học đã sửa` })
  await page.getByLabel('Mã lớp').fill('WEB-S1')
  await page.getByRole('button', { name: 'Tạo lớp' }).click()
  const section = page.locator('[data-section-id]').filter({ hasText: 'WEB-S1' })
  await expect(section).toBeVisible()
  await section.getByRole('button', { name: 'Sửa lớp' }).click()
  await page.getByLabel('Thứ trong tuần').selectOption('2')

  const patchResponse = page.waitForResponse(response =>
    response.request().method() === 'PATCH' &&
    /\/api\/v1\/admin\/sections\/[^/]+$/.test(new URL(response.url()).pathname)
  )

  await page.getByRole('button', { name: 'Lưu thay đổi lớp' }).click()

  const updated = await patchResponse
  expect(updated.status()).toBe(200)
  expect(updated.request().postDataJSON()).not.toHaveProperty('termId')
  await expect(section).toContainText('Thứ 3')
  await section.getByRole('button', { name: 'Công bố lớp' }).click()
  await expect(section).toContainText('PUBLISHED')
  await page.getByRole('button', { name: 'Chuẩn bị kỳ' }).click()
  await expect(page.getByText('Đã nhận yêu cầu chuẩn bị.')).toBeVisible()
  await expect.poll(async () => {
    await page.getByRole('button', { name: 'Làm mới trạng thái' }).click()
    return await page.locator('[role="status"]').last().textContent()
  }, { timeout: 90_000 }).toContain('READY')
  await page.getByRole('button', { name: 'Mở đăng ký' }).click()
  await expect(page.getByText('Đã mở đăng ký.')).toBeVisible()
  await page.screenshot({ path: `${process.env.SDU_BROWSER_SCREENSHOT_DIR}/t085-academic-desktop.png` })
  await page.setViewportSize({ width: 390, height: 844 })
  await expect(page.getByRole('heading', { name: 'Kỳ học', exact: true })).toBeVisible()
  await page.screenshot({ path: `${process.env.SDU_BROWSER_SCREENSHOT_DIR}/t085-academic-mobile.png` })
})
