import { useEffect, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { AuthProvider, useAuth } from './oidc'
import { canVisit, navigationFor } from './navigation'
import { LoadingState, PageState } from './states'
import { StudentPage } from './student/StudentPage'
import { AcademicPage } from './academic/AcademicPage'
import { FinancePage } from './finance/FinancePage'
import { SystemPage } from './system/SystemPage'
import { AnalyticsPage } from './analytics/AnalyticsPage'
import './style.css'

function usePath(): [string, (path: string) => void] {
  const [path, setPath] = useState(location.pathname)
  useEffect(() => { const update = () => setPath(location.pathname); window.addEventListener('popstate', update); return () => window.removeEventListener('popstate', update) }, [])
  return [path, next => { history.pushState(null, '', next); setPath(next); window.scrollTo(0, 0) }]
}

function App() {
  const { ready, session, error, login, logout } = useAuth()
  const [path, navigate] = usePath()
  if (!ready) return <main className="auth-page"><LoadingState /></main>
  if (!session) return <main className="auth-page"><div className="auth-card"><span className="brand-mark">SDU</span><h1>Cổng thông tin đại học</h1><p>Đăng nhập bằng tài khoản SDU để tiếp tục.</p>{error && <p role="alert" className="notice error">{error}</p>}<button onClick={() => void login()}>Đăng nhập với SDU</button></div></main>

  const menu = navigationFor(session.roles)
  const roleNames: Record<string, string> = { STUDENT: 'Sinh viên', ACADEMIC_ADMIN: 'Quản trị học vụ', FINANCE_ADMIN: 'Quản trị tài chính', SYSTEM_ADMIN: 'Quản trị hệ thống' }
  const allowed = canVisit(path, session.roles)
  const selected = menu.find(item => path === item.path || path.startsWith(`${item.path}/`))
  const title = path === '/' ? 'Tổng quan' : selected?.label ?? 'Không có quyền truy cập'
  return <div className="app-shell">
    <a className="skip-link" href="#main">Bỏ qua điều hướng</a>
    <aside className="sidebar" aria-label="Điều hướng chính">
      <div className="brand"><span className="brand-mark">SDU</span><span><strong>SDU Portal</strong><small>Cổng quản trị đại học</small></span></div>
      <nav><button className={path === '/' ? 'nav-link active' : 'nav-link'} onClick={() => navigate('/')}>Tổng quan</button>
        {menu.map(item => <button key={item.path} className={selected?.path === item.path ? 'nav-link active' : 'nav-link'} onClick={() => navigate(item.path)}>{item.label}</button>)}
      </nav><div className="sidebar-foot">Hệ thống thông tin SDU</div>
    </aside>
    <div className="main-column"><header className="topbar"><span className="topbar-context">Cổng thông tin đại học</span><div className="topbar-actions"><span className="role-pill">{session.roles.map(role => roleNames[role]).join(' · ')}</span><button className="quiet-button" onClick={logout}>Đăng xuất</button></div></header>
      <main id="main" tabIndex={-1} className="page"><div className="page-heading"><p className="eyebrow">SDU / {title}</p><h1>{title}</h1></div>
        {!allowed ? <PageState title="Không có quyền truy cập">Tài khoản này không được phép mở trang đã chọn.</PageState> :
          path === '/' ? <section className="welcome-card"><p className="eyebrow">Chào mừng</p><h2>Không gian làm việc của bạn</h2><p>Chọn một mục trong điều hướng để bắt đầu.</p><div className="quick-links">{menu.map(item => <button key={item.path} onClick={() => navigate(item.path)}>{item.label}<span aria-hidden="true">→</span></button>)}</div></section> :
          selected?.path === '/student' ? <StudentPage path={path} navigate={navigate} /> :
          selected?.path === '/academic' ? <AcademicPage /> :
          selected?.path === '/finance' ? <FinancePage /> :
          selected?.path === '/system' ? <SystemPage /> :
          selected?.path === '/analytics' ? <AnalyticsPage /> :
          <PageState title="Trang chưa sẵn sàng">Chức năng cho vai trò này hiện chưa sẵn sàng.</PageState>}
      </main>
    </div>
  </div>
}

const root = document.getElementById('root')
if (!root) throw new Error('SDU root element is missing')
createRoot(root).render(<AuthProvider><App /></AuthProvider>)
