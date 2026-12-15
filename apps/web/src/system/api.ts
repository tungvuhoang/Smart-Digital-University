import { apiRequest } from '../transport'
import type { DeadPage, IntegrationTask, Mapping, MappingPage, Target, TaskPage } from './model'

export function createSystemApi(token: () => Promise<string | null>) {
  async function access(): Promise<string> { const value = await token(); if (!value) throw new Error('Phiên đăng nhập đã hết hạn.'); return value }
  return {
    tasks: async (page: number, target?: string, status?: string) => apiRequest<TaskPage>(`/api/v1/integrations/tasks?${new URLSearchParams({ page: String(page), size: '20', ...(target ? { target } : {}), ...(status ? { status } : {}) })}`, { token: await access() }),
    task: async (id: string) => apiRequest<IntegrationTask>(`/api/v1/integrations/tasks/${id}`, { token: await access() }),
    mappings: async (page: number, entityType?: string, status?: string) => apiRequest<MappingPage>(`/api/v1/integrations/mappings?${new URLSearchParams({ page: String(page), size: '20', ...(entityType ? { entityType } : {}), ...(status ? { status } : {}) })}`, { token: await access() }),
    dead: async (page: number) => apiRequest<DeadPage>(`/api/v1/integrations/dead-messages?page=${page}&size=20`, { token: await access() }),
    replay: async (id: string, reason: string, key: string) => apiRequest<IntegrationTask>(`/api/v1/integrations/tasks/${id}/replay`, { token: await access(), method: 'POST', body: { reason }, idempotencyKey: key }),
    mapping: async (entityType: string, internalId: string, externalId: number, reason: string, etag?: string) => apiRequest<Mapping>(`/api/v1/integrations/mappings/${entityType}/${internalId}`, { token: await access(), method: 'PUT', body: { externalId, reason }, ifMatch: etag }),
    reconcile: async (target: Target, resourceKey: string, reason: string) => apiRequest<{ target: Target; accepted: boolean; scheduledAt: string }>('/api/v1/integrations/reconcile', { token: await access(), method: 'POST', body: { target, resourceKey, reason } }),
  }
}
