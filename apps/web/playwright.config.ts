import { defineConfig } from '@playwright/test'

if (!process.env.SDU_BROWSER_BASE_URL || !process.env.SDU_BROWSER_GATEWAY_URL || !process.env.SDU_BROWSER_CREDENTIAL_DIR) {
  throw new Error('Browser gate requires real web, Gateway and credential fixture')
}
export default defineConfig({
  testDir: './browser',
  retries: 0,
  reporter: [['list'], ['junit', { outputFile: process.env.SDU_BROWSER_REPORT ?? 'browser-results.xml' }]],
  use: { baseURL: process.env.SDU_BROWSER_BASE_URL, ignoreHTTPSErrors: true,
    launchOptions: { args: ['--host-resolver-rules=MAP sdu-s1.test 127.0.0.1'] } },
})
