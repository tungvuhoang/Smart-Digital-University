import { useMemo, useRef, useState, type FormEvent } from 'react'
import { useAuth } from '../oidc'
import { ApiError, messageForError } from '../transport'
import { EmptyState, ErrorState, LoadingState } from '../states'
import { FormField } from '../forms'
import { useLoad } from '../student/useLoad'
import { formatTime, formatVnd, invoiceLabel, syncLabel } from '../student/model'
import { createFinanceApi } from './api'
import { paymentKey, validPrice, type Invoice, type PendingPayment } from './model'
import './finance.css'

function errorText(error: unknown): string { return error instanceof ApiError ? messageForError(error) : error instanceof Error ? error.message : 'Không thể hoàn tất yêu cầu.' }

function PaymentRow({ invoice, pay, reload }: { invoice: Invoice; pay: (id: string, key: string) => Promise<unknown>; reload: () => void }) {
  const [busy, setBusy] = useState(false)
  const [notice, setNotice] = useState('')
  const [error, setError] = useState('')
  const [expanded, setExpanded] = useState(false)
  const [syncShown, setSyncShown] = useState(false)
  const [syncRevision, setSyncRevision] = useState(0)
  const busyRef = useRef(false)
  const storageKey = `sdu-payment:${invoice.invoiceId}`
  const [pending, setPending] = useState<PendingPayment | null>(() => {
    try { const saved = sessionStorage.getItem(storageKey); if (!saved) return null; const value = JSON.parse(saved) as PendingPayment; return value.invoiceId === invoice.invoiceId && typeof value.key === 'string' ? value : null }
    catch { return null }
  })
  const { token } = useAuth()
  const api = useMemo(() => createFinanceApi(token), [token])
  const sync = useLoad(`finance-sync:${invoice.invoiceId}:${syncShown}:${syncRevision}`, () => syncShown ? api.sync(invoice.invoiceId) : Promise.resolve(null))
  async function submit() {
    if (busyRef.current || invoice.status !== 'ISSUED') return
    busyRef.current = true; setBusy(true); setError(''); setNotice('')
    const operation = { invoiceId: invoice.invoiceId, key: paymentKey(pending, invoice.invoiceId) }
    sessionStorage.setItem(storageKey, JSON.stringify(operation)); setPending(operation)
    try {
      await pay(invoice.invoiceId, operation.key)
      sessionStorage.removeItem(storageKey); setPending(null)
      setNotice('Thanh toán đã được ghi nhận. Trạng thái Accounting được theo dõi riêng.')
      reload()
    } catch (failure) {
      setError(errorText(failure))
      setNotice('Kết quả chưa chắc chắn. Làm mới hóa đơn hoặc gửi lại cùng mã yêu cầu.')
      reload()
    } finally { busyRef.current = false; setBusy(false) }
  }
  return <article className="finance-invoice" data-invoice-id={invoice.invoiceId}>
    <div className="finance-invoice-head"><div><strong>{invoice.invoiceId}</strong><span>{invoiceLabel(invoice.status)} · {invoice.totalCredits} tín chỉ</span></div><strong>{formatVnd(invoice.amountVnd)}</strong></div>
    <p>Hạn thanh toán: {formatTime(invoice.dueAt)} · Đã thanh toán: {formatTime(invoice.paidAt)}</p>
    <div className="form-actions"><button onClick={() => setExpanded(!expanded)}>{expanded ? 'Ẩn chi tiết' : 'Xem chi tiết'}</button>
      {invoice.status === 'ISSUED' && <button disabled={busy} onClick={() => void submit()}>{pending ? 'Gửi lại cùng yêu cầu thanh toán' : 'Xác nhận thanh toán mô phỏng'}</button>}
      {(invoice.status === 'ISSUED' || invoice.status === 'PAID') && <button onClick={() => { setSyncShown(true); setSyncRevision(value => value + 1) }}>Xem Accounting sync</button>}
    </div>
    {notice && <p role="status">{notice}</p>}{error && <p role="alert" className="notice error">{error}</p>}
    {expanded && <table><caption>Chi tiết hóa đơn</caption><thead><tr><th scope="col">Môn</th><th scope="col">Tín chỉ</th><th scope="col">Đơn giá</th><th scope="col">Thành tiền</th></tr></thead><tbody>{invoice.lines.map(line => <tr key={line.registrationId}><td>{line.courseCode}</td><td>{line.credits}</td><td>{formatVnd(line.unitPriceVnd)}</td><td>{formatVnd(line.lineAmountVnd)}</td></tr>)}</tbody></table>}
    {syncShown && (sync.loading && !sync.value ? <LoadingState /> : sync.error ? sync.error instanceof ApiError && (sync.error.status === 401 || sync.error.status === 403) ? <ErrorState error={sync.error} onRetry={sync.reload} /> : <p role="status">Accounting sync: {sync.error instanceof ApiError && sync.error.status === 404 ? 'Không tìm thấy trạng thái' : syncLabel('UNKNOWN')}</p> : sync.value && <p role="status">Accounting sync: {syncLabel(sync.value.syncStatus)}{sync.value.lastErrorCode ? ` · ${sync.value.lastErrorCode}` : ''}</p>)}
  </article>
}

export function FinancePage() {
  const { token } = useAuth()
  const api = useMemo(() => createFinanceApi(token), [token])
  const [termPage, setTermPage] = useState(0)
  const [termId, setTermId] = useState('')
  const [invoicePage, setInvoicePage] = useState(0)
  const [filter, setFilter] = useState('')
  const [price, setPrice] = useState('450000')
  const [busy, setBusy] = useState(false)
  const [notice, setNotice] = useState('')
  const [error, setError] = useState('')
  const terms = useLoad(`finance-terms:${termPage}`, () => api.terms(termPage))
  const policy = useLoad(`finance-policy:${termId}`, () => termId ? api.policy(termId) : Promise.resolve({ policy: null, etag: null }))
  const finalization = useLoad(`finance-finalization:${termId}`, async () => {
    if (!termId) return { run: null }
    try { return { run: await api.finalization(termId) } }
    catch (failure) { if (failure instanceof ApiError && failure.status === 404) return { run: null }; throw failure }
  })
  const invoices = useLoad(`finance-invoices:${termId}:${invoicePage}:${filter}`, () => termId ? api.invoices(termId, invoicePage, filter || undefined) : Promise.resolve({ items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 }))
  const selected = terms.value?.items.find(term => term.termId === termId)
  async function act(operation: () => Promise<unknown>, success: string) {
    if (busy) return
    setBusy(true); setError(''); setNotice('')
    try { await operation(); setNotice(success); policy.reload(); finalization.reload(); invoices.reload() }
    catch (failure) { setError(errorText(failure)) }
    finally { setBusy(false) }
  }
  function save(event: FormEvent) {
    event.preventDefault()
    if (!termId || policy.loading || !policy.value || policy.error) return
    if (policy.value.policy && !policy.value.etag) { setError('Không đọc được ETag của fee policy. Vui lòng tải lại.'); return }
    let amount: number
    try { amount = validPrice(price) } catch (failure) { setError(errorText(failure)); return }
    void act(() => api.putPolicy(termId, amount, policy.value!.etag), 'Fee policy đã được lưu từ Billing.')
  }
  return <div className="finance-grid">
    {notice && <p role="status" className="notice">{notice}</p>}{error && <p role="alert" className="notice error">{error}</p>}
    <section className="card"><h2>Chọn kỳ học</h2>{terms.loading && !terms.value ? <LoadingState /> : terms.error ? <ErrorState error={terms.error} onRetry={terms.reload} /> : !terms.value?.items.length ? <EmptyState label="Chưa có kỳ học." /> : <div className="form-field"><label htmlFor="finance-term">Kỳ học</label><select id="finance-term" value={termId} onChange={event => { setTermId(event.target.value); setInvoicePage(0) }}><option value="">Chọn kỳ</option>{terms.value.items.map(term => <option key={term.termId} value={term.termId}>{term.code} · {term.name}</option>)}</select></div>}
      <div className="pager"><button disabled={termPage === 0} onClick={() => setTermPage(termPage - 1)}>Trang trước</button><span>Trang {termPage + 1}</span><button disabled={!terms.value || termPage + 1 >= terms.value.totalPages} onClick={() => setTermPage(termPage + 1)}>Trang sau</button></div>
    </section>
    {termId && <><section className="card"><h2>Fee policy · {selected?.code ?? termId}</h2>
      {policy.loading && !policy.value ? <LoadingState /> : policy.error ? <ErrorState error={policy.error} onRetry={policy.reload} /> : <><p role="status">{policy.value?.policy ? `${policy.value.policy.status} · ${formatVnd(policy.value.policy.unitPriceVnd)} · phiên bản ${policy.value.policy.version}` : 'Chưa có fee policy cho kỳ này (404).'}</p><button onClick={policy.reload}>Tải lại fee policy</button>
        {policy.value?.policy?.status !== 'FROZEN' && <form onSubmit={save}><FormField label="Đơn giá mỗi tín chỉ (VND)">{id => <input id={id} required inputMode="numeric" pattern="[1-9][0-9]*" value={price} onChange={event => setPrice(event.target.value)} />}</FormField><button disabled={busy || policy.loading} type="submit">{policy.value?.policy ? 'Cập nhật fee policy' : 'Tạo fee policy'}</button></form>}
        {policy.value?.etag && <small>ETag hiện tại: {policy.value.etag}</small>}</>}
    </section>
    <section className="card"><h2>Phát hành hóa đơn</h2><p>Finalization chỉ chấp nhận kỳ đã CLOSED với snapshot xác minh. Billing quyết định kết quả.</p><div className="form-actions"><button disabled={busy} onClick={() => void act(() => api.finalize(termId), 'Đã nhận yêu cầu finalization; theo dõi trạng thái bên dưới.')}>Yêu cầu finalization</button><button onClick={finalization.reload}>Làm mới tiến độ</button></div>
      {finalization.loading && !finalization.value ? <LoadingState /> : finalization.error ? <ErrorState error={finalization.error} onRetry={finalization.reload} /> : finalization.value?.run ? <p role="status">Trạng thái: {finalization.value.run.status} · đã tải {finalization.value.run.loadedRegistrationCount}/{finalization.value.run.expectedRegistrationCount} đăng ký · phát hành {finalization.value.run.issuedInvoiceCount} · VOID {finalization.value.run.voidInvoiceCount}{finalization.value.run.lastErrorCode ? ` · lỗi: ${finalization.value.run.lastErrorCode}` : ''}</p> : <p>Chưa có lần finalization.</p>}
    </section>
    <section className="card finance-wide"><h2>Hóa đơn</h2><div className="form-actions"><label htmlFor="finance-status">Trạng thái</label><select id="finance-status" value={filter} onChange={event => { setFilter(event.target.value); setInvoicePage(0) }}><option value="">Tất cả</option>{['DRAFT','ISSUED','PAID','VOID'].map(status => <option key={status} value={status}>{invoiceLabel(status as Invoice['status'])}</option>)}</select><button onClick={invoices.reload}>Làm mới hóa đơn</button></div>
      {invoices.loading && !invoices.value ? <LoadingState /> : invoices.error ? <ErrorState error={invoices.error} onRetry={invoices.reload} /> : !invoices.value?.items.length ? <EmptyState label="Chưa có hóa đơn." /> : <div className="finance-list">{invoices.value.items.map(invoice => <PaymentRow key={invoice.invoiceId} invoice={invoice} pay={api.pay} reload={invoices.reload} />)}</div>}
      <div className="pager"><button disabled={invoicePage === 0} onClick={() => setInvoicePage(invoicePage - 1)}>Trang trước</button><span>Trang {invoicePage + 1}</span><button disabled={!invoices.value || invoicePage + 1 >= invoices.value.totalPages} onClick={() => setInvoicePage(invoicePage + 1)}>Trang sau</button></div>
    </section></>}
  </div>
}
