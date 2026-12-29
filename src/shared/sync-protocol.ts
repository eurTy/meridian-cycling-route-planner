/**
 * @file src/shared/sync-protocol.ts
 * @description Windows 桌面端与 Android 端无服务器局域网/直连增量同步协议定义与版本对账引擎。
 * 复用 `.meridian` v1 字节流与 `documentId` / `revision` / `parentManifestSha256` 血缘模型，
 * 摘要相同跳过、单边快进静默拉推、分叉保留双分支副本（绝不静默覆盖或触发重算）。
 */

export const SYNC_PROTOCOL_VERSION = 1 as const
export const SYNC_SERVICE_TYPE = '_meridian-sync._tcp' as const
export const SYNC_PAIRING_TTL_MS = 120_000

export interface SyncBookSummary {
  documentId: string
  title: string
  revision: number
  manifestSha256: string
  parentManifestSha256: string | null
  updatedAtMs: number
  distanceM: number
  waypointCount: number
  deleted: boolean
}

export interface SyncHandoffEvent {
  sections?: { documentId: string; manifestSha256: string; revision: number }[]
  transferId: string
  targetDeviceId: string
  documentId: string
  title: string
  revision: number
  manifestSha256: string
  updatedAtMs: number
  centerLon?: number
  centerLat?: number
  zoom?: number
  sourceDeviceName: string
}

export interface PairingPayload {
  v: number
  deviceId: string
  name: string
  hosts: string[]
  port: number
  certSha256: string
  pairToken: string
}

export interface PairedDeviceInfo {
  deviceId: string
  name: string
  pairedAtMs: number
  lastSeenMs: number
  connected: boolean
}

export interface SyncStatusSnapshot {
  running: boolean
  deviceId: string
  deviceName: string
  hosts: string[]
  port: number | null
  certSha256: string
  bookCount: number
  devices: PairedDeviceInfo[]
}

export interface SyncPairingSession {
  pairingUri: string
  qrDataUrl: string
  hosts: string[]
  port: number
  certSha256: string
  expiresAt: number
}

export interface SyncPushHandoffRequest {
  documentId: string
  bookBytesBase64?: string
  centerLon?: number
  centerLat?: number
  zoom?: number
}

export interface SyncRideIndexEntry {
  id: string
  rawSha256: string
  deleted: boolean
}

export type SyncEventPayload =
  | { type: 'book-updated'; summary: SyncBookSummary; sourceDeviceId?: string }
  | { type: 'book-deleted'; documentId: string }
  | { type: 'devices-changed'; devices: PairedDeviceInfo[]; pairedDeviceId?: string }
  | { type: 'handoff-received'; deviceId: string; transferId: string }
  | { type: 'handoff'; payload: SyncHandoffEvent }
  | {
      type: 'ride-received'
      recordId: string
      fileName: string
      distanceM: number
      duplicate: boolean
      sourceDeviceId?: string
    }

export type SyncActionKind =
  | 'SKIP'
  | 'PULL'
  | 'PUSH'
  | 'DELETE_LOCAL'
  | 'DELETE_REMOTE'
  | 'CONFLICT'

export interface SyncAction {
  documentId: string
  kind: SyncActionKind
  local?: SyncBookSummary
  remote?: SyncBookSummary
}

const SHA256_HEX = /^[0-9a-f]{64}$/i
const PAIR_SCHEME = 'meridian://pair'

export function normalizeCertFingerprint(raw: string): string {
  return raw.replace(/[^0-9a-fA-F]/g, '').toLowerCase()
}

export function buildPairingUri(payload: PairingPayload): string {
  const params = new URLSearchParams()
  params.set('v', String(payload.v || SYNC_PROTOCOL_VERSION))
  params.set('deviceId', payload.deviceId)
  params.set('name', payload.name)
  params.set('hosts', payload.hosts.join(','))
  params.set('port', String(payload.port))
  params.set('certSha256', normalizeCertFingerprint(payload.certSha256))
  params.set('pairToken', payload.pairToken)
  return `${PAIR_SCHEME}?${params.toString()}`
}

export function parsePairingUri(raw: string): PairingPayload | null {
  try {
    const trimmed = raw.trim()
    if (!trimmed.startsWith(`${PAIR_SCHEME}?`)) return null
    const qs = trimmed.slice(PAIR_SCHEME.length + 1)
    const params = new URLSearchParams(qs)
    const v = Number(params.get('v') ?? '1')
    const deviceId = (params.get('deviceId') ?? '').trim()
    const name = (params.get('name') ?? 'Meridian Desktop').trim().slice(0, 48)
    const hosts = (params.get('hosts') ?? '')
      .split(',')
      .map((s) => s.trim())
      .filter((s) => s.length > 0)
    const port = Number(params.get('port'))
    const certSha256 = normalizeCertFingerprint(params.get('certSha256') ?? '')
    const pairToken = (params.get('pairToken') ?? '').trim()
    if (v !== SYNC_PROTOCOL_VERSION) return null
    if (!deviceId || deviceId.length > 128) return null
    if (!hosts.length) return null
    if (!Number.isInteger(port) || port < 1 || port > 65535) return null
    if (!SHA256_HEX.test(certSha256)) return null
    if (!pairToken || pairToken.length < 16 || pairToken.length > 128) return null
    return { v, deviceId, name, hosts, port, certSha256, pairToken }
  } catch {
    return null
  }
}

/**
 * Computes deterministic, non-destructive reconciliation actions between local and remote book indices.
 * Never overwrites diverged branches: both are preserved via `CONFLICT`.
 */
export function reconcileSyncIndex(
  local: readonly SyncBookSummary[],
  remote: readonly SyncBookSummary[]
): SyncAction[] {
  const localMap = new Map<string, SyncBookSummary>()
  const remoteMap = new Map<string, SyncBookSummary>()
  for (const item of local) localMap.set(item.documentId, item)
  for (const item of remote) remoteMap.set(item.documentId, item)
  const docIds = new Set<string>([...localMap.keys(), ...remoteMap.keys()])
  const actions: SyncAction[] = []

  for (const documentId of docIds) {
    const l = localMap.get(documentId)
    const r = remoteMap.get(documentId)

    if (l && !r) {
      actions.push({ documentId, kind: l.deleted ? 'SKIP' : 'PUSH', local: l })
      continue
    }
    if (!l && r) {
      actions.push({ documentId, kind: r.deleted ? 'SKIP' : 'PULL', remote: r })
      continue
    }
    if (!l || !r) continue

    if (l.manifestSha256 === r.manifestSha256 && l.deleted === r.deleted) {
      actions.push({ documentId, kind: 'SKIP', local: l, remote: r })
      continue
    }
    // Same content hash, one side tombstoned -> propagate delete from newer timestamp
    if (l.manifestSha256 === r.manifestSha256 && l.deleted !== r.deleted) {
      if (r.deleted && r.updatedAtMs >= l.updatedAtMs) {
        actions.push({ documentId, kind: 'DELETE_LOCAL', local: l, remote: r })
      } else if (l.deleted && l.updatedAtMs >= r.updatedAtMs) {
        actions.push({ documentId, kind: 'DELETE_REMOTE', local: l, remote: r })
      } else {
        actions.push({ documentId, kind: r.deleted ? 'PUSH' : 'PULL', local: l, remote: r })
      }
      continue
    }
    // Remote fast-forward: parent matches local manifest and revision strictly higher
    if (r.parentManifestSha256 === l.manifestSha256 && r.revision > l.revision) {
      actions.push({ documentId, kind: r.deleted ? 'DELETE_LOCAL' : 'PULL', local: l, remote: r })
      continue
    }
    // Local fast-forward: parent matches remote manifest and revision strictly higher
    if (l.parentManifestSha256 === r.manifestSha256 && l.revision > r.revision) {
      actions.push({ documentId, kind: l.deleted ? 'DELETE_REMOTE' : 'PUSH', local: l, remote: r })
      continue
    }
    // Diverged edits on both devices -> keep both branches cleanly
    actions.push({ documentId, kind: 'CONFLICT', local: l, remote: r })
  }

  return actions
}
