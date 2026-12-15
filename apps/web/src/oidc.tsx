import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from 'react'

export type Role = 'STUDENT' | 'ACADEMIC_ADMIN' | 'FINANCE_ADMIN' | 'SYSTEM_ADMIN'
const knownRoles: Role[] = ['STUDENT', 'ACADEMIC_ADMIN', 'FINANCE_ADMIN', 'SYSTEM_ADMIN']
const clientId = 'sdu-web'
const transientKey = 'sdu-oidc-transaction'

export function decodeRoles(token: string): Role[] {
  try {
    const part = token.split('.')[1]
    const decoded = JSON.parse(atob(part.replace(/-/g, '+').replace(/_/g, '/'))) as { realm_access?: { roles?: unknown } }
    const roles = decoded.realm_access?.roles
    return Array.isArray(roles) ? knownRoles.filter(role => roles.includes(role)) : []
  } catch {
    return []
  }
}

function randomUrlSafe(bytes = 32): string {
  const data = crypto.getRandomValues(new Uint8Array(bytes))
  return btoa(String.fromCharCode(...data)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
}

export async function pkceChallenge(verifier: string): Promise<string> {
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier))
  return btoa(String.fromCharCode(...new Uint8Array(digest))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
}

export function authorizationUrl(issuer: string, redirectUri: string, challenge: string, state: string): string {
  const url = new URL(`${issuer}/protocol/openid-connect/auth`)
  url.search = new URLSearchParams({ client_id: clientId, redirect_uri: redirectUri, response_type: 'code', scope: 'openid', code_challenge: challenge, code_challenge_method: 'S256', state }).toString()
  return url.toString()
}

interface Tokens { access_token: string; refresh_token: string; id_token?: string; expires_in: number }
interface Session { accessToken: string; refreshToken: string; idToken?: string; expiresAt: number; roles: Role[] }
interface AuthValue { session: Session | null; ready: boolean; error: string | null; login: () => Promise<void>; logout: () => void; token: () => Promise<string | null> }
const AuthContext = createContext<AuthValue | null>(null)

function issuer(): string {
  const value = import.meta.env.VITE_OIDC_ISSUER as string | undefined
  if (!value || !value.startsWith('https://')) throw new Error('Cần cấu hình VITE_OIDC_ISSUER bằng HTTPS')
  return value.replace(/\/$/, '')
}

function callbackUri(): string { return `${location.origin}/auth/callback` }

async function exchange(params: URLSearchParams): Promise<Tokens> {
  const response = await fetch(`${issuer()}/protocol/openid-connect/token`, {
    method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' }, body: params,
  })
  if (!response.ok) throw new Error('Phiên đăng nhập không hợp lệ hoặc đã hết hạn.')
  const data = await response.json() as Tokens
  if (!data.access_token || !data.refresh_token || !Number.isFinite(data.expires_in)) throw new Error('Phản hồi phiên đăng nhập không hợp lệ.')
  return data
}

function toSession(tokens: Tokens): Session {
  return { accessToken: tokens.access_token, refreshToken: tokens.refresh_token, idToken: tokens.id_token,
    expiresAt: Date.now() + tokens.expires_in * 1000, roles: decodeRoles(tokens.access_token) }
}

export function AuthProvider({ children }: { children: ReactNode }) {
  const [session, setSession] = useState<Session | null>(null)
  const [ready, setReady] = useState(false)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    if (location.pathname !== '/auth/callback') { setReady(true); return }
    const query = new URLSearchParams(location.search)
    const saved = sessionStorage.getItem(transientKey)
    sessionStorage.removeItem(transientKey)
    const transaction = saved ? JSON.parse(saved) as { state: string; verifier: string; returnTo: string } : null
    if (!query.get('code') || !transaction || query.get('state') !== transaction.state) {
      setError('Không thể xác minh phiên đăng nhập. Vui lòng thử lại.')
      setReady(true)
      return
    }
    exchange(new URLSearchParams({ grant_type: 'authorization_code', client_id: clientId, code: query.get('code')!, code_verifier: transaction.verifier, redirect_uri: callbackUri() }))
      .then(tokens => { setSession(toSession(tokens)); history.replaceState(null, '', transaction.returnTo); dispatchEvent(new PopStateEvent('popstate')); setReady(true) })
      .catch(() => { setError('Không thể hoàn tất đăng nhập. Vui lòng thử lại.'); history.replaceState(null, '', '/'); dispatchEvent(new PopStateEvent('popstate')); setReady(true) })
  }, [])

  const login = useCallback(async () => {
    const verifier = randomUrlSafe(64)
    const state = randomUrlSafe()
    const returnTo = location.pathname === '/auth/callback' ? '/' : location.pathname + location.search
    sessionStorage.setItem(transientKey, JSON.stringify({ verifier, state, returnTo }))
    location.assign(authorizationUrl(issuer(), callbackUri(), await pkceChallenge(verifier), state))
  }, [])

  const logout = useCallback(() => {
    const idToken = session?.idToken
    setSession(null)
    sessionStorage.removeItem(transientKey)
    if (idToken) {
      const url = new URL(`${issuer()}/protocol/openid-connect/logout`)
      url.search = new URLSearchParams({ client_id: clientId, id_token_hint: idToken, post_logout_redirect_uri: location.origin }).toString()
      location.assign(url.toString())
    } else { location.assign('/') }
  }, [session])

  const token = useCallback(async (): Promise<string | null> => {
    if (!session) return null
    if (session.expiresAt - Date.now() > 30_000) return session.accessToken
    try {
      const tokens = await exchange(new URLSearchParams({ grant_type: 'refresh_token', client_id: clientId, refresh_token: session.refreshToken }))
      const next = toSession(tokens)
      setSession(next)
      return next.accessToken
    } catch { setSession(null); setError('Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.'); return null }
  }, [session])

  useEffect(() => {
    if (!session) return
    const delay = Math.max(1000, session.expiresAt - Date.now() - 30_000)
    const timer = window.setTimeout(() => { void token() }, delay)
    return () => clearTimeout(timer)
  }, [session, token])

  return <AuthContext.Provider value={{ session, ready, error, login, logout, token }}>{children}</AuthContext.Provider>
}

export function useAuth(): AuthValue {
  const value = useContext(AuthContext)
  if (!value) throw new Error('AuthProvider is missing')
  return value
}
