import type { Invoice, Page, SyncView } from '../student/model'
export type { Invoice, Page, SyncView }
export interface TermOption { termId: string; code: string; name: string }
export interface FeePolicy { feePolicyId: string; termId: string; unitPriceVnd: number; currency: 'VND'; status: 'DRAFT' | 'FROZEN'; version: number; frozenAt: string | null }
export interface PolicyRead { policy: FeePolicy | null; etag: string | null }
export interface Finalization { runId: string; termId: string; status: string; expectedRegistrationCount: number;
  loadedRegistrationCount: number; issuedInvoiceCount: number; voidInvoiceCount: number;
  lastErrorCode: string | null; completedAt: string | null }
export interface PendingPayment { invoiceId: string; key: string }
export function paymentKey(pending: PendingPayment | null, invoiceId: string): string {
  return pending?.invoiceId === invoiceId ? pending.key : crypto.randomUUID()
}
export function validPrice(raw: string): number {
  if (!/^[1-9][0-9]*$/.test(raw)) throw new Error('Đơn giá phải là số VND nguyên dương.')
  const value = Number(raw)
  if (!Number.isSafeInteger(value) || value > 375299968947541) throw new Error('Đơn giá vượt giới hạn hợp đồng.')
  return value
}
