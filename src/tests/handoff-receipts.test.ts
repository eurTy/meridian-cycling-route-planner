import { expect, it } from 'vitest'
import { HandoffReceipts } from '../main/io/sync/server'

it('only acknowledges the expected phone, attempt and exact saved manifest once', () => {
  const pending = new HandoffReceipts()
  pending.expect({ transferId: 'one', targetDeviceId: 'phone', documentId: 'route', title: 'Route',
    revision: 2, manifestSha256: 'hash', sourceDeviceName: 'Desktop', updatedAtMs: 123 })
  const body = { transferId: 'one', hashes: ['hash'] }
  expect(pending.accept('other', body)).toBeUndefined()
  expect(pending.accept('phone', { ...body, transferId: 'prior' })).toBeUndefined()
  expect(pending.accept('phone', { ...body, hashes: ['stale'] })).toBeUndefined()
  expect(pending.accept('phone', body)).toEqual({ type: 'handoff-received', deviceId: 'phone', transferId: 'one' })
  expect(pending.accept('phone', body)).toBeUndefined()
})

it('keeps relay bytes private to the target and requires the complete ordered group', () => {
  const pending = new HandoffReceipts()
  const sections = ['a', 'b'].map(id => ({ documentId: id, revision: 1, manifestSha256: id }))
  pending.expect({ transferId: 'one', targetDeviceId: 'phone', documentId: 'group', title: 'Route',
    revision: 1, manifestSha256: 'hash', sourceDeviceName: 'Desktop', updatedAtMs: 123, sections },
    [new Uint8Array([1]), new Uint8Array([2])])
  expect(pending.part('other', 'a', 'a')).toBeUndefined()
  expect(pending.part('phone', 'b', 'b')).toEqual(new Uint8Array([2]))
  for (const hashes of [['a'], ['b', 'a'], ['a', 'a']]) {
    expect(pending.accept('phone', { transferId: 'one', hashes })).toBeUndefined()
  }
  expect(pending.accept('phone', { transferId: 'one', hashes: ['a', 'b'] })).toBeDefined()
  expect(pending.part('phone', 'b', 'b')).toBeUndefined()
})
