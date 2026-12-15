import { apiRequest } from '../transport'
import { createAcademicApi } from '../academic/api'
import { createFinanceApi } from '../finance/api'
import type { Role } from '../oidc'
import type { Page } from '../student/model'
import type { AlertPage, Dashboard, Rule, TermOption } from './model'

export function createAnalyticsApi(token: () => Promise<string | null>, roles: Role[]) {
  async function access(): Promise<string> { const value = await token(); if (!value) throw new Error('Phiên đăng nhập đã hết hạn.'); return value }
  const academic = createAcademicApi(token)
  const finance = createFinanceApi(token)
  return {
    terms: (page: number): Promise<Page<TermOption>> => roles.includes('FINANCE_ADMIN') || roles.includes('SYSTEM_ADMIN')
      ? finance.terms(page) : academic.terms(page),
    dashboard: async (termId: string) => apiRequest<Dashboard>(`/api/v1/dashboard?termId=${encodeURIComponent(termId)}`, { token: await access() }),
    alerts: async (termId: string, page: number, status?: string, rule?: Rule) => apiRequest<AlertPage>(`/api/v1/alerts?${new URLSearchParams({ termId, page: String(page), size: '20', ...(status ? { status } : {}), ...(rule ? { ruleCode: rule } : {}) })}`, { token: await access() }),
  }
}
