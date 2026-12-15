import type { Page } from '../student/model'

export type Target = 'MOODLE' | 'ACCOUNTING'
export type TaskStatus = 'PENDING' | 'PROCESSING' | 'RETRYING' | 'SUCCESS' | 'FAILED' | 'FAILED_NONRETRYABLE' | 'SUPERSEDED'
export interface IntegrationTask {
  taskId: string; eventId: string; target: Target; operation: string; resourceKey: string; desiredVersion: number
  status: TaskStatus; attempts: number; totalAttempts: number; retryCycle: number
  lastErrorCode: string | null; remoteReference: string | null; updatedAt: string
}
export interface Mapping { mappingId: string; targetInstanceId: string; entityType: 'STUDENT' | 'SECTION'; internalId: string
  externalId: number; mappingVersion: number; status: 'VERIFIED' | 'INVALID'; immutable: boolean; verifiedAt: string }
export interface DeadMessage { deadMessageId: string; eventId: string | null; sourceQueue: string; routingKey: string | null
  errorCode: string; status: 'OPEN' | 'RESOLVED'; receivedAt: string }
export type TaskPage = Page<IntegrationTask>
export type MappingPage = Page<Mapping>
export type DeadPage = Page<DeadMessage>
export interface PendingReplay { taskId: string; reason: string; key: string }
export function replayKey(pending: PendingReplay | null, taskId: string, reason: string): string {
  return pending?.taskId === taskId && pending.reason === reason ? pending.key : crypto.randomUUID()
}
export function validReason(raw: string): string {
  if (!raw.trim() || raw.length > 1000 || raw.includes('\0')) throw new Error('Lý do phải có nội dung và không quá 1000 ký tự.')
  return raw
}
export function validExternalId(raw: string): number {
  if (!/^[1-9][0-9]*$/.test(raw)) throw new Error('External ID phải là số nguyên dương.')
  const value = Number(raw)
  if (!Number.isSafeInteger(value)) throw new Error('External ID vượt giới hạn hợp đồng.')
  return value
}
export function mappingVersion(mapping: Pick<Mapping, 'mappingVersion' | 'immutable'>): string {
  if (mapping.immutable) throw new Error('Mapping đã đóng băng và không thể sửa.')
  return `"${mapping.mappingVersion}"`
}
export const uuidPattern = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/
