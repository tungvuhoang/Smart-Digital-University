import { ApiError, apiRequest, apiResponse } from '../transport'
import type { FeePolicy, Finalization, Invoice, Page, PolicyRead, SyncView, TermOption } from './model'

export function createFinanceApi(token: () => Promise<string | null>) {
  async function access(): Promise<string> { const value = await token(); if (!value) throw new Error('Phiên đăng nhập đã hết hạn.'); return value }
  return {
    terms: async (page = 0) => apiRequest<Page<TermOption>>(`/api/v1/admin/term-options?page=${page}&size=100`, { token: await access() }),
    policy: async (termId: string): Promise<PolicyRead> => {
      try {
        const response = await apiResponse<FeePolicy>(`/api/v1/admin/terms/${termId}/fee-policy`, { token: await access() })
        return { policy: response.body, etag: response.headers.get('ETag') }
      } catch (error) {
        if (error instanceof ApiError && error.status === 404) return { policy: null, etag: null }
        throw error
      }
    },
    putPolicy: async (termId: string, price: number, etag: string | null) => apiRequest<FeePolicy>(
      `/api/v1/admin/terms/${termId}/fee-policy`, { token: await access(), method: 'PUT', body: { unitPriceVnd: price, currency: 'VND' }, ifMatch: etag ?? undefined }),
    finalize: async (termId: string) => apiRequest<unknown>(`/api/v1/admin/terms/${termId}/finalize-invoices`,
      { token: await access(), method: 'POST', body: {} }),
    finalization: async (termId: string) => apiRequest<Finalization>(`/api/v1/admin/terms/${termId}/finalization-status`, { token: await access() }),
    invoices: async (termId: string, page = 0, status?: string) => apiRequest<Page<Invoice>>(
      `/api/v1/admin/invoices?${new URLSearchParams({ termId, page: String(page), size: '100', ...(status ? { status } : {}) })}`, { token: await access() }),
    pay: async (invoiceId: string, key: string) => apiRequest<unknown>(`/api/v1/invoices/${invoiceId}/simulate-payment`,
      { token: await access(), method: 'POST', body: {}, idempotencyKey: key }),
    sync: async (invoiceId: string) => apiRequest<SyncView>(`/api/v1/invoices/${invoiceId}/sync-status`, { token: await access() }),
  }
}
