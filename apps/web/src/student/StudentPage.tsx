import { useMemo, useRef, useState } from 'react'
import { useAuth } from '../oidc'
import { ApiError } from '../transport'
import { EmptyState, ErrorState, LoadingState, PageState } from '../states'
import { createStudentApi, type StudentApi } from './api'
import { creditsByTerm, formatTime, formatVnd, invoiceLabel, registrationError, registrationLabel, resolveRegistrationKey, slotLabel, syncLabel, type Availability, type Invoice, type Page, type PendingRegistration, type Registration, type Section, type Student, type SyncStatus, type SyncView, type Term } from './model'
import { useLoad, type Remote } from './useLoad'
import './student.css'

type Tab = 'profile' | 'terms' | 'registrations' | 'invoices'
const tabs: { id: Tab; label: string }[] = [
  { id: 'profile', label: 'Hồ sơ' }, { id: 'terms', label: 'Kỳ và lớp' },
  { id: 'registrations', label: 'Đăng ký của tôi' }, { id: 'invoices', label: 'Hóa đơn của tôi' },
]
const tabFromPath = (path: string): Tab => tabs.find(tab => path === `/student/${tab.id}`)?.id ?? 'profile'

function RemoteView<T>({ remote, empty, children }: { remote: Remote<T>; empty?: (value: T) => boolean; children: (value: T) => React.ReactNode }) {
  if (remote.loading && !remote.value) return <LoadingState />
  if (remote.error) return <ErrorState error={remote.error} onRetry={remote.reload} />
  if (!remote.value) return <LoadingState />
  if (empty?.(remote.value)) return <EmptyState label="Hiện chưa có mục nào để hiển thị." />
  return <>{children(remote.value)}</>
}

function Badge({ value, kind = 'neutral' }: { value: string; kind?: 'good' | 'warn' | 'bad' | 'neutral' }) {
  return <span className={`badge badge-${kind}`}>{value}</span>
}
function Pager({ page, totalPages, onPage }: { page: number; totalPages: number; onPage: (page: number) => void }) {
  if (totalPages <= 1) return null
  return <div className="pager"><button disabled={page === 0} onClick={() => onPage(page - 1)}>Trang trước</button><span>Trang {page + 1}/{totalPages}</span><button disabled={page + 1 >= totalPages} onClick={() => onPage(page + 1)}>Trang sau</button></div>
}
function SyncState({ api, kind, id }: { api: StudentApi; kind: 'registration' | 'invoice'; id: string }) {
  const remote = useLoad(`${kind}:${id}`, signal => kind === 'registration' ? api.registrationSync(id, signal) : api.invoiceSync(id, signal))
  if (remote.loading && !remote.value) return <span className="muted">Đang lấy đồng bộ…</span>
  if (remote.error) {
    if (remote.error instanceof ApiError && (remote.error.status === 401 || remote.error.status === 403)) return <ErrorState error={remote.error} />
    if (remote.error instanceof ApiError && remote.error.status === 404) return <span className="sync-inline"><Badge value="Không tìm thấy trạng thái" kind="warn" /><button onClick={remote.reload}>Kiểm tra lại</button></span>
    const unknown: SyncStatus = 'UNKNOWN'
    return <span className="sync-inline"><Badge value={syncLabel(unknown)} kind="warn" /><button onClick={remote.reload}>Kiểm tra lại</button></span>
  }
  const view = remote.value as SyncView
  const kindColor = view.syncStatus === 'SUCCESS' ? 'good' : view.syncStatus === 'FAILED' || view.syncStatus === 'FAILED_NONRETRYABLE' ? 'bad' : 'warn'
  return <span className="sync-inline"><Badge value={syncLabel(view.syncStatus)} kind={kindColor} /><button onClick={remote.reload} aria-label="Làm mới trạng thái đồng bộ">↻</button>{view.lastErrorCode && <small>Mã lỗi: {view.lastErrorCode}</small>}</span>
}

function ProfilePanel({ profile }: { profile: Remote<Student> }) {
  return <RemoteView remote={profile}>{student => <div className="student-grid"><section className="card"><h2>Thông tin sinh viên</h2><dl className="detail-grid"><div><dt>Mã sinh viên</dt><dd>{student.studentCode}</dd></div><div><dt>Họ và tên</dt><dd>{student.fullName}</dd></div><div><dt>Email</dt><dd>{student.email}</dd></div><div><dt>Trạng thái hồ sơ</dt><dd><Badge value={student.status === 'ACTIVE' ? 'Đang hoạt động' : 'Chưa hoạt động'} kind={student.status === 'ACTIVE' ? 'good' : 'warn'} /></dd></div></dl></section><section className="card muted-card"><h2>Điều kiện đăng ký</h2><p>Trạng thái hồ sơ được hiển thị từ Student Service. Khi gửi đăng ký, Enrollment kiểm tra lại điều kiện, tín chỉ, ghế và lịch học tại thời điểm xử lý.</p><button onClick={profile.reload}>Làm mới hồ sơ</button></section></div>}</RemoteView>
}

function SectionCard({ section, api, student, registered, pending, setPending, onRegistered }: { section: Section; api: StudentApi; student: Student; registered: boolean; pending: PendingRegistration | null; setPending: (value: PendingRegistration | null) => void; onRegistered: () => void }) {
  const [expanded, setExpanded] = useState(false)
  const availability = useLoad(`availability:${section.sectionId}:${expanded}`, signal => expanded ? api.availability(section.sectionId, signal) : Promise.resolve(null as unknown as Availability))
  const storageKey = `sdu-registration:${student.studentId}`
  const [busy, setBusy] = useState(false)
  const [confirmed, setConfirmed] = useState(false)
  const busyRef = useRef(false)
  const [notice, setNotice] = useState<string | null>(null)
  const [error, setError] = useState<unknown>(null)
  const uncertain = pending?.sectionId === section.sectionId
  async function submit() {
    if (busyRef.current || confirmed || registered || (pending && pending.sectionId !== section.sectionId)) return
    busyRef.current = true
    const operation = { sectionId: section.sectionId, key: resolveRegistrationKey(pending, section.sectionId) }
    sessionStorage.setItem(storageKey, JSON.stringify(operation)); setPending(operation); setBusy(true); setError(null); setNotice(null)
    try {
      const result = await api.register(section.sectionId, operation.key)
      sessionStorage.removeItem(storageKey); setPending(null)
      setConfirmed(true)
      setNotice(`Đăng ký ${result.status === 'ACTIVE' ? 'đã được ghi nhận' : 'đã được xử lý'}. Đồng bộ Moodle được theo dõi riêng.`)
      onRegistered(); availability.reload()
    } catch (failure) {
      setError(failure)
      if (failure instanceof ApiError && registrationError(failure.code)) { sessionStorage.removeItem(storageKey); setPending(null) }
      else {
        setNotice('Chưa xác định được kết quả. Kiểm tra đăng ký hiện tại hoặc gửi lại cùng mã yêu cầu.')
        try {
          const current = await api.registrations(undefined, 0, 'ACTIVE')
          if (current.items.some(item => item.sectionId === section.sectionId)) {
            sessionStorage.removeItem(storageKey); setPending(null); setConfirmed(true); setNotice('Đăng ký đã được xác nhận từ danh sách hiện tại.')
          }
        } catch { /* retain the original key and unknown outcome */ }
        onRegistered()
      }
    } finally { busyRef.current = false; setBusy(false) }
  }
  return <article className="card section-card" data-section-id={section.sectionId}><div className="section-heading"><div><p className="eyebrow">{section.courseCode} · {section.sectionCode}</p><h3>{section.courseName}</h3></div><Badge value={`${section.credits} tín chỉ`} /></div><p className="muted">{section.scheduleSlots.map(slotLabel).join(' · ') || 'Chưa có lịch học'}</p><button className="secondary" onClick={() => setExpanded(value => !value)}>{expanded ? 'Ẩn thông tin' : 'Xem ghế và đăng ký'}</button>
    {expanded && <div className="section-detail"><RemoteView remote={availability}>{seat => <><p>Ghế quan sát: <strong>{seat.availableSeats}/{seat.capacity}</strong> · Trạng thái kỳ: <strong>{seat.registrationStatus}</strong></p><p className="hint">Số ghế này chỉ để tham khảo. Enrollment quyết định kết quả khi nhận yêu cầu.</p><div className="form-actions"><button disabled={busy || confirmed || registered || Boolean(pending && !uncertain)} onClick={() => void submit()}>{busy ? 'Đang gửi…' : confirmed || registered ? 'Đã đăng ký' : uncertain ? 'Gửi lại cùng yêu cầu' : 'Xác nhận đăng ký'}</button><button className="secondary" onClick={availability.reload}>Làm mới ghế</button></div></>}</RemoteView>
      {notice && <p role="status" className="notice info">{notice}</p>}{Boolean(error) && <ErrorState error={error} />}</div>}
  </article>
}

function TermsPanel({ api, profile, refresh, onRegistered }: { api: StudentApi; profile: Student; refresh: number; onRegistered: () => void }) {
  const [page, setPage] = useState(0)
  const terms = useLoad(`terms:${page}`, signal => api.terms(page, signal))
  const [selectedTerm, setSelectedTerm] = useState<string | null>(null)
  const [checkError, setCheckError] = useState<unknown>(null)
  const [pending, setPending] = useState<PendingRegistration | null>(() => {
    try { const item = sessionStorage.getItem(`sdu-registration:${profile.studentId}`); return item ? JSON.parse(item) as PendingRegistration : null } catch { return null }
  })
  const sections = useLoad(`sections:${selectedTerm ?? ''}`, signal => selectedTerm ? api.sections(selectedTerm, 0, signal) : Promise.resolve({ items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 } as Page<Section>))
  const active = useLoad(`terms-active:${refresh}`, signal => api.registrations(undefined, 0, 'ACTIVE', signal))
  return <div className="stack">{pending && <section className="notice info" role="status"><strong>Yêu cầu đăng ký cần kiểm tra</strong><p>Lớp {pending.sectionId}. Nếu kết quả trước chưa rõ, hãy chọn lại lớp và gửi bằng cùng mã yêu cầu.</p><button className="secondary" onClick={() => { setCheckError(null); void api.registrations(undefined, 0, 'ACTIVE').then(value => { if (value.items.some(item => item.sectionId === pending.sectionId)) { sessionStorage.removeItem(`sdu-registration:${profile.studentId}`); setPending(null); onRegistered() } }).catch(setCheckError) }}>Kiểm tra danh sách hiện tại</button>{Boolean(checkError) && <ErrorState error={checkError} />}</section>}<section className="card"><div className="card-heading"><div><h2>Kỳ học khả dụng</h2><p>Danh sách từ Catalog; trạng thái có thể đến sau quyết định của Enrollment.</p></div><button className="secondary" onClick={terms.reload}>Làm mới</button></div><RemoteView remote={terms} empty={value => value.items.length === 0}>{value => <><div className="term-list">{value.items.map(term => <button key={term.termId} data-term-id={term.termId} className={selectedTerm === term.termId ? 'term-item selected' : 'term-item'} onClick={() => setSelectedTerm(term.termId)}><strong>{term.name}</strong><small>{term.code} · {term.registrationStatus ?? 'Chưa mở'}</small><small>Mở {formatTime(term.registrationOpenAt)} · Đóng {formatTime(term.registrationCloseAt)}</small></button>)}</div><Pager page={page} totalPages={value.totalPages} onPage={setPage} /></>}</RemoteView></section>
    {selectedTerm && <section><div className="card-heading"><div><h2>Lớp đã xuất bản</h2><p>Chọn lớp để xem ghế từ Enrollment và xác nhận đăng ký.</p></div><button className="secondary" onClick={sections.reload}>Làm mới lớp</button></div><RemoteView remote={sections} empty={value => value.items.length === 0}>{value => <div className="section-grid">{value.items.map(section => <SectionCard key={section.sectionId} section={section} api={api} student={profile} registered={Boolean(active.value?.items.some(item => item.sectionId === section.sectionId))} pending={pending} setPending={setPending} onRegistered={onRegistered} />)}</div>}</RemoteView></section>}
  </div>
}

function RegistrationsPanel({ api, refresh }: { api: StudentApi; refresh: number }) {
  const [page, setPage] = useState(0)
  const registrations = useLoad(`registrations:${page}:${refresh}`, signal => api.registrations(undefined, page, undefined, signal))
  const active = useLoad(`active:${refresh}`, signal => api.registrations(undefined, 0, 'ACTIVE', signal))
  const terms = useLoad('registration-terms', signal => api.terms(0, signal))
  const [cancelBusy, setCancelBusy] = useState<string | null>(null)
  const [cancelError, setCancelError] = useState<unknown>(null)
  const [unknown, setUnknown] = useState<string | null>(null)
  async function cancel(id: string) {
    if (cancelBusy) return
    setCancelBusy(id); setCancelError(null); setUnknown(null)
    try { await api.cancel(id); registrations.reload(); active.reload() }
    catch (error) { setCancelError(error); if (!(error instanceof ApiError && error.status < 500)) setUnknown(id); registrations.reload(); active.reload() }
    finally { setCancelBusy(null) }
  }
  return <div className="stack"><section className="card"><div className="card-heading"><div><h2>Tổng quan đăng ký hiện tại</h2><p>Tín chỉ chỉ tính các đăng ký ACTIVE từ Enrollment, riêng cho từng kỳ.</p></div><button className="secondary" onClick={() => { registrations.reload(); active.reload() }}>Làm mới</button></div><RemoteView remote={active}>{value => <div className="term-summary">{creditsByTerm(value.items).length === 0 ? <p className="muted">Chưa có lớp đang đăng ký.</p> : creditsByTerm(value.items).map(row => <div className="summary" key={row.termId}><span>{terms.value?.items.find(term => term.termId === row.termId)?.name ?? row.termId}</span><strong>{row.credits} tín chỉ</strong><small>{row.count} lớp</small></div>)}</div>}</RemoteView></section>
    <section className="card"><h2>Đăng ký của tôi</h2><RemoteView remote={registrations} empty={value => value.items.length === 0}>{value => <><div className="table-wrap"><table><thead><tr><th scope="col">Môn/lớp</th><th scope="col">Tín chỉ</th><th scope="col">Trạng thái</th><th scope="col">Ngày đăng ký</th><th scope="col">Moodle</th><th scope="col">Thao tác</th></tr></thead><tbody>{value.items.map(item => <tr key={item.registrationId}><td><strong>{item.courseCode}</strong><small>{item.sectionId}</small></td><td>{item.credits}</td><td><Badge value={registrationLabel(item.status)} kind={item.status === 'ACTIVE' ? 'good' : 'neutral'} /></td><td>{formatTime(item.registeredAt)}</td><td><SyncState api={api} kind="registration" id={item.registrationId} /></td><td>{item.status === 'ACTIVE' && <button className="secondary danger" disabled={Boolean(cancelBusy)} onClick={() => void cancel(item.registrationId)}>{cancelBusy === item.registrationId ? 'Đang hủy…' : 'Hủy đăng ký'}</button>}</td></tr>)}</tbody></table></div><Pager page={page} totalPages={value.totalPages} onPage={setPage} /></>}</RemoteView>
      {unknown && <p role="status" className="notice info">Kết quả hủy chưa rõ. Danh sách đã được tải lại; nếu vẫn ACTIVE, bạn có thể thử hủy cùng đăng ký.</p>}{Boolean(cancelError) && <ErrorState error={cancelError} />}</section>
    <SchedulePanel api={api} active={active.value?.items ?? []} />
  </div>
}

function SchedulePanel({ api, active }: { api: StudentApi; active: Registration[] }) {
  const termIds = [...new Set(active.map(item => item.termId))].sort()
  const key = termIds.join(',')
  const sections = useLoad(`schedule:${key}`, async signal => {
    const all = await Promise.all(termIds.map(id => api.sections(id, 0, signal)))
    return all.flatMap(page => page.items)
  })
  return <section className="card"><h2>Lịch học hiện tại</h2>{active.length === 0 ? <p className="muted">Chưa có lớp đang đăng ký.</p> : <RemoteView remote={sections}>{items => <div className="schedule-list">{active.map(registration => { const section = items.find(item => item.sectionId === registration.sectionId); return <div key={registration.registrationId}><strong>{registration.courseCode}</strong><span>{section ? section.scheduleSlots.map(slotLabel).join(' · ') : 'Chưa có lịch từ Catalog'}</span></div> })}</div>}</RemoteView>}</section>
}

function InvoicesPanel({ api }: { api: StudentApi }) {
  const [page, setPage] = useState(0)
  const [expanded, setExpanded] = useState<string | null>(null)
  const invoices = useLoad(`invoices:${page}`, signal => api.invoices(undefined, page, signal))
  return <section className="card"><div className="card-heading"><div><h2>Hóa đơn của tôi</h2><p>Số tiền và trạng thái từ Billing. Đồng bộ Accounting được theo dõi riêng sau thanh toán.</p></div><button className="secondary" onClick={invoices.reload}>Làm mới</button></div><RemoteView remote={invoices} empty={value => value.items.length === 0}>{value => <><div className="invoice-list">{value.items.map(invoice => <InvoiceCard key={invoice.invoiceId} invoice={invoice} api={api} expanded={expanded === invoice.invoiceId} onToggle={() => setExpanded(expanded === invoice.invoiceId ? null : invoice.invoiceId)} />)}</div><Pager page={page} totalPages={value.totalPages} onPage={setPage} /></>}</RemoteView></section>
}
function InvoiceCard({ invoice, api, expanded, onToggle }: { invoice: Invoice; api: StudentApi; expanded: boolean; onToggle: () => void }) {
  return <article className="invoice-card"><div><p className="eyebrow">Hóa đơn {invoice.invoiceId}</p><h3>{formatVnd(invoice.amountVnd)}</h3><p className="muted">{invoice.totalCredits} tín chỉ · Hạn {formatTime(invoice.dueAt)}</p></div><div className="invoice-actions"><Badge value={invoiceLabel(invoice.status)} kind={invoice.status === 'PAID' ? 'good' : invoice.status === 'ISSUED' ? 'warn' : 'neutral'} /><button className="secondary" onClick={onToggle} aria-expanded={expanded}>{expanded ? 'Ẩn chi tiết' : 'Xem chi tiết'}</button></div>{expanded && <div className="invoice-detail"><dl className="detail-grid"><div><dt>Ngày phát hành</dt><dd>{formatTime(invoice.issuedAt)}</dd></div><div><dt>Ngày thanh toán</dt><dd>{formatTime(invoice.paidAt)}</dd></div><div><dt>Trạng thái Accounting</dt><dd><SyncState api={api} kind="invoice" id={invoice.invoiceId} /></dd></div></dl><div className="table-wrap"><table><thead><tr><th scope="col">Môn</th><th scope="col">Tín chỉ</th><th scope="col">Đơn giá</th><th scope="col">Thành tiền</th></tr></thead><tbody>{invoice.lines.map(line => <tr key={line.registrationId}><td>{line.courseCode}</td><td>{line.credits}</td><td>{formatVnd(line.unitPriceVnd)}</td><td>{formatVnd(line.lineAmountVnd)}</td></tr>)}</tbody></table></div></div>}</article>
}

export function StudentPage({ path, navigate }: { path: string; navigate: (path: string) => void }) {
  const { token } = useAuth()
  const api = useMemo(() => createStudentApi(token), [token])
  const profile = useLoad('profile', signal => api.profile(signal))
  const [refresh, setRefresh] = useState(0)
  const tab = tabFromPath(path)
  return <div className="student-page"><nav className="student-tabs" aria-label="Mục sinh viên">{tabs.map(item => <button key={item.id} className={tab === item.id ? 'active' : ''} onClick={() => navigate(`/student/${item.id}`)}>{item.label}</button>)}</nav>
    {tab === 'profile' && <ProfilePanel profile={profile} />}
    {tab === 'terms' && <RemoteView remote={profile}>{student => <TermsPanel api={api} profile={student} refresh={refresh} onRegistered={() => setRefresh(value => value + 1)} />}</RemoteView>}
    {tab === 'registrations' && <RegistrationsPanel api={api} refresh={refresh} />}
    {tab === 'invoices' && <InvoicesPanel api={api} />}
  </div>
}
