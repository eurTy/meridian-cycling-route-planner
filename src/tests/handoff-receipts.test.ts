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
