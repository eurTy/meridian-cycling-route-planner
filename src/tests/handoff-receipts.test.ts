import { expect, it } from 'vitest'
import { acknowledgeDelivery, deliveryStatus, phoneLabel, type PhoneDelivery } from '../shared/phone-delivery'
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

it('shows delivery only after the matching save receipt, with an explicit device fallback', () => {
  const current: PhoneDelivery = { id: 'new', deviceId: 'phone', phase: 'waiting' }
  expect(phoneLabel('   ')).toBe('手机')
  expect(deliveryStatus('sending')).toBe('正在发送…')
  expect(deliveryStatus(current.phase)).toBe('等待手机确认保存…')
  for (const receipt of [{ transferId: 'old', deviceId: 'phone' }, { transferId: 'new', deviceId: 'other' }]) {
    expect(acknowledgeDelivery(current, receipt)).toBe(current)
  }
  const saved = acknowledgeDelivery(current, { transferId: 'new', deviceId: 'phone' })!
  expect(deliveryStatus(saved.phase, ' Test phone ')).toBe('已发送至 Test phone')
  expect(deliveryStatus(saved.phase, '')).toBe('已发送至 手机')
  expect(deliveryStatus('failed')).toContain('发送失败')
  expect(deliveryStatus('unconfirmed')).toContain('尚未确认保存')
})
