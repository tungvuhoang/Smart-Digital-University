import { describe, expect, it } from 'vitest'
import { formatAggregateVnd, sectionForRole, visibleRule } from './model'

describe('Analytics browser representation', () => {
  it('formats exact D-08 decimal strings beyond JavaScript safe integers', () => {
    expect(formatAggregateVnd('9382499223688525')).toBe('9.382.499.223.688.525 ₫')
    expect(formatAggregateVnd('0')).toBe('0 ₫')
    expect(() => formatAggregateVnd('9.382')).toThrow()
  })
  it('keeps section omission distinct from zero and limits role visibility', () => {
    expect(sectionForRole({ freshnessStatus: 'INCOMPLETE', snapshotComplete: false }, 'ACADEMIC_ADMIN')).toBeNull()
    expect(sectionForRole({ freshnessStatus: 'FRESH', snapshotComplete: false, academic: { activeRegistrations: 0, totalRegisteredCredits: 0, lowCreditAlerts: 0 } }, 'ACADEMIC_ADMIN')).toEqual({ activeRegistrations: 0, totalRegisteredCredits: 0, lowCreditAlerts: 0 })
    expect(sectionForRole({ freshnessStatus: 'FRESH', snapshotComplete: false, financial: { issuedInvoices: 1, paidInvoices: 0, issuedAmountVnd: '9382499223688525', paidAmountVnd: '0', overdueInvoices: 0 } }, 'ACADEMIC_ADMIN')).toBeNull()
    expect(visibleRule('FINANCE_ADMIN')).toBe('OVERDUE_PAYMENT')
    expect(visibleRule('SYSTEM_ADMIN')).toBe('INTEGRATION_FAILURE')
  })
})
