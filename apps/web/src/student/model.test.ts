import { describe, expect, it } from 'vitest'
import { activeCredits, creditsByTerm, formatVnd, registrationError, syncLabel, invoiceCanPay, resolveRegistrationKey } from './model'

describe('Student authoritative presentation', () => {
  it('counts only ACTIVE credits without pricing on the client', () => {
    expect(activeCredits([{ status: 'ACTIVE', credits: 3 }, { status: 'CANCELLED', credits: 6 }, { status: 'ACTIVE', credits: 4 }])).toBe(7)
    expect(formatVnd(1350000)).toContain('1.350.000')
  })

  it('keeps credit totals separate for each term', () => {
    expect(creditsByTerm([{ termId: 'open', status: 'ACTIVE', credits: 6 }, { termId: 'closed', status: 'ACTIVE', credits: 3 }, { termId: 'open', status: 'ACTIVE', credits: 6 }, { termId: 'open', status: 'CANCELLED', credits: 6 }])).toEqual([{ termId: 'closed', credits: 3, count: 1 }, { termId: 'open', credits: 12, count: 2 }])
  })

  it('keeps invoice lifecycle and does not offer Student payment', () => {
    for (const status of ['DRAFT', 'ISSUED', 'PAID', 'VOID'] as const) expect(invoiceCanPay(status, ['STUDENT'])).toBe(false)
  })

  it('distinguishes all integration states and unknown', () => {
    for (const state of ['PENDING', 'PROCESSING', 'RETRYING', 'SUCCESS', 'FAILED', 'FAILED_NONRETRYABLE', 'SUPERSEDED', 'NOT_APPLICABLE', 'UNKNOWN'] as const) {
      expect(syncLabel(state).length).toBeGreaterThan(2)
    }
    expect(syncLabel('UNKNOWN')).not.toBe(syncLabel('SUCCESS'))
  })

  it('maps registration business rejections and preserves retry key on ambiguous outcome', () => {
    for (const code of ['SECTION_FULL', 'ALREADY_ENROLLED', 'CREDIT_LIMIT_EXCEEDED', 'SCHEDULE_CONFLICT']) {
      expect(registrationError(code)).toBeTruthy()
    }
    const original = { sectionId: 'a', key: 'same-key' }
    expect(resolveRegistrationKey(original, 'a')).toBe('same-key')
    expect(resolveRegistrationKey(null, 'a')).not.toBe('same-key')
  })
})
