import { useMemo, useState } from 'react'
import { useAuth } from '../oidc'
import type { Role } from '../oidc'
import { EmptyState, ErrorState, LoadingState } from '../states'
import { useLoad } from '../student/useLoad'
import { formatTime, formatVnd } from '../student/model'
import { createAnalyticsApi } from './api'
import { formatAggregateVnd, visibleRules, type Alert, type Dashboard, type Rule } from './model'
import './analytics.css'

const ruleNames: Record<Rule, string> = { LOW_CREDITS: 'Thiếu tín chỉ', OVERDUE_PAYMENT: 'Thanh toán quá hạn', INTEGRATION_FAILURE: 'Đồng bộ thất bại' }
const freshnessNames = { FRESH: 'Dữ liệu hiện tại', STALE: 'Dữ liệu cần kiểm tra', INCOMPLETE: 'Dữ liệu chưa đầy đủ' }

function Metrics({ dashboard, roles }: { dashboard: Dashboard; roles: Role[] }) {
  return <div className="analytics-metrics">
    {roles.includes('ACADEMIC_ADMIN') && <section className="metric-card"><h3>Học vụ</h3>{dashboard.academic ? <dl><dt>Đăng ký đang hiệu lực</dt><dd>{dashboard.academic.activeRegistrations}</dd><dt>Tổng tín chỉ đã đăng ký</dt><dd>{dashboard.academic.totalRegisteredCredits}</dd><dt>Cảnh báo thiếu tín chỉ</dt><dd>{dashboard.academic.lowCreditAlerts}</dd></dl> : <p>Chưa đủ dữ liệu học vụ cho kỳ này.</p>}</section>}
    {roles.includes('FINANCE_ADMIN') && <section className="metric-card"><h3>Tài chính</h3>{dashboard.financial ? <dl><dt>Hóa đơn đã phát hành</dt><dd>{dashboard.financial.issuedInvoices}</dd><dt>Hóa đơn đã thanh toán</dt><dd>{dashboard.financial.paidInvoices}</dd><dt>Tổng đã phát hành</dt><dd>{formatAggregateVnd(dashboard.financial.issuedAmountVnd)}</dd><dt>Tổng đã thanh toán</dt><dd>{formatAggregateVnd(dashboard.financial.paidAmountVnd)}</dd><dt>Hóa đơn quá hạn</dt><dd>{dashboard.financial.overdueInvoices}</dd></dl> : <p>Chưa đủ dữ liệu tài chính cho kỳ này.</p>}</section>}
    {roles.includes('SYSTEM_ADMIN') && <section className="metric-card"><h3>Tích hợp</h3>{dashboard.integration ? <dl><dt>Task đang chờ</dt><dd>{dashboard.integration.pendingTasks}</dd><dt>Task thành công</dt><dd>{dashboard.integration.successfulTasks}</dd><dt>Task thất bại</dt><dd>{dashboard.integration.failedTasks}</dd></dl> : <p>Chưa đủ dữ liệu tích hợp cho kỳ này.</p>}</section>}
  </div>
}

function Evidence({ alert }: { alert: Alert }) {
  switch (alert.ruleCode) {
    case 'LOW_CREDITS': return <dl className="evidence"><dt>Sinh viên</dt><dd>{alert.evidence.studentId}</dd><dt>Tín chỉ / ngưỡng</dt><dd>{alert.evidence.activeCredits} / {alert.evidence.threshold}</dd><dt>Closure ID</dt><dd>{alert.evidence.closureId}</dd><dt>Cohort as of</dt><dd>{formatTime(alert.evidence.cohortAsOf)}</dd></dl>
    case 'OVERDUE_PAYMENT': return <dl className="evidence"><dt>Invoice ID</dt><dd>{alert.evidence.invoiceId}</dd><dt>Số tiền</dt><dd>{formatVnd(alert.evidence.amountVnd)}</dd><dt>Trạng thái hóa đơn</dt><dd>{alert.evidence.invoiceStatus}</dd><dt>Hạn thanh toán</dt><dd>{formatTime(alert.evidence.dueAt)}</dd><dt>Đánh giá lúc</dt><dd>{formatTime(alert.evidence.evaluatedAt)}</dd></dl>
    case 'INTEGRATION_FAILURE': return <dl className="evidence"><dt>Task ID</dt><dd>{alert.evidence.taskId}</dd><dt>Source aggregate</dt><dd>{alert.evidence.sourceAggregateId}</dd><dt>Target</dt><dd>{alert.evidence.target}</dd><dt>Resource key</dt><dd>{alert.evidence.resourceKey}</dd><dt>Desired / status version</dt><dd>{alert.evidence.desiredVersion} / {alert.evidence.statusVersion}</dd><dt>Sync status</dt><dd>{alert.evidence.syncStatus}</dd><dt>Lỗi cuối</dt><dd>{alert.evidence.lastErrorCode ?? '—'}</dd><dt>Cập nhật</dt><dd>{formatTime(alert.evidence.updatedAt)}</dd></dl>
  }
}

export function AnalyticsPage() {
  const { token, session } = useAuth()
  const roles = session?.roles ?? []
  const roleKey = roles.join(':')
  const api = useMemo(() => createAnalyticsApi(token, roles), [token, roleKey])
  const rules = visibleRules(roles)
  const [termPage, setTermPage] = useState(0)
  const [termId, setTermId] = useState('')
  const [alertPage, setAlertPage] = useState(0)
  const [status, setStatus] = useState('')
  const [rule, setRule] = useState<Rule | ''>('')
  const terms = useLoad(`analytics-terms:${termPage}:${roleKey}`, () => api.terms(termPage))
  const dashboard = useLoad(`analytics-dashboard:${termId}`, () => termId ? api.dashboard(termId) : Promise.resolve(null))
  const alertKey = `${termId}:${alertPage}:${status}:${rule}`
  const alerts = useLoad(`analytics-alerts:${alertKey}`, async () => ({ query: alertKey, data: termId ? await api.alerts(termId, alertPage, status, rule || undefined) : null }))
  const currentDashboard = dashboard.value?.termId === termId ? dashboard.value : null
  const currentAlerts = alerts.value?.query === alertKey ? alerts.value.data : null
  const selected = terms.value?.items.find(term => term.termId === termId)
  return <div className="analytics-page">
    <section className="work-panel"><h2>Chọn kỳ phân tích</h2>{terms.loading && !terms.value ? <LoadingState /> : terms.error ? <ErrorState error={terms.error} onRetry={terms.reload} /> : !terms.value?.items.length ? <EmptyState label="Chưa có kỳ học được phép xem." /> : <label className="analytics-term">Kỳ học<select value={termId} onChange={event => { setTermId(event.target.value); setAlertPage(0) }}><option value="">Chọn kỳ</option>{terms.value.items.map(term => <option key={term.termId} value={term.termId}>{term.code} · {term.name}</option>)}</select></label>}
      <div className="pager"><button disabled={termPage === 0} onClick={() => setTermPage(termPage - 1)}>Trang trước</button><span>Trang {termPage + 1}</span><button disabled={!terms.value || termPage + 1 >= terms.value.totalPages} onClick={() => setTermPage(termPage + 1)}>Trang sau</button></div>
    </section>
    {termId && <><section className="work-panel"><div className="section-heading"><h2>Dashboard · {selected?.code ?? termId}</h2><button onClick={dashboard.reload}>Làm mới</button></div>
      {dashboard.loading && !currentDashboard ? <LoadingState /> : dashboard.error ? <ErrorState error={dashboard.error} onRetry={dashboard.reload} /> : currentDashboard && <><div className={`freshness ${currentDashboard.freshnessStatus.toLowerCase()}`} role="status"><strong>{currentDashboard.freshnessStatus}</strong><span>{freshnessNames[currentDashboard.freshnessStatus]}</span></div><p>Quan sát lúc: {formatTime(currentDashboard.asOf)} · Snapshot hoàn tất: <strong>{currentDashboard.snapshotComplete ? 'Có' : 'Chưa'}</strong></p>
        {currentDashboard.freshnessStatus === 'STALE' && <p className="notice">Số liệu có thể đã cũ. Kiểm tra tình trạng xử lý và tải lại.</p>}{currentDashboard.freshnessStatus === 'INCOMPLETE' && <p className="notice">Chưa đủ bằng chứng để xác nhận số liệu cho kỳ này.</p>}
        <Metrics dashboard={currentDashboard} roles={roles} /></>}
    </section><section className="work-panel"><div className="section-heading"><h2>Cảnh báo</h2><button onClick={alerts.reload}>Làm mới</button></div><div className="form-grid"><label>Trạng thái<select value={status} onChange={event => { setStatus(event.target.value); setAlertPage(0) }}><option value="">Tất cả</option><option value="OPEN">OPEN</option><option value="RESOLVED">RESOLVED</option></select></label><label>Quy tắc<select value={rule} onChange={event => { setRule(event.target.value as Rule | ''); setAlertPage(0) }}><option value="">Tất cả được phép</option>{rules.map(value => <option key={value} value={value}>{ruleNames[value]}</option>)}</select></label></div>
      {alerts.loading && !currentAlerts ? <LoadingState /> : alerts.error ? <ErrorState error={alerts.error} onRetry={alerts.reload} /> : !currentAlerts?.items.length ? <EmptyState label="Không có cảnh báo phù hợp." /> : <div className="alert-list">{currentAlerts.items.filter(item => rules.includes(item.ruleCode)).map(item => <article className="alert-card" key={item.alertId}><div className="alert-head"><h3>{ruleNames[item.ruleCode]} · {item.severity}</h3><strong>{item.status}</strong></div><p>Phát hiện: {formatTime(item.detectedAt)} · Giải quyết: {formatTime(item.resolvedAt)}</p><p>Alert ID: {item.alertId} · {item.ruleCode} · Rule version: {item.ruleVersion}</p><Evidence alert={item} /></article>)}</div>}
      <div className="pager"><button disabled={alertPage === 0} onClick={() => setAlertPage(alertPage - 1)}>Trang trước</button><span>Trang {alertPage + 1} / {Math.max(1, currentAlerts?.totalPages ?? 1)} · {currentAlerts?.totalElements ?? '—'} cảnh báo</span><button disabled={!currentAlerts || alertPage + 1 >= currentAlerts.totalPages} onClick={() => setAlertPage(alertPage + 1)}>Trang sau</button></div>
    </section></>}
  </div>
}
