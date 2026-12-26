/**
 * @file src/main/io/sync/pairing.ts
 * @description 120 秒一次性配对码生成/消费与 Bearer Token 常量时间鉴权。
 */
import crypto from 'node:crypto'
import type { IncomingMessage } from 'node:http'
import QRCode from 'qrcode'
import {
  SYNC_PAIRING_TTL_MS,
  SYNC_PROTOCOL_VERSION,
  buildPairingUri,
  type SyncPairingSession
} from '../../../shared/sync-protocol'
import { sha256Hex } from '../meridian-book'
import type { StoredPairedDevice, SyncStateStore } from './state'

interface PendingPairToken {
  tokenHash: string
  expiresAt: number
}

export class SyncPairingManager {
  private pendingPair: PendingPairToken | null = null

  constructor(private readonly store: SyncStateStore) {}

  clearPending(): void {
    this.pendingPair = null
  }

  async createSession(hosts: string[], port: number): Promise<SyncPairingSession> {
    if (hosts.length === 0) throw new Error('未检测到可用的局域网地址')
    const pairToken = crypto.randomBytes(18).toString('hex')
    const expiresAt = Date.now() + SYNC_PAIRING_TTL_MS
    this.pendingPair = {
      tokenHash: sha256Hex(Buffer.from(pairToken, 'utf8')),
      expiresAt
    }
    const pairingUri = buildPairingUri({
      v: SYNC_PROTOCOL_VERSION,
      deviceId: this.store.state.deviceId,
      name: this.store.state.deviceName,
      hosts,
      port,
      certSha256: this.store.cert.certSha256,
      pairToken
    })
    const qrDataUrl = await QRCode.toDataURL(pairingUri, { width: 280, margin: 1 })
    return {
      pairingUri,
      qrDataUrl,
      hosts,
      port,
      certSha256: this.store.cert.certSha256,
      expiresAt
    }
  }

  consumePairRequest(body: Record<string, unknown>): {
    ok: true
    device: StoredPairedDevice
    authToken: string
  } | {
    ok: false
    status: number
    error: string
  } {
    const pending = this.pendingPair
    if (!pending || Date.now() > pending.expiresAt) {
      this.pendingPair = null
      return { ok: false, status: 401, error: '配对码已过期，请在电脑端重新生成' }
    }
    const pairToken = typeof body.pairToken === 'string' ? body.pairToken.trim() : ''
    const candidateHash = sha256Hex(Buffer.from(pairToken, 'utf8'))
    const match = crypto.timingSafeEqual(
      Buffer.from(candidateHash, 'hex'),
      Buffer.from(pending.tokenHash, 'hex')
    )
    if (!match) {
      return { ok: false, status: 401, error: '配对码无效' }
    }
    this.pendingPair = null
    const clientId = (typeof body.deviceId === 'string' && body.deviceId.trim().slice(0, 64)) || `mob_${crypto.randomBytes(6).toString('hex')}`
    const clientName = (typeof body.deviceName === 'string' && body.deviceName.trim().slice(0, 48)) || 'Meridian Android'
    const authToken = crypto.randomBytes(32).toString('hex')
    const now = Date.now()
    const device: StoredPairedDevice = {
      deviceId: clientId,
      name: clientName,
      tokenSha256: sha256Hex(Buffer.from(authToken, 'utf8')),
      pairedAtMs: now,
      lastSeenMs: now
    }
    this.store.state.pairedDevices = [
      ...this.store.state.pairedDevices.filter((d) => d.deviceId !== clientId),
      device
    ]
    this.store.saveState()
    return { ok: true, device, authToken }
  }

  authenticate(req: IncomingMessage): StoredPairedDevice | null {
    const auth = req.headers.authorization
    if (!auth || !auth.startsWith('Bearer ')) return null
    const token = auth.slice(7).trim()
    if (token.length < 16) return null
    const hash = sha256Hex(Buffer.from(token, 'utf8'))
    const device = this.store.state.pairedDevices.find((d) => {
      const a = Buffer.from(d.tokenSha256, 'hex')
      const b = Buffer.from(hash, 'hex')
      return a.length === b.length && crypto.timingSafeEqual(a, b)
    })
    if (device) {
      device.lastSeenMs = Date.now()
      return device
    }
    return null
  }
}
