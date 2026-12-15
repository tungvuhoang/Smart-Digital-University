import type { Role } from './oidc'

export interface NavigationItem { path: string; label: string; roles: Role[] }
const items: NavigationItem[] = [
  { path: '/student', label: 'Sinh viên', roles: ['STUDENT'] },
  { path: '/academic', label: 'Học vụ', roles: ['ACADEMIC_ADMIN'] },
  { path: '/finance', label: 'Tài chính', roles: ['FINANCE_ADMIN'] },
  { path: '/system', label: 'Hệ thống', roles: ['SYSTEM_ADMIN'] },
  { path: '/analytics', label: 'Dashboard & cảnh báo', roles: ['ACADEMIC_ADMIN', 'FINANCE_ADMIN', 'SYSTEM_ADMIN'] },
]
export function navigationFor(roles: Role[]): NavigationItem[] { return items.filter(item => item.roles.some(role => roles.includes(role))) }
export function canVisit(path: string, roles: Role[]): boolean {
  if (path === '/') return true
  const route = items.find(item => path === item.path || path.startsWith(`${item.path}/`))
  return Boolean(route && route.roles.some(role => roles.includes(role)))
}
