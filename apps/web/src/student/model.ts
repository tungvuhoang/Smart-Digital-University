import type { Role } from '../oidc'

export type RegistrationStatus = 'ACTIVE' | 'CANCELLED'
export type InvoiceStatus = 'DRAFT' | 'ISSUED' | 'PAID' | 'VOID'
export type SyncStatus = 'PENDING' | 'PROCESSING' | 'RETRYING' | 'SUCCESS' | 'FAILED' | 'FAILED_NONRETRYABLE' | 'SUPERSEDED' | 'NOT_APPLICABLE' | 'UNKNOWN'
export interface Page<T> { items: T[]; page: number; size: number; totalElements: number; totalPages: number }
export interface Student { studentId: string; studentCode: string; fullName: string; email: string; status: 'ACTIVE' | 'INACTIVE'; version: number }
export interface Term { termId: string; code: string; name: string; registrationOpenAt: string; registrationCloseAt: string; paymentDueAt: string; preparationStatus: string; registrationStatus: string | null; version: number }
export interface Slot { dayOfWeek: number; startTime: string; endTime: string }
export interface Section { sectionId: string; termId: string; courseId: string; sectionCode: string; courseCode: string; courseName: string; credits: number; capacity: number; status: string; scheduleSlots: Slot[]; version: number }
export interface Availability { sectionId: string; capacity: number; usedSeats: number; availableSeats: number; registrationStatus: string; asOf: string }
export interface Registration { registrationId: string; termId: string; sectionId: string; courseId: string; courseCode: string; credits: number; status: RegistrationStatus; version: number; enrollmentPairVersion: number; registeredAt: string; cancelledAt: string | null }
export interface RegistrationCreated { registrationId: string; sectionId: string; termId: string; status: 'ACTIVE'; credits: number; creditsInTerm: number; externalSyncStatus: 'PENDING' }
export interface InvoiceLine { registrationId: string; courseId: string; courseCode: string; sectionId: string; credits: number; unitPriceVnd: number; lineAmountVnd: number }
export interface Invoice { invoiceId: string; studentId: string; termId: string; status: InvoiceStatus; currency: 'VND'; totalCredits: number; amountVnd: number; dueAt: string | null; issuedAt: string | null; paidAt: string | null; version: number; lines: InvoiceLine[] }
export interface SyncView { resourceId: string; target: 'MOODLE' | 'ACCOUNTING'; resourceKey: string | null; desiredVersion: number | null; desiredState: string | null; syncStatus: Exclude<SyncStatus, 'UNKNOWN'>; updatedAt: string; lastErrorCode: string | null }
export interface PendingRegistration { sectionId: string; key: string }

export function activeCredits(items: Pick<Registration, 'status' | 'credits'>[]): number {
  return items.filter(item => item.status === 'ACTIVE').reduce((sum, item) => sum + item.credits, 0)
}
export function creditsByTerm(items: Pick<Registration, 'termId' | 'status' | 'credits'>[]): { termId: string; credits: number; count: number }[] {
  const totals = new Map<string, { termId: string; credits: number; count: number }>()
  for (const item of items) {
    if (item.status !== 'ACTIVE') continue
    const previous = totals.get(item.termId) ?? { termId: item.termId, credits: 0, count: 0 }
    totals.set(item.termId, { termId: item.termId, credits: previous.credits + item.credits, count: previous.count + 1 })
  }
  return [...totals.values()].sort((a, b) => a.termId.localeCompare(b.termId))
}
export function formatVnd(value: number): string { return `${new Intl.NumberFormat('vi-VN', { maximumFractionDigits: 0 }).format(value)} ₫` }
export function formatTime(value: string | null): string { return value ? new Intl.DateTimeFormat('vi-VN', { dateStyle: 'short', timeStyle: 'short', timeZone: 'Asia/Ho_Chi_Minh' }).format(new Date(value)) : '—' }
export function slotLabel(slot: Slot): string { return `Thứ ${slot.dayOfWeek + 1}, ${slot.startTime.slice(0, 5)}–${slot.endTime.slice(0, 5)}` }
export function invoiceCanPay(_status: InvoiceStatus, roles: Role[]): boolean { return roles.includes('FINANCE_ADMIN') && _status === 'ISSUED' }
export function syncLabel(status: SyncStatus): string {
  const labels: Record<SyncStatus, string> = { PENDING: 'Đang chờ', PROCESSING: 'Đang xử lý', RETRYING: 'Đang thử lại', SUCCESS: 'Đã đồng bộ', FAILED: 'Đồng bộ lỗi', FAILED_NONRETRYABLE: 'Lỗi cần xử lý thủ công', SUPERSEDED: 'Đã được thay thế', NOT_APPLICABLE: 'Chưa áp dụng', UNKNOWN: 'Chưa xác định' }
  return labels[status]
}
export function invoiceLabel(status: InvoiceStatus): string { return ({ DRAFT: 'Bản nháp', ISSUED: 'Đã phát hành', PAID: 'Đã thanh toán', VOID: 'Đã hủy' })[status] }
export function registrationLabel(status: RegistrationStatus): string { return status === 'ACTIVE' ? 'Đang đăng ký' : 'Đã hủy' }
export function registrationError(code: string): string | null {
  return ({ SUBJECT_DUPLICATE: 'Bạn đã đăng ký môn học này.', SECTION_FULL: 'Lớp đã hết chỗ.', ALREADY_ENROLLED: 'Bạn đã đăng ký môn hoặc lớp này.', CREDIT_LIMIT_EXCEEDED: 'Vượt giới hạn tín chỉ.', SCHEDULE_CONFLICT: 'Lịch học bị trùng.', STUDENT_INACTIVE: 'Hồ sơ chưa đủ điều kiện.', REGISTRATION_CLOSED: 'Đã hết hạn đăng ký.', REGISTRATION_NOT_OPEN: 'Chưa đến thời gian đăng ký.', SECTION_NOT_READY: 'Lớp chưa sẵn sàng.' } as Record<string, string>)[code] ?? null
}
export function resolveRegistrationKey(pending: PendingRegistration | null, sectionId: string): string {
  return pending?.sectionId === sectionId ? pending.key : crypto.randomUUID()
}
