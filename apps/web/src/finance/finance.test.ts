import { expect, test } from 'vitest'
import { paymentKey, validPrice } from './model'

test('ambiguous payment keeps the same key for the same invoice', () => {
  const existing = { invoiceId: 'invoice-a', key: 'original-key' }
  expect(paymentKey(existing, 'invoice-a')).toBe('original-key')
  expect(paymentKey(existing, 'invoice-b')).not.toBe('original-key')
})

test('fee input is an integer within the canonical VND bound', () => {
  expect(validPrice('450000')).toBe(450000)
  expect(() => validPrice('1.5')).toThrow()
  expect(() => validPrice('375299968947542')).toThrow()
})
