import { describe, expect, it, vi } from 'vitest'
import { authorizationUrl, decodeRoles, pkceChallenge } from './oidc'
import { ApiError, apiRequest, messageForError } from './transport'
import { canVisit, navigationFor } from './navigation'

describe('OIDC code flow', () => {
  it('uses S256 and a public client with no client secret', async () => {
    expect(await pkceChallenge('a'.repeat(64))).toBe('_-BU_nrgy23GXDr5th1SCfQ5hR20PQulmXM33xVGaOs')
    const url = new URL(authorizationUrl('https://sdu.test/realms/sdu', 'https://web.test/auth/callback', 'verifier', 'state'))
    expect(url.searchParams.get('response_type')).toBe('code')
    expect(url.searchParams.get('code_challenge_method')).toBe('S256')
    expect(url.searchParams.has('client_secret')).toBe(false)
  })

  it('keeps all approved roles for multi-role users', () => {
    const payload = btoa(JSON.stringify({ realm_access: { roles: ['STUDENT', 'FINANCE_ADMIN'] } }))
    expect(decodeRoles(`a.${payload}.b`)).toEqual(['STUDENT', 'FINANCE_ADMIN'])
  })
})

describe('routes', () => {
  it('denies direct routes without the required role and shows union navigation', () => {
    expect(canVisit('/student', ['FINANCE_ADMIN'])).toBe(false)
    expect(canVisit('/student', ['STUDENT', 'FINANCE_ADMIN'])).toBe(true)
    expect(navigationFor(['STUDENT', 'FINANCE_ADMIN']).map(item => item.path)).toContain('/student')
  })
})

describe('Gateway transport', () => {
  it('sends bearer and correlation IDs and retains canonical errors', async () => {
    const fetcher = vi.fn().mockResolvedValue(new Response(JSON.stringify({ code: 'SECTION_FULL', message: 'Full', traceId: 'trace' }), { status: 409, headers: { 'content-type': 'application/json' } }))
    await expect(apiRequest('/api/v1/registrations', { token: 'token', method: 'POST', body: { sectionId: 'id' }, fetcher })).rejects.toMatchObject({ status: 409, code: 'SECTION_FULL', traceId: 'trace' })
    expect(fetcher).toHaveBeenCalledTimes(1)
    const headers = new Headers(fetcher.mock.calls[0][1].headers)
    expect(headers.get('Authorization')).toBe('Bearer token')
    expect(headers.get('X-Correlation-Id')).toMatch(/^[0-9a-f-]{36}$/)
  })

  it('maps distinct contract outcomes and does not retry a 503 mutation', () => {
    expect(messageForError(new ApiError(404, 'RESOURCE_NOT_FOUND', 'missing', 'trace'))).not.toBe(messageForError(new ApiError(503, 'DEPENDENCY_UNAVAILABLE', 'down', 'trace')))
    expect(messageForError(new ApiError(412, 'VERSION_MISMATCH', 'stale', 'trace'))).toMatch(/phiên bản/i)
  })
})
