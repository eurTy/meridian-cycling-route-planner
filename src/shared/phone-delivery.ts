export type PhoneDelivery = {
  id: string
  deviceId: string
  phase: 'sending' | 'waiting' | 'received' | 'failed' | 'unconfirmed'
}

export function acknowledgeDelivery(
  current: PhoneDelivery | undefined,
  receipt: { transferId: string; deviceId: string }
): PhoneDelivery | undefined {
  if (!current || current.id !== receipt.transferId || current.deviceId !== receipt.deviceId) return current
  return { ...current, phase: 'received' }
}

export function phoneLabel(name?: string): string {
  return name?.trim() || '手机'
}

export function deliveryStatus(phase: PhoneDelivery['phase'], name?: string): string {
  switch (phase) {
    case 'sending': return '正在发送…'
    case 'waiting': return '等待手机确认保存…'
    case 'received': return '已发送至 ' + phoneLabel(name)
    case 'failed': return '发送失败，请检查连接后重试'
    case 'unconfirmed': return '手机尚未确认保存，请检查连接后重试'
  }
}
