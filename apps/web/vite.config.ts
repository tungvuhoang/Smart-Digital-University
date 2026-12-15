import { readFileSync } from 'node:fs'
import { defineConfig } from 'vite'

const key = process.env.SDU_WEB_TLS_KEY
const cert = process.env.SDU_WEB_TLS_CERT
export default defineConfig({
  server: key && cert ? { https: { key: readFileSync(key), cert: readFileSync(cert) } } : {},
})
