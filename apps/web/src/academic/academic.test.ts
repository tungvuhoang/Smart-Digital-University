import { expect, test } from 'vitest'
import { conditionalVersion, canOpenTerm, canCloseTerm } from './model'

test('conditional edits use the selected version and reject invalid versions', () => {
  expect(conditionalVersion(2)).toBe('"2"')
  expect(() => conditionalVersion(0)).toThrow()
})

test('term actions respect readiness and the server window', () => {
  const term = { registrationStatus: 'READY', registrationOpenAt: '2026-12-14T08:00:00Z', registrationCloseAt: '2026-12-14T09:00:00Z' }
  expect(canOpenTerm(term, Date.parse('2026-12-14T08:30:00Z'))).toBe(true)
  expect(canOpenTerm(term, Date.parse('2026-12-14T09:00:00Z'))).toBe(false)
  expect(canCloseTerm({ ...term, registrationStatus: 'OPEN' }, Date.parse('2026-12-14T08:30:00Z'))).toBe(false)
  expect(canCloseTerm({ ...term, registrationStatus: 'OPEN' }, Date.parse('2026-12-14T09:00:00Z'))).toBe(true)
})
