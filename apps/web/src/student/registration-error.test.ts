import { expect, test } from 'vitest'
import { registrationError } from './model'

test('duplicate subject is a definitive registration rejection', () => {
  expect(registrationError('SUBJECT_DUPLICATE')).not.toBeNull()
})

test('uncertain registration outcomes retain the original key', () => {
  expect(registrationError('REQUEST_IN_PROGRESS')).toBeNull()
  expect(registrationError('UNKNOWN')).toBeNull()
})
