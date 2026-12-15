import type { Role } from '../oidc'
import type { Page } from '../student/model'

export type Freshness = 'FRESH' | 'STALE' | 'INCOMPLETE'
export type Rule = 'LOW_CREDITS' | 'OVERDUE_PAYMENT' | 'INTEGRATION_FAILURE'
export interface AcademicMetrics { activeRegistrations: number; totalRegisteredCredits: number; lowCreditAlerts: number }
export interface FinancialMetrics { issuedInvoices: number; paidInvoices: number; issuedAmountVnd: string; paidAmountVnd: string; overdueInvoices: number }
export interface IntegrationMetrics { pendingTasks: number; successfulTasks: number; failedTasks: number }
export interface Dashboard { termId: string; asOf: string; freshnessStatus: Freshness; snapshotComplete: boolean;
  academic?: AcademicMetrics; financial?: FinancialMetrics; integration?: IntegrationMetrics }
export interface LowCreditsEvidence { studentId: string; termId: string; activeCredits: number; threshold: 12; closureId: string; cohortAsOf: string }
export interface OverdueEvidence { invoiceId: string; studentId: string; termId: string; amountVnd: number; currency: 'VND'; invoiceStatus: 'ISSUED'; dueAt: string; evaluatedAt: string }
export interface IntegrationEvidence { taskId: string; sourceAggregateId: string; target: 'MOODLE' | 'ACCOUNTING'; resourceKey: string;
  desiredVersion: number; statusVersion: number; syncStatus: 'FAILED' | 'FAILED_NONRETRYABLE'; lastErrorCode: string | null; updatedAt: string }
interface AlertBase { alertId: string; ruleVersion: number; studentId: string | null; termId: string | null;
  severity: 'WARNING' | 'CRITICAL'; status: 'OPEN' | 'RESOLVED'; detectedAt: string; resolvedAt: string | null }
export type Alert =
  | AlertBase & { ruleCode: 'LOW_CREDITS'; evidence: LowCreditsEvidence }
  | AlertBase & { ruleCode: 'OVERDUE_PAYMENT'; evidence: OverdueEvidence }
  | AlertBase & { ruleCode: 'INTEGRATION_FAILURE'; evidence: IntegrationEvidence }
export type AlertPage = Page<Alert>
export interface TermOption { termId: string; code: string; name: string }
export function formatAggregateVnd(value: string): string {
  if (!/^(0|[1-9][0-9]*)$/.test(value)) throw new Error('Tổng VND từ Analytics không hợp lệ.')
  return `${new Intl.NumberFormat('vi-VN', { maximumFractionDigits: 0 }).format(BigInt(value))} ₫`
}
export function visibleRule(role: Role): Rule | null {
  return ({ ACADEMIC_ADMIN: 'LOW_CREDITS', FINANCE_ADMIN: 'OVERDUE_PAYMENT', SYSTEM_ADMIN: 'INTEGRATION_FAILURE' } as Partial<Record<Role, Rule>>)[role] ?? null
}
export function visibleRules(roles: Role[]): Rule[] { return roles.map(visibleRule).filter((rule): rule is Rule => rule !== null) }
export function sectionForRole(dashboard: Partial<Dashboard>, role: Role): AcademicMetrics | FinancialMetrics | IntegrationMetrics | null {
  if (role === 'ACADEMIC_ADMIN') return dashboard.academic ?? null
  if (role === 'FINANCE_ADMIN') return dashboard.financial ?? null
  if (role === 'SYSTEM_ADMIN') return dashboard.integration ?? null
  return null
}
