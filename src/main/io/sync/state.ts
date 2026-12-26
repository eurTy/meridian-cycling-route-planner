/**
 * @file src/main/io/sync/state.ts
 * @description 桌面端同步服务持久化状态、ECDSA P-256 自签证书生成与固定端口常量。
 */
import crypto from 'node:crypto'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'

export const SYNC_PORTS = [48443, 48444, 48445, 48446, 48447] as const
export const SYNC_UDP_PORT = 48450 as const

export interface StoredPairedDevice {
  deviceId: string
  name: string
  tokenSha256: string
  pairedAtMs: number
  lastSeenMs: number
}

export interface Tombstone {
  documentId: string
  manifestSha256: string
  revision: number
  title: string
  deletedAtMs: number
}

export interface SyncStateFile {
  deviceId: string
  deviceName: string
  lastPort?: number
  pairedDevices: StoredPairedDevice[]
  tombstones: Tombstone[]
}

export interface SyncCertMaterial {
  certPem: string
  keyPem: string
  certSha256: string
}

// ── Minimal ASN.1 DER self-signed ECDSA P-256 X.509 v3 generator ────────────

function derLen(n: number): Buffer {
  if (n < 0x80) return Buffer.from([n])
  const bytes: number[] = []
  let v = n
  while (v > 0) {
    bytes.unshift(v & 0xff)
    v >>>= 8
  }
  return Buffer.from([0x80 | bytes.length, ...bytes])
}

function derTlv(tag: number, content: Buffer): Buffer {
  return Buffer.concat([Buffer.from([tag]), derLen(content.length), content])
}

function derSeq(...items: Buffer[]): Buffer {
  return derTlv(0x30, Buffer.concat(items))
}

function derSet(...items: Buffer[]): Buffer {
  return derTlv(0x31, Buffer.concat(items))
}

function derInt(raw: Buffer): Buffer {
  let i = 0
  while (i < raw.length - 1 && raw[i] === 0 && (raw[i + 1] & 0x80) === 0) i++
  let body = raw.subarray(i)
  if ((body[0] & 0x80) !== 0) body = Buffer.concat([Buffer.from([0]), body])
  return derTlv(0x02, body)
}

function derBitString(raw: Buffer): Buffer {
  return derTlv(0x03, Buffer.concat([Buffer.from([0]), raw]))
}

function derOid(oid: string): Buffer {
  const parts = oid.split('.').map(Number)
  const out: number[] = [40 * parts[0] + parts[1]]
  for (let i = 2; i < parts.length; i++) {
    let v = parts[i]
    const stack: number[] = [v & 0x7f]
    v = Math.floor(v / 128)
    while (v > 0) {
      stack.unshift((v & 0x7f) | 0x80)
      v = Math.floor(v / 128)
    }
    out.push(...stack)
  }
  return derTlv(0x06, Buffer.from(out))
}

function derTime(date: Date): Buffer {
  const y = date.getUTCFullYear()
  const pad = (n: number) => String(n).padStart(2, '0')
  const tail = `${pad(date.getUTCMonth() + 1)}${pad(date.getUTCDate())}${pad(date.getUTCHours())}${pad(date.getUTCMinutes())}${pad(date.getUTCSeconds())}Z`
  if (y >= 1950 && y < 2050) {
    return derTlv(0x17, Buffer.from(`${pad(y % 100)}${tail}`, 'ascii'))
  }
  return derTlv(0x18, Buffer.from(`${y}${tail}`, 'ascii'))
}

function toPem(label: string, der: Buffer): string {
  const b64 = der.toString('base64')
  const lines = b64.match(/.{1,64}/g) ?? []
  return `-----BEGIN ${label}-----\n${lines.join('\n')}\n-----END ${label}-----\n`
}

export function generateSelfSignedSyncCert(commonName = 'Meridian Sync'): SyncCertMaterial {
  const { publicKey, privateKey } = crypto.generateKeyPairSync('ec', { namedCurve: 'prime256v1' })
  const spki = publicKey.export({ type: 'spki', format: 'der' })
  const sigAlg = derSeq(derOid('1.2.840.10045.4.3.2')) // ecdsa-with-SHA256
  const serialBytes = crypto.randomBytes(16)
  serialBytes[0] &= 0x7f
  if (serialBytes[0] === 0) serialBytes[0] = 1
  const cn = derSeq(derSet(derSeq(derOid('2.5.4.3'), derTlv(0x0c, Buffer.from(commonName, 'utf8')))))
  const now = new Date(Date.now() - 60_000)
  const exp = new Date(Date.now() + 10 * 365 * 24 * 60 * 60 * 1000)
  const bcExt = derSeq(derOid('2.5.29.19'), derTlv(0x01, Buffer.from([0xff])), derTlv(0x04, derSeq()))
  const kuExt = derSeq(derOid('2.5.29.15'), derTlv(0x04, derTlv(0x03, Buffer.from([0x07, 0x80]))))
  const extensions = derTlv(0xa3, derSeq(bcExt, kuExt))
  const tbs = derSeq(
    derTlv(0xa0, derInt(Buffer.from([2]))),
    derInt(serialBytes),
    sigAlg,
    cn,
    derSeq(derTime(now), derTime(exp)),
    cn,
    spki,
    extensions
  )
  const sig = crypto.sign('sha256', tbs, privateKey)
  const certDer = derSeq(tbs, sigAlg, derBitString(sig))
  new crypto.X509Certificate(certDer)
  const certSha256 = crypto.createHash('sha256').update(certDer).digest('hex').toLowerCase()
  const keyPem = privateKey.export({ type: 'pkcs8', format: 'pem' }).toString()
  return { certPem: toPem('CERTIFICATE', certDer), keyPem, certSha256 }
}

export class SyncStateStore {
  readonly dataDir: string
  state: SyncStateFile
  cert: SyncCertMaterial

  constructor(dataDir: string) {
    this.dataDir = dataDir
    this.state = this.loadState()
    this.cert = this.loadOrCreateCert()
  }

  private get statePath(): string {
    return path.join(this.dataDir, 'sync-state.json')
  }

  private get certPath(): string {
    return path.join(this.dataDir, 'cert.pem')
  }

  private get keyPath(): string {
    return path.join(this.dataDir, 'key.pem')
  }

  private get fpPath(): string {
    return path.join(this.dataDir, 'cert.sha256')
  }

  private loadState(): SyncStateFile {
    try {
      if (fs.existsSync(this.statePath)) {
        const parsed = JSON.parse(fs.readFileSync(this.statePath, 'utf8')) as SyncStateFile
        if (parsed && typeof parsed.deviceId === 'string' && Array.isArray(parsed.pairedDevices)) {
          return {
            deviceId: parsed.deviceId,
            deviceName: parsed.deviceName || os.hostname() || 'Meridian Desktop',
            lastPort: typeof parsed.lastPort === 'number' && parsed.lastPort > 0 && parsed.lastPort <= 65535
              ? parsed.lastPort
              : undefined,
            pairedDevices: parsed.pairedDevices,
            tombstones: Array.isArray(parsed.tombstones) ? parsed.tombstones : []
          }
        }
      }
    } catch { /* recreate */ }
    const fresh: SyncStateFile = {
      deviceId: `desk_${crypto.randomBytes(8).toString('hex')}`,
      deviceName: os.hostname() || 'Meridian Desktop',
      pairedDevices: [],
      tombstones: []
    }
    this.saveState(fresh)
    return fresh
  }

  saveState(next: SyncStateFile = this.state): void {
    this.state = next
    fs.mkdirSync(this.dataDir, { recursive: true })
    const tmp = `${this.statePath}.tmp`
    fs.writeFileSync(tmp, JSON.stringify(next, null, 2), 'utf8')
    fs.renameSync(tmp, this.statePath)
  }

  recordLastPort(port: number): void {
    if (port <= 0 || port > 65535) return
    if (this.state.lastPort === port) return
    this.state.lastPort = port
    this.saveState(this.state)
  }

  private loadOrCreateCert(): SyncCertMaterial {
    try {
      if (fs.existsSync(this.certPath) && fs.existsSync(this.keyPath) && fs.existsSync(this.fpPath)) {
        const certPem = fs.readFileSync(this.certPath, 'utf8')
        const keyPem = fs.readFileSync(this.keyPath, 'utf8')
        const certSha256 = fs.readFileSync(this.fpPath, 'utf8').trim().toLowerCase()
        if (certSha256.length === 64) return { certPem, keyPem, certSha256 }
      }
    } catch { /* regenerate */ }
    fs.mkdirSync(this.dataDir, { recursive: true })
    const generated = generateSelfSignedSyncCert('Meridian Sync')
    fs.writeFileSync(this.certPath, generated.certPem, 'utf8')
    fs.writeFileSync(this.keyPath, generated.keyPem, { encoding: 'utf8', mode: 0o600 })
    fs.writeFileSync(this.fpPath, generated.certSha256, 'utf8')
    return generated
  }
}

export function resolveCandidatePorts(
  lastPort: number | undefined,
  pool: readonly number[] = SYNC_PORTS
): number[] {
  const out: number[] = []
  if (lastPort !== undefined && pool.includes(lastPort)) {
    out.push(lastPort)
  }
  for (const p of pool) {
    if (!out.includes(p)) out.push(p)
  }
  return out
}
