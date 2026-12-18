import { useMemo, useState, type FormEvent } from 'react'
import { useAuth } from '../oidc'
import { ApiError, messageForError } from '../transport'
import { ErrorState, LoadingState, EmptyState } from '../states'
import { FormField } from '../forms'
import { useLoad } from '../student/useLoad'
import { formatTime, slotLabel } from '../student/model'
import { createAcademicApi } from './api'
import { canCloseTerm, canOpenTerm, type Course, type Section, type Term } from './model'
import './academic.css'

function failureText(error: unknown): string { return error instanceof ApiError ? messageForError(error) : error instanceof Error ? error.message : 'Không thể hoàn tất yêu cầu.' }
function DateField({ label, value, set }: { label: string; value: string; set: (value: string) => void }) {
  return <FormField label={label}>{(id, describedBy) => <input id={id} aria-describedby={describedBy} type="datetime-local" required step="1" value={value} onChange={event => set(event.target.value)} />}</FormField>
}
function utc(value: string): string { return new Date(value).toISOString().replace('.000Z', 'Z') }
function local(value: string): string {
  const date = new Date(value)
  return new Date(date.getTime() - date.getTimezoneOffset() * 60_000).toISOString().slice(0, 19)
}

export function AcademicPage() {
  const { token } = useAuth()
  const api = useMemo(() => createAcademicApi(token), [token])
  const [termPage, setTermPage] = useState(0)
  const [coursePage, setCoursePage] = useState(0)
  const [sectionPage, setSectionPage] = useState(0)
  const terms = useLoad(`academic-terms:${termPage}`, () => api.terms(termPage))
  const courses = useLoad(`academic-courses:${coursePage}`, () => api.courses(coursePage))
  const [selectedId, setSelectedId] = useState('')
  const selected = terms.value?.items.find(term => term.termId === selectedId)
  const sections = useLoad(`academic-sections:${selectedId}:${sectionPage}`, () => selectedId ? api.sections(selectedId, sectionPage) : Promise.resolve({ items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 }))
  const status = useLoad(`academic-status:${selectedId}`, () => selectedId ? api.status(selectedId) : Promise.resolve(null))
  const lifecycleTerm = selected ? { ...selected, registrationStatus: status.value?.registrationStatus ?? selected.registrationStatus } : null
  const [busy, setBusy] = useState(false)
  const [notice, setNotice] = useState('')
  const [error, setError] = useState('')
  const [editTerm, setEditTerm] = useState<Term | null>(null)
  const [editCourse, setEditCourse] = useState<Course | null>(null)
  const [editSection, setEditSection] = useState<Section | null>(null)
  const [termForm, setTermForm] = useState({ code: '', name: '', registrationOpenAt: '', registrationCloseAt: '', paymentDueAt: '' })
  const [courseForm, setCourseForm] = useState({ code: '', name: '', defaultCredits: 3 })
  const [sectionForm, setSectionForm] = useState({ courseId: '', sectionCode: '', credits: 3, capacity: 30, dayOfWeek: 1, startTime: '08:00:00', endTime: '10:00:00' })

  async function act(action: () => Promise<unknown>, message: string) {
    if (busy) return
    setBusy(true); setError(''); setNotice('')
    try {
      await action(); setNotice(message); terms.reload(); courses.reload(); sections.reload(); status.reload()
    } catch (failure) { setError(failureText(failure)) }
    finally { setBusy(false) }
  }
  function editTermValues(term: Term) {
    setEditTerm(term); setTermForm({ code: term.code, name: term.name, registrationOpenAt: local(term.registrationOpenAt), registrationCloseAt: local(term.registrationCloseAt), paymentDueAt: local(term.paymentDueAt) })
  }
  function editCourseValues(course: Course) { setEditCourse(course); setCourseForm({ code: course.code, name: course.name, defaultCredits: course.defaultCredits }) }
  function editSectionValues(section: Section) {
    const slot = section.scheduleSlots[0]
    setEditSection(section); setSectionForm({ courseId: section.courseId, sectionCode: section.sectionCode, credits: section.credits, capacity: section.capacity,
      dayOfWeek: slot?.dayOfWeek ?? 1, startTime: slot?.startTime ?? '08:00:00', endTime: slot?.endTime ?? '10:00:00' })
  }
  function submitTerm(event: FormEvent) {
    event.preventDefault()
    const body = { ...termForm, registrationOpenAt: utc(termForm.registrationOpenAt), registrationCloseAt: utc(termForm.registrationCloseAt), paymentDueAt: utc(termForm.paymentDueAt) }
    void act(async () => { const saved = editTerm ? await api.patchTerm(editTerm, { name: body.name, registrationOpenAt: body.registrationOpenAt, registrationCloseAt: body.registrationCloseAt, paymentDueAt: body.paymentDueAt }) : await api.createTerm(body); setSelectedId(saved.termId); setEditTerm(null) }, 'Kỳ đã được lưu.')
  }
  function submitCourse(event: FormEvent) {
    event.preventDefault()
    void act(async () => { await (editCourse ? api.patchCourse(editCourse, courseForm) : api.createCourse(courseForm)); setEditCourse(null) }, 'Môn học đã được lưu.')
  }
  function submitSection(event: FormEvent) {
    event.preventDefault()
    if (!selectedId) return
    const body = { courseId: sectionForm.courseId, sectionCode: sectionForm.sectionCode, credits: sectionForm.credits,
      capacity: sectionForm.capacity, scheduleSlots: [{ dayOfWeek: sectionForm.dayOfWeek, startTime: sectionForm.startTime, endTime: sectionForm.endTime }] }
    void act(async () => { await (editSection ? api.patchSection(editSection, body) : api.createSection({ termId: selectedId, ...body })); setEditSection(null) }, 'Lớp học đã được lưu.')
  }
  const formDisabled = busy
  return <div className="admin-grid">
    {notice && <p role="status" className="notice">{notice}</p>}{error && <p role="alert" className="notice error">{error}</p>}
    <section className="card"><h2>Kỳ học</h2>
      {terms.loading && !terms.value ? <LoadingState /> : terms.error ? <ErrorState error={terms.error} onRetry={terms.reload} /> : !terms.value?.items.length ? <EmptyState label="Chưa có kỳ học." /> : <div className="admin-list">{terms.value.items.map(term => <div key={term.termId} className="admin-row" data-term-id={term.termId}><button onClick={() => { setSelectedId(term.termId); setSectionPage(0) }}>{term.code} · {term.name}</button><span>{term.preparationStatus} / {term.registrationStatus ?? 'Chưa mở'}</span>{term.preparationStatus === 'DRAFT' && <button onClick={() => editTermValues(term)}>Sửa kỳ</button>}</div>)}</div>}
      <div className="pager"><button disabled={termPage === 0} onClick={() => setTermPage(termPage - 1)}>Trang trước</button><span>Trang {termPage + 1}</span><button disabled={!terms.value || termPage + 1 >= terms.value.totalPages} onClick={() => setTermPage(termPage + 1)}>Trang sau</button></div>
      <h3>{editTerm ? 'Sửa kỳ học' : 'Tạo kỳ học'}</h3><form onSubmit={submitTerm} className="admin-form"><FormField label="Mã kỳ">{id => <input id={id} required maxLength={50} disabled={Boolean(editTerm)} value={termForm.code} onChange={event => setTermForm({ ...termForm, code: event.target.value })} />}</FormField><FormField label="Tên kỳ">{id => <input id={id} required maxLength={200} value={termForm.name} onChange={event => setTermForm({ ...termForm, name: event.target.value })} />}</FormField>
        <DateField label="Mở đăng ký" value={termForm.registrationOpenAt} set={value => setTermForm({ ...termForm, registrationOpenAt: value })} /><DateField label="Đóng đăng ký" value={termForm.registrationCloseAt} set={value => setTermForm({ ...termForm, registrationCloseAt: value })} /><DateField label="Hạn thanh toán" value={termForm.paymentDueAt} set={value => setTermForm({ ...termForm, paymentDueAt: value })} />
        <button disabled={formDisabled} type="submit">{editTerm ? 'Lưu thay đổi kỳ' : 'Tạo kỳ'}</button>{editTerm && <button type="button" onClick={() => setEditTerm(null)}>Hủy sửa</button>}</form>
    </section>
    <section className="card"><h2>Môn học</h2>
      {courses.loading && !courses.value ? <LoadingState /> : courses.error ? <ErrorState error={courses.error} onRetry={courses.reload} /> : !courses.value?.items.length ? <EmptyState label="Chưa có môn học." /> : <div className="admin-list">{courses.value.items.map(course => <div key={course.courseId} className="admin-row" data-course-id={course.courseId}><span>{course.code} · {course.name} · {course.defaultCredits} tín chỉ</span><button onClick={() => editCourseValues(course)}>Sửa môn</button></div>)}</div>}
      <div className="pager"><button disabled={coursePage === 0} onClick={() => setCoursePage(coursePage - 1)}>Trang trước</button><span>Trang {coursePage + 1}</span><button disabled={!courses.value || coursePage + 1 >= courses.value.totalPages} onClick={() => setCoursePage(coursePage + 1)}>Trang sau</button></div>
      <h3>{editCourse ? 'Sửa môn học' : 'Tạo môn học'}</h3><form onSubmit={submitCourse} className="admin-form"><FormField label="Mã môn">{id => <input id={id} required maxLength={50} value={courseForm.code} onChange={event => setCourseForm({ ...courseForm, code: event.target.value })} />}</FormField><FormField label="Tên môn">{id => <input id={id} required maxLength={200} value={courseForm.name} onChange={event => setCourseForm({ ...courseForm, name: event.target.value })} />}</FormField><FormField label="Tín chỉ mặc định">{id => <input id={id} required type="number" min={1} max={6} value={courseForm.defaultCredits} onChange={event => setCourseForm({ ...courseForm, defaultCredits: Number(event.target.value) })} />}</FormField><button disabled={formDisabled} type="submit">{editCourse ? 'Lưu thay đổi môn' : 'Tạo môn'}</button>{editCourse && <button type="button" onClick={() => setEditCourse(null)}>Hủy sửa</button>}</form>
    </section>
    {selected && <section className="card admin-wide"><h2>Quản lý {selected.name}</h2><p>Thời gian: {formatTime(selected.registrationOpenAt)} – {formatTime(selected.registrationCloseAt)}. Hạn thanh toán: {formatTime(selected.paymentDueAt)}.</p>
      <div className="form-actions"><button disabled={busy || selected.preparationStatus !== 'DRAFT'} onClick={() => void act(() => api.prepare(selected.termId), 'Đã nhận yêu cầu chuẩn bị. Theo dõi trạng thái bên dưới.')}>Chuẩn bị kỳ</button><button disabled={busy || !lifecycleTerm || !canOpenTerm(lifecycleTerm, Date.now())} onClick={() => void act(() => api.open(selected.termId), 'Đã mở đăng ký.')}>Mở đăng ký</button><button disabled={busy || !lifecycleTerm || !canCloseTerm(lifecycleTerm, Date.now())} onClick={() => void act(() => api.close(selected.termId), 'Đã đóng đăng ký.')}>Đóng đăng ký</button><button onClick={() => { status.reload(); terms.reload() }}>Làm mới trạng thái</button></div>
      {status.loading && !status.value ? <LoadingState /> : status.error ? <ErrorState error={status.error} onRetry={status.reload} /> : status.value && <p role="status">Chuẩn bị: {status.value.preparationStatus}; đăng ký: {status.value.registrationStatus ?? 'Chưa sẵn sàng'}; lớp: {status.value.receivedSections}/{status.value.expectedSections}{status.value.lastErrorCode ? `; lỗi: ${status.value.lastErrorCode}` : ''}</p>}
      <h3>Lớp học</h3>{sections.loading && !sections.value ? <LoadingState /> : sections.error ? <ErrorState error={sections.error} onRetry={sections.reload} /> : !sections.value?.items.length ? <EmptyState label="Chưa có lớp học." /> : <div className="admin-list">{sections.value.items.map(section => <div key={section.sectionId} className="admin-row" data-section-id={section.sectionId}><span>{section.sectionCode} · {section.courseCode} · {section.credits} tín chỉ · {section.capacity} chỗ · {section.status}<small>{section.scheduleSlots.map(slotLabel).join(', ')}</small></span>{section.status === 'DRAFT' && <><button onClick={() => editSectionValues(section)}>Sửa lớp</button><button disabled={busy} onClick={() => void act(() => api.publish(section.sectionId), 'Lớp đã được công bố và không thể sửa.')}>Công bố lớp</button></>}</div>)}</div>}
      <div className="pager"><button disabled={sectionPage === 0} onClick={() => setSectionPage(sectionPage - 1)}>Trang trước</button><span>Trang {sectionPage + 1}</span><button disabled={!sections.value || sectionPage + 1 >= sections.value.totalPages} onClick={() => setSectionPage(sectionPage + 1)}>Trang sau</button></div>
      {selected.preparationStatus === 'DRAFT' && <><h3>{editSection ? 'Sửa lớp học' : 'Tạo lớp học'}</h3><form onSubmit={submitSection} className="admin-form"><FormField label="Môn học">{id => <select id={id} required value={sectionForm.courseId} onChange={event => setSectionForm({ ...sectionForm, courseId: event.target.value })}><option value="">Chọn môn</option>{courses.value?.items.map(course => <option key={course.courseId} value={course.courseId}>{course.code} · {course.name}</option>)}</select>}</FormField><FormField label="Mã lớp">{id => <input id={id} required maxLength={50} value={sectionForm.sectionCode} onChange={event => setSectionForm({ ...sectionForm, sectionCode: event.target.value })} />}</FormField><FormField label="Tín chỉ">{id => <input id={id} required type="number" min={1} max={6} value={sectionForm.credits} onChange={event => setSectionForm({ ...sectionForm, credits: Number(event.target.value) })} />}</FormField><FormField label="Sức chứa">{id => <input id={id} required type="number" min={1} max={1000} value={sectionForm.capacity} onChange={event => setSectionForm({ ...sectionForm, capacity: Number(event.target.value) })} />}</FormField><FormField label="Thứ trong tuần">{id => <select id={id} value={sectionForm.dayOfWeek} onChange={event => setSectionForm({ ...sectionForm, dayOfWeek: Number(event.target.value) })}>{[1,2,3,4,5,6,7].map(day => <option value={day} key={day}>{day}</option>)}</select>}</FormField><FormField label="Bắt đầu">{id => <input id={id} required type="time" step="1" value={sectionForm.startTime} onChange={event => setSectionForm({ ...sectionForm, startTime: event.target.value })} />}</FormField><FormField label="Kết thúc">{id => <input id={id} required type="time" step="1" value={sectionForm.endTime} onChange={event => setSectionForm({ ...sectionForm, endTime: event.target.value })} />}</FormField><button disabled={busy} type="submit">{editSection ? 'Lưu thay đổi lớp' : 'Tạo lớp'}</button>{editSection && <button type="button" onClick={() => setEditSection(null)}>Hủy sửa</button>}</form></>}
    </section>}
  </div>
}
