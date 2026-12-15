import { apiRequest } from '../transport'
import type { Availability, Invoice, Page, Registration, RegistrationCreated, Section, Student, SyncView, Term } from './model'

export interface StudentApi {
  profile(signal?: AbortSignal): Promise<Student>
  terms(page?: number, signal?: AbortSignal): Promise<Page<Term>>
  sections(termId: string, page?: number, signal?: AbortSignal): Promise<Page<Section>>
  availability(sectionId: string, signal?: AbortSignal): Promise<Availability>
  registrations(termId?: string, page?: number, status?: 'ACTIVE' | 'CANCELLED', signal?: AbortSignal): Promise<Page<Registration>>
  register(sectionId: string, key: string): Promise<RegistrationCreated>
  cancel(registrationId: string): Promise<void>
  invoices(termId?: string, page?: number, signal?: AbortSignal): Promise<Page<Invoice>>
  registrationSync(registrationId: string, signal?: AbortSignal): Promise<SyncView>
  invoiceSync(invoiceId: string, signal?: AbortSignal): Promise<SyncView>
}

export function createStudentApi(token: () => Promise<string | null>): StudentApi {
  async function call<T>(path: string, options: { method?: 'GET' | 'POST' | 'DELETE'; body?: unknown; key?: string; signal?: AbortSignal } = {}): Promise<T> {
    const access = await token()
    if (!access) throw new Error('Phiên đăng nhập đã hết hạn.')
    return apiRequest<T>(path, { token: access, method: options.method, body: options.body, idempotencyKey: options.key, signal: options.signal })
  }
  const query = (pairs: Record<string, string | number | undefined>) => {
    const params = new URLSearchParams()
    for (const [name, value] of Object.entries(pairs)) if (value !== undefined && value !== '') params.set(name, String(value))
    return params.toString()
  }
  return {
    profile: signal => call('/api/v1/me', { signal }),
    terms: (page = 0, signal) => call(`/api/v1/terms?${query({ page, size: 100 })}`, { signal }),
    sections: (termId, page = 0, signal) => call(`/api/v1/sections?${query({ termId, page, size: 100 })}`, { signal }),
    availability: (sectionId, signal) => call(`/api/v1/sections/${encodeURIComponent(sectionId)}/availability`, { signal }),
    registrations: (termId, page = 0, status, signal) => call(`/api/v1/registrations/me?${query({ termId, status, page, size: 100 })}`, { signal }),
    register: (sectionId, key) => call('/api/v1/registrations', { method: 'POST', body: { sectionId }, key }),
    cancel: registrationId => call(`/api/v1/registrations/${encodeURIComponent(registrationId)}`, { method: 'DELETE' }),
    invoices: (termId, page = 0, signal) => call(`/api/v1/invoices/me?${query({ termId, page, size: 100 })}`, { signal }),
    registrationSync: (registrationId, signal) => call(`/api/v1/registrations/${encodeURIComponent(registrationId)}/sync-status`, { signal }),
    invoiceSync: (invoiceId, signal) => call(`/api/v1/invoices/${encodeURIComponent(invoiceId)}/sync-status`, { signal }),
  }
}
