import { describe, expect, it } from 'vitest'
import { mappingVersion, replayKey, validExternalId, validReason } from './model'

describe('System integration commands', () => {
  it('retains the replay key for the same task and reason', () => {
    const pending = { taskId: 'one', reason: 'verified repair', key: 'original' }
    expect(replayKey(pending, 'one', 'verified repair')).toBe('original')
    expect(replayKey(pending, 'one', 'different')).not.toBe('original')
  })
  it('validates mapping identifiers and conditional versions', () => {
    expect(validExternalId('9007199254740991')).toBe(9007199254740991)
    expect(() => validExternalId('9007199254740992')).toThrow()
    expect(() => validExternalId('0')).toThrow()
    expect(mappingVersion({ mappingVersion: 3, immutable: false })).toBe('"3"')
    expect(() => mappingVersion({ mappingVersion: 3, immutable: true })).toThrow()
    expect(validReason('Verified repair')).toBe('Verified repair')
    expect(() => validReason('  ')).toThrow()
  })
})
