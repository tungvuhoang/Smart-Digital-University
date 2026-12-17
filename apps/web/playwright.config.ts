import { basename, dirname, join } from 'node:path'
import { defineConfig } from '@playwright/test'

if (!process.env.SDU_BROWSER_BASE_URL || !process.env.SDU_BROWSER_GATEWAY_URL || !process.env.SDU_BROWSER_CREDENTIAL_DIR) {
  throw new Error('Browser gate requires real web, Gateway and credential fixture')
}
const report = process.env.SDU_BROWSER_REPORT ?? 'browser-results.xml'
const recordingRoot = process.env.SDU_BATCH_C_EVIDENCE
const recordDemo = process.env.SDU_BATCH_C_RECORD_DEMO === 'true'
if (recordDemo && (!recordingRoot || !process.env.SDU_BROWSER_REPORT)) {
  throw new Error('Demo recordings require a protected evidence directory and suite report')
}

export default defineConfig({
  testDir: './browser',
  ...(recordDemo && recordingRoot ? {
    outputDir: join(recordingRoot, 'recordings', basename(dirname(report)), basename(report, '.xml')),
  } : {}),
  retries: 0,
  reporter: [['list'], ['junit', { outputFile: report }]],
  use: { baseURL: process.env.SDU_BROWSER_BASE_URL, ignoreHTTPSErrors: true,
    video: recordDemo ? 'on' : 'off',
    launchOptions: { args: ['--host-resolver-rules=MAP sdu-s1.test 127.0.0.1'] } },
})
