import { readFileSync } from 'node:fs'
import { expect, test } from '@playwright/test'

test('unresolved recovery gap is shown as STALE without changing snapshotComplete', async ({ page }) => {
  const password = readFileSync(`${process.env.SDU_BROWSER_CREDENTIAL_DIR}/SDU_SYSTEM_ADMIN_SEED_PASSWORD`, 'utf8').trim()
  await page.goto('/analytics')
  await page.getByRole('button', { name: 'Đăng nhập với SDU' }).click()
  await page.locator('#username').fill('sdu-test-system-admin')
  await page.locator('#password').fill(password)
  await page.locator('#kc-login').click()
  await page.getByLabel('Kỳ học').selectOption(process.env.SDU_BROWSER_ANALYTICS_TERM_ID!)
  await expect(page.getByText('STALE', { exact: true })).toBeVisible()
  await expect(page.getByText(/Snapshot hoàn tất:/)).toContainText('Chưa')
  await expect(page.getByText(/Số liệu có thể đã cũ/)).toBeVisible()
  await page.screenshot({ path: `${process.env.SDU_BROWSER_SCREENSHOT_DIR}/t088-system-stale.png` })
})
