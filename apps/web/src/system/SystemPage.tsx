import { useMemo, useRef, useState, type FormEvent } from 'react'
import { useAuth } from '../oidc'
import { ApiError, messageForError } from '../transport'
import { EmptyState, ErrorState, LoadingState } from '../states'
import { useLoad } from '../student/useLoad'
import { formatTime } from '../student/model'
import { createSystemApi } from './api'
import { mappingVersion, replayKey, uuidPattern, validExternalId, validReason, type IntegrationTask, type Mapping, type PendingReplay, type Target } from './model'
import './system.css'

function errorText(error: unknown): string { return error instanceof ApiError ? messageForError(error) : error instanceof Error ? error.message : 'Không thể hoàn tất yêu cầu.' }
const statuses = ['PENDING', 'PROCESSING', 'RETRYING', 'SUCCESS', 'FAILED', 'FAILED_NONRETRYABLE', 'SUPERSEDED']

export function SystemPage() {
  const { token } = useAuth()
  const api = useMemo(() => createSystemApi(token), [token])
  const [taskPage, setTaskPage] = useState(0)
  const [targetFilter, setTargetFilter] = useState('')
  const [statusFilter, setStatusFilter] = useState('')
  const [selectedId, setSelectedId] = useState('')
  const [mappingPage, setMappingPage] = useState(0)
  const [entityFilter, setEntityFilter] = useState('')
  const [mappingStatus, setMappingStatus] = useState('')
  const [deadPage, setDeadPage] = useState(0)
  const [mapping, setMapping] = useState<Mapping | null>(null)
  const [entityType, setEntityType] = useState<'STUDENT' | 'SECTION'>('STUDENT')
  const [internalId, setInternalId] = useState('')
  const [externalId, setExternalId] = useState('')
  const [mappingReason, setMappingReason] = useState('')
  const [replayReason, setReplayReason] = useState(() => {
    try { const saved = sessionStorage.getItem('sdu-integration-replay'); return saved ? (JSON.parse(saved) as PendingReplay).reason : '' }
    catch { return '' }
  })
  const [reconcileTarget, setReconcileTarget] = useState<Target>('MOODLE')
  const [resourceKey, setResourceKey] = useState('')
  const [reconcileReason, setReconcileReason] = useState('')
  const [busy, setBusy] = useState(false)
  const busyRef = useRef(false)
  const [notice, setNotice] = useState('')
  const [error, setError] = useState('')
  const [pending, setPending] = useState<PendingReplay | null>(() => {
    try { const saved = sessionStorage.getItem('sdu-integration-replay'); return saved ? JSON.parse(saved) as PendingReplay : null }
    catch { return null }
  })
  const tasks = useLoad(`system-tasks:${taskPage}:${targetFilter}:${statusFilter}`, () => api.tasks(taskPage, targetFilter, statusFilter))
  const detail = useLoad(`system-detail:${selectedId}`, () => selectedId ? api.task(selectedId) : Promise.resolve(null))
  const mappings = useLoad(`system-mappings:${mappingPage}:${entityFilter}:${mappingStatus}`, () => api.mappings(mappingPage, entityFilter, mappingStatus))
  const dead = useLoad(`system-dead:${deadPage}`, () => api.dead(deadPage))

  function refresh() { tasks.reload(); detail.reload(); mappings.reload(); dead.reload() }
  async function act(operation: () => Promise<unknown>, success: string, unknown?: string) {
    if (busyRef.current) return false
    busyRef.current = true; setBusy(true); setError(''); setNotice('')
    try { await operation(); setNotice(success); refresh(); return true }
    catch (failure) { setError(errorText(failure)); if (unknown) setNotice(unknown); refresh(); return false }
    finally { busyRef.current = false; setBusy(false) }
  }
  async function replay(event: FormEvent) {
    event.preventDefault()
    if (!detail.value) return
    try {
      const reason = validReason(replayReason)
      const operation = { taskId: detail.value.taskId, reason, key: replayKey(pending, detail.value.taskId, reason) }
      sessionStorage.setItem('sdu-integration-replay', JSON.stringify(operation)); setPending(operation)
      const confirmed = await act(() => api.replay(operation.taskId, operation.reason, operation.key),
        'Replay được chấp nhận (202). Đang đọc lại trạng thái đã lưu.',
        'Kết quả chưa chắc chắn. Kiểm tra trạng thái task hoặc gửi lại cùng mã yêu cầu.')
      if (confirmed) { sessionStorage.removeItem('sdu-integration-replay'); setPending(null) }
    } catch (failure) { setError(errorText(failure)) }
  }
  async function saveMapping(event: FormEvent) {
    event.preventDefault()
    try {
      if (!uuidPattern.test(internalId)) throw new Error('Internal ID phải là UUID hợp lệ.')
      const version = mapping ? mappingVersion(mapping) : undefined
      await act(() => api.mapping(entityType, internalId, validExternalId(externalId), validReason(mappingReason), version),
        'Mapping đã được lưu. Danh sách đang được đọc lại.')
    } catch (failure) { setError(errorText(failure)) }
  }
  async function reconcile(event: FormEvent) {
    event.preventDefault()
    try {
      if (!resourceKey.trim() || resourceKey.length > 500) throw new Error('Resource key không hợp lệ.')
      await act(() => api.reconcile(reconcileTarget, resourceKey, validReason(reconcileReason)),
        'Reconcile được lên lịch (202). Kiểm tra task và trạng thái persisted để xác nhận kết quả.',
        'Kết quả lên lịch chưa chắc chắn. Kiểm tra trạng thái trước khi gửi lại.')
    } catch (failure) { setError(errorText(failure)) }
  }
  function selectMapping(item: Mapping) {
    setMapping(item); setEntityType(item.entityType); setInternalId(item.internalId); setExternalId(String(item.externalId)); setMappingReason(''); setError('')
  }
  function newMapping() { setMapping(null); setInternalId(''); setExternalId(''); setMappingReason(''); setError('') }
  const task = detail.value
  return <div className="system-page">
    <p className="page-intro">Theo dõi task tích hợp và xử lý có kiểm soát. Trạng thái task được đọc từ Integration sau mỗi thao tác; retry tự động hiển thị qua bộ đếm.</p>
    {notice && <p role="status" className="notice">{notice}</p>}{error && <p role="alert" className="notice error">{error}</p>}
    <section className="work-panel"><div className="section-heading"><h2>Integration tasks</h2><button onClick={refresh}>Làm mới</button></div>
      <div className="form-grid"><label>Target<select value={targetFilter} onChange={event => { setTargetFilter(event.target.value); setTaskPage(0) }}><option value="">Tất cả</option><option>MOODLE</option><option>ACCOUNTING</option></select></label>
        <label>Trạng thái<select value={statusFilter} onChange={event => { setStatusFilter(event.target.value); setTaskPage(0) }}><option value="">Tất cả</option>{statuses.map(value => <option key={value}>{value}</option>)}</select></label></div>
      {tasks.loading && !tasks.value ? <LoadingState /> : tasks.error ? <ErrorState error={tasks.error} onRetry={tasks.reload} /> : !tasks.value?.items.length ? <EmptyState label="Không có task phù hợp." /> : <div className="system-list">{tasks.value.items.map(item => <button type="button" key={item.taskId} className={selectedId === item.taskId ? 'system-item selected' : 'system-item'} onClick={() => { setSelectedId(item.taskId); setReplayReason('') }}>
        <strong>{item.target} · {item.operation} · {item.status}</strong><span>{item.resourceKey}</span><small>{item.taskId} · {formatTime(item.updatedAt)}</small></button>)}</div>}
      <div className="pager"><button disabled={taskPage === 0} onClick={() => setTaskPage(taskPage - 1)}>Trước</button><span>Trang {taskPage + 1} / {Math.max(1, tasks.value?.totalPages ?? 1)} · {tasks.value?.totalElements ?? '—'} task</span><button disabled={!tasks.value || taskPage + 1 >= tasks.value.totalPages} onClick={() => setTaskPage(taskPage + 1)}>Sau</button></div>
    </section>
    {selectedId && <section className="work-panel"><div className="section-heading"><h2>Chi tiết task</h2><button onClick={detail.reload}>Đọc lại trạng thái</button></div>
      {detail.loading && !task ? <LoadingState /> : detail.error ? <ErrorState error={detail.error} onRetry={detail.reload} /> : task && <><dl className="detail-grid"><dt>ID</dt><dd>{task.taskId}</dd><dt>Event ID</dt><dd>{task.eventId}</dd><dt>Target / thao tác</dt><dd>{task.target} / {task.operation}</dd><dt>Resource key</dt><dd>{task.resourceKey}</dd><dt>Desired version</dt><dd>{task.desiredVersion}</dd><dt>Trạng thái đã lưu</dt><dd>{task.status}</dd><dt>Attempts / tổng / cycle</dt><dd>{task.attempts} / {task.totalAttempts} / {task.retryCycle}</dd><dt>Lỗi cuối</dt><dd>{task.lastErrorCode ?? '—'}</dd><dt>Remote reference</dt><dd>{task.remoteReference ?? '—'}</dd><dt>Cập nhật</dt><dd>{formatTime(task.updatedAt)}</dd></dl>
        {(task.status === 'FAILED' || task.status === 'FAILED_NONRETRYABLE' || pending?.taskId === task.taskId) && <form onSubmit={event => void replay(event)} className="system-form"><h3>Replay có lý do</h3><p>Chỉ dùng sau khi xác minh điều kiện sửa lỗi. Backend kiểm tra task hiện hành và từ chối replay cũ.</p><label>Lý do replay<input required maxLength={1000} value={replayReason} onChange={event => setReplayReason(event.target.value)} /></label><button disabled={busy} type="submit">{pending?.taskId === task.taskId && pending.reason === replayReason ? 'Gửi lại cùng mã replay' : 'Yêu cầu replay'}</button></form>}
      </>}
    </section>}
    <section className="work-panel"><h2>External mappings</h2><div className="form-grid"><label>Loại đối tượng<select value={entityFilter} onChange={event => { setEntityFilter(event.target.value); setMappingPage(0) }}><option value="">Tất cả</option><option>STUDENT</option><option>SECTION</option></select></label><label>Trạng thái<select value={mappingStatus} onChange={event => { setMappingStatus(event.target.value); setMappingPage(0) }}><option value="">Tất cả</option><option>VERIFIED</option><option>INVALID</option></select></label></div>
      {mappings.loading && !mappings.value ? <LoadingState /> : mappings.error ? <ErrorState error={mappings.error} onRetry={mappings.reload} /> : !mappings.value?.items.length ? <EmptyState label="Chưa có mapping phù hợp." /> : <div className="system-list">{mappings.value.items.map(item => <button type="button" key={item.mappingId} className="system-item" onClick={() => selectMapping(item)}><strong>{item.entityType} · {item.status} {item.immutable ? '· Đã đóng băng' : '· Có thể sửa'}</strong><span>{item.internalId} → {item.externalId}</span><small>Version {item.mappingVersion} · {item.targetInstanceId}</small></button>)}</div>}
      <div className="pager"><button disabled={mappingPage === 0} onClick={() => setMappingPage(mappingPage - 1)}>Trước</button><span>Trang {mappingPage + 1} / {Math.max(1, mappings.value?.totalPages ?? 1)}</span><button disabled={!mappings.value || mappingPage + 1 >= mappings.value.totalPages} onClick={() => setMappingPage(mappingPage + 1)}>Sau</button></div>
      <form onSubmit={event => void saveMapping(event)} className="system-form"><div className="section-heading"><h3>{mapping ? 'Sửa mapping đã chọn' : 'Tạo mapping'}</h3><button type="button" onClick={newMapping}>Mapping mới</button></div><div className="form-grid"><label>Entity type<select disabled={Boolean(mapping)} value={entityType} onChange={event => setEntityType(event.target.value as 'STUDENT' | 'SECTION')}><option>STUDENT</option><option>SECTION</option></select></label><label>Internal ID<input required disabled={Boolean(mapping)} value={internalId} onChange={event => setInternalId(event.target.value)} /></label><label>External ID<input required inputMode="numeric" value={externalId} onChange={event => setExternalId(event.target.value)} /></label><label>Lý do mapping<input required maxLength={1000} value={mappingReason} onChange={event => setMappingReason(event.target.value)} /></label></div>{mapping && <p>Version hiện tại: "{mapping.mappingVersion}" · {mapping.immutable ? 'Đã đóng băng' : 'If-Match sẽ được gửi'}</p>}<button type="submit" disabled={busy || Boolean(mapping?.immutable)}>Lưu mapping</button></form>
    </section>
    <section className="work-panel"><h2>Reconciliation</h2><p>202 xác nhận đã lên lịch, chưa xác nhận remote đã đồng bộ.</p><form onSubmit={event => void reconcile(event)} className="system-form"><div className="form-grid"><label>Target<select value={reconcileTarget} onChange={event => setReconcileTarget(event.target.value as Target)}><option>MOODLE</option><option>ACCOUNTING</option></select></label><label>Resource key<input required maxLength={500} value={resourceKey} onChange={event => setResourceKey(event.target.value)} /></label><label>Lý do reconcile<input required maxLength={1000} value={reconcileReason} onChange={event => setReconcileReason(event.target.value)} /></label></div><button disabled={busy} type="submit">Lên lịch reconcile</button></form></section>
    <section className="work-panel"><h2>Dead messages</h2><p>Chỉ hiển thị metadata; payload được bảo vệ.</p>{dead.loading && !dead.value ? <LoadingState /> : dead.error ? <ErrorState error={dead.error} onRetry={dead.reload} /> : !dead.value?.items.length ? <EmptyState label="Chưa có dead message." /> : <div className="system-list">{dead.value.items.map(item => <div className="system-item" key={item.deadMessageId}><strong>{item.status} · {item.errorCode}</strong><span>{item.sourceQueue} · {item.routingKey ?? '—'}</span><small>{item.deadMessageId} · Event {item.eventId ?? '—'} · {formatTime(item.receivedAt)}</small></div>)}</div>}<div className="pager"><button disabled={deadPage === 0} onClick={() => setDeadPage(deadPage - 1)}>Trước</button><span>Trang {deadPage + 1} / {Math.max(1, dead.value?.totalPages ?? 1)}</span><button disabled={!dead.value || deadPage + 1 >= dead.value.totalPages} onClick={() => setDeadPage(deadPage + 1)}>Sau</button></div></section>
    <p className="system-audit-note">Tra cứu audit giới hạn qua Integration Audit API và runbook vận hành với quyền SYSTEM_ADMIN.</p>
  </div>
}
