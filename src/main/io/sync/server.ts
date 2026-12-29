/**
 * @file src/main/io/sync/server.ts
 * @description Windows 桌面端常驻加密联动服务（固定端口池 + HTTPS + RFC 6455 WebSocket + UDP 48450 + mDNS）。
 */
import crypto from 'node:crypto'
import { AppHandoffs } from '../../strava/handoff'
import type { AppConfig } from '../../strava/client'
import https from 'node:https'
import type { IncomingMessage, ServerResponse } from 'node:http'
import type { Socket } from 'node:net'
import { MERIDIAN_LIMITS } from '../../../shared/meridian-book'
import {
  SYNC_PROTOCOL_VERSION,
  type PairedDeviceInfo,
  type SyncBookSummary,
  type SyncEventPayload,
  type SyncHandoffEvent,
  type SyncPairingSession,
  type SyncStatusSnapshot
} from '../../../shared/sync-protocol'
import type { BookCopiesStore } from '../book-copies'
import { readMeridianBook } from '../meridian-book'
import {
  createMdnsResponder,
  createUdpDiscoveryResponder,
  isTrustedSyncRemote,
  listSyncHosts,
  type DiscoveryHandle
} from './discovery'
import { SyncPairingManager } from './pairing'
import { SYNC_PORTS, SYNC_UDP_PORT, SyncStateStore, resolveCandidatePorts, type Tombstone } from './state'
import { handleTileRelayRequest, type TileRelayProvider } from './tile-relay'
import { handleRideIndexRequest, handleRideUploadRequest, type RideSyncProvider } from './rides'

function wsEncodeFrame(opcode: number, payload: Buffer): Buffer {
  const len = payload.length
  let header: Buffer
  if (len < 126) {
    header = Buffer.alloc(2)
    header[0] = 0x80 | opcode
    header[1] = len
  } else if (len < 65536) {
    header = Buffer.alloc(4)
    header[0] = 0x80 | opcode
    header[1] = 126
    header.writeUInt16BE(len, 2)
  } else {
    header = Buffer.alloc(10)
    header[0] = 0x80 | opcode
    header[1] = 127
    header.writeBigUInt64BE(BigInt(len), 2)
  }
  return Buffer.concat([header, payload])
}

function readRawBody(req: IncomingMessage, maxBytes: number): Promise<Buffer> {
  return new Promise((resolve, reject) => {
    const chunks: Buffer[] = []
    let total = 0
    let done = false
    req.on('data', (chunk: Buffer) => {
      if (done) return
      total += chunk.byteLength
      if (total > maxBytes) {
        done = true
        req.destroy()
        reject(new Error('PAYLOAD_TOO_LARGE'))
        return
      }
      chunks.push(chunk)
    })
    req.on('end', () => {
      if (done) return
      done = true
      resolve(Buffer.concat(chunks))
    })
    req.on('error', (err) => {
      if (done) return
      done = true
      reject(err)
    })
  })
}

function readJsonBody(req: IncomingMessage, maxBytes = 64 * 1024): Promise<Record<string, unknown>> {
  return readRawBody(req, maxBytes).then((buf) => JSON.parse(buf.toString('utf8')) as Record<string, unknown>)
}

function sendJson(res: ServerResponse, status: number, body: unknown): void {
  const buf = Buffer.from(JSON.stringify(body), 'utf8')
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': buf.length,
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff'
  })
  res.end(buf)
}

interface ActiveWsClient {
  socket: Socket
  deviceId: string
  send: (msg: unknown) => void
  close: () => void
}

export interface DeviceSyncOptions {
  dataDir: string
  bookCopies: BookCopiesStore
  bindAddress?: string
  /** Optional explicit port override (only tests should pass 0). */
  port?: number
  /** Custom fixed port pool (defaults to SYNC_PORTS). */
  ports?: readonly number[]
  enableMdns?: boolean
  enableUdp?: boolean
  udpPort?: number
  tileRelay?: TileRelayProvider
  rideSync?: RideSyncProvider
  onEvent?: (event: SyncEventPayload) => void
}

export class SyncPortsExhaustedError extends Error {
  readonly code = 'SYNC_PORTS_EXHAUSTED'
  constructor() {
    super('同步服务启动失败，请重启电脑端或关闭冲突软件')
    this.name = 'SyncPortsExhaustedError'
  }
}

export class HandoffReceipts {
  private pending = new Map<string, { deviceId: string; hashes: string[]; expires: number; files: Map<string, Uint8Array> }>()

  expect(event: SyncHandoffEvent, parts: Uint8Array[] = []) {
    const files = new Map<string, Uint8Array>()
    if (event.sections) {
      if (!event.sections.length || event.sections.length !== parts.length) throw new Error('换乘分段不完整')
      event.sections.forEach((s, i) => files.set(s.documentId + '/' + s.manifestSha256, parts[i]))
    }
    const item = { deviceId: event.targetDeviceId, files, expires: Date.now() + 120_000,
      hashes: event.sections?.map(s => s.manifestSha256) ?? [event.manifestSha256] }
    this.pending.set(event.transferId, item)
    setTimeout(() => {
      if (this.pending.get(event.transferId) === item) this.pending.delete(event.transferId)
    }, 120_000).unref()
  }

  part(deviceId: string, documentId: string, hash: string) {
    for (const item of this.pending.values()) {
      if (item.deviceId !== deviceId || item.expires < Date.now()) continue
      const bytes = item.files.get(documentId + '/' + hash)
      if (bytes) return bytes
    }
  }

  accept(deviceId: string, body: Record<string, unknown>) {
    const { transferId, hashes } = body
    if (typeof transferId !== 'string' || !Array.isArray(hashes)) return
    const item = this.pending.get(transferId)
    if (!item || item.deviceId !== deviceId || Date.now() > item.expires ||
        hashes.length !== item.hashes.length || hashes.some((v, i) => v !== item.hashes[i])) return
    item.files.clear()
    this.pending.delete(transferId)
    return { type: 'handoff-received' as const, deviceId, transferId }
  }
}

export class DeviceSyncManager {
  private readonly store: SyncStateStore
  private readonly pairing: SyncPairingManager
  private readonly bookCopies: BookCopiesStore
  private readonly bindAddress: string
  private readonly explicitPort: number | undefined
  private readonly portPool: readonly number[]
  private readonly enableMdns: boolean
  private readonly enableUdp: boolean
  private readonly udpPort: number
  private readonly tileRelay?: TileRelayProvider
  private readonly rideSync?: RideSyncProvider
  private readonly onEvent?: (event: SyncEventPayload) => void

  private server: https.Server | null = null
  private actualPort: number | null = null
  private mdnsHandle: DiscoveryHandle | null = null
  private udpHandle: DiscoveryHandle | null = null
  private readonly receipts = new HandoffReceipts()
  private readonly stravaOffers = new AppHandoffs()

  offerStravaApp(deviceId: string, app: AppConfig) {
    const client = [...this.wsClients].find(c => c.deviceId === deviceId && !c.socket.destroyed)
    if (!client || !this.store.state.pairedDevices.some(d => d.deviceId === deviceId)) return false
    const key = this.stravaOffers.offer(deviceId, app)
    client.send({ type: 'strava-app', key })
    return true
  }
  clearStravaOffers() { this.stravaOffers.clear() }
  private readonly wsClients = new Set<ActiveWsClient>()

  constructor(opts: DeviceSyncOptions) {
    this.store = new SyncStateStore(opts.dataDir)
    this.pairing = new SyncPairingManager(this.store)
    this.bookCopies = opts.bookCopies
    this.bindAddress = opts.bindAddress ?? '0.0.0.0'
    this.explicitPort = opts.port
    this.portPool = opts.ports ?? SYNC_PORTS
    this.enableMdns = opts.enableMdns ?? true
    this.enableUdp = opts.enableUdp ?? true
    this.udpPort = opts.udpPort ?? SYNC_UDP_PORT
    this.tileRelay = opts.tileRelay
    this.rideSync = opts.rideSync
    this.onEvent = opts.onEvent
  }

  get isRunning(): boolean {
    return this.server !== null && this.actualPort !== null
  }

  get fingerprint(): string {
    return this.store.cert.certSha256
  }

  get port(): number | null {
    return this.actualPort
  }

  get deviceId(): string {
    return this.store.state.deviceId
  }

  private async listenOnPort(server: https.Server, candidatePort: number): Promise<number> {
    return new Promise<number>((resolve, reject) => {
      const onError = (err: NodeJS.ErrnoException) => {
        server.off('listening', onListening)
        reject(err)
      }
      const onListening = () => {
        server.off('error', onError)
        const addr = server.address()
        resolve(addr && typeof addr === 'object' ? addr.port : candidatePort)
      }
      server.once('error', onError)
      server.once('listening', onListening)
      server.listen(candidatePort, this.bindAddress)
    })
  }

  async start(): Promise<SyncStatusSnapshot> {
    if (this.server && this.actualPort !== null) return this.getStatus()
    const server = https.createServer(
      { key: this.store.cert.keyPem, cert: this.store.cert.certPem, minVersion: 'TLSv1.2' },
      (req, res) => { void this.handleRequest(req, res) }
    )
    server.on('upgrade', (req, socket, head) => {
      this.handleUpgrade(req, socket as Socket, head)
    })

    let boundPort: number | null = null
    if (this.explicitPort !== undefined) {
      boundPort = await this.listenOnPort(server, this.explicitPort)
    } else {
      const candidates = resolveCandidatePorts(this.store.state.lastPort, this.portPool)
      for (const candidate of candidates) {
        try {
          boundPort = await this.listenOnPort(server, candidate)
          break
        } catch (err) {
          const code = (err as NodeJS.ErrnoException).code
          if (code !== 'EADDRINUSE') throw err
        }
      }
      if (boundPort === null) {
        throw new SyncPortsExhaustedError()
      }
    }

    this.actualPort = boundPort
    this.server = server
    if (this.explicitPort === undefined && boundPort > 0) {
      this.store.recordLastPort(boundPort)
    }
    if (this.enableMdns && boundPort > 0) {
      this.mdnsHandle = createMdnsResponder({
        deviceId: this.store.state.deviceId,
        deviceName: this.store.state.deviceName,
        port: boundPort
      })
    }
    if (this.enableUdp && boundPort > 0) {
      this.udpHandle = createUdpDiscoveryResponder({
        deviceId: this.store.state.deviceId,
        deviceName: this.store.state.deviceName,
        getPort: () => this.actualPort,
        udpPort: this.udpPort
      })
    }
    return this.getStatus()
  }

  async stop(): Promise<void> {
    this.clearStravaOffers()
    this.pairing.clearPending()
    for (const c of this.wsClients) c.close()
    this.wsClients.clear()
    this.mdnsHandle?.stop()
    this.mdnsHandle = null
    this.udpHandle?.stop()
    this.udpHandle = null
    const s = this.server
    this.server = null
    this.actualPort = null
    if (s) {
      await new Promise<void>((resolve) => s.close(() => resolve()))
    }
  }

  getStatus(): SyncStatusSnapshot {
    const connectedIds = new Set([...this.wsClients].map((c) => c.deviceId))
    const devices: PairedDeviceInfo[] = this.store.state.pairedDevices.map((d) => ({
      deviceId: d.deviceId,
      name: d.name,
      pairedAtMs: d.pairedAtMs,
      lastSeenMs: d.lastSeenMs,
      connected: connectedIds.has(d.deviceId)
    }))
    return {
      running: this.isRunning,
      deviceId: this.store.state.deviceId,
      deviceName: this.store.state.deviceName,
      hosts: this.bindAddress === '127.0.0.1' ? ['127.0.0.1'] : listSyncHosts(),
      port: this.actualPort,
      certSha256: this.store.cert.certSha256,
      bookCount: this.buildBookIndex().filter((b) => !b.deleted).length,
      devices
    }
  }

  async startPairingSession(): Promise<SyncPairingSession> {
    if (!this.isRunning) await this.start()
    const port = this.actualPort
    if (!port) throw new Error('同步服务尚未就绪')
    const hosts = this.bindAddress === '127.0.0.1' ? ['127.0.0.1'] : listSyncHosts()
    return this.pairing.createSession(hosts, port)
  }

  unpairDevice(deviceId: string): boolean {
    this.stravaOffers.revoke(deviceId)
    const before = this.store.state.pairedDevices.length
    this.store.state.pairedDevices = this.store.state.pairedDevices.filter((d) => d.deviceId !== deviceId)
    if (this.store.state.pairedDevices.length === before) return false
    this.store.saveState()
    for (const c of [...this.wsClients]) {
      if (c.deviceId === deviceId) {
        c.close()
        this.wsClients.delete(c)
      }
    }
    this.onEvent?.({ type: 'devices-changed', devices: this.getStatus().devices })
    return true
  }

  broadcast(message: unknown, excludeDeviceId?: string): number {
    let sent = 0
    for (const c of this.wsClients) {
      if (excludeDeviceId && c.deviceId === excludeDeviceId) continue
      try {
        c.send(message)
        sent++
      } catch {
        this.wsClients.delete(c)
      }
    }
    return sent
  }

  pushHandoff(event: SyncHandoffEvent, parts?: Uint8Array[]): number {
    const client = [...this.wsClients].reverse().find(c =>
      c.deviceId === event.targetDeviceId && !c.socket.destroyed)
    if (!client || !event.transferId) return 0
    this.receipts.expect(event, parts)
    client.send({ type: event.sections ? 'handoff-group' : 'handoff', payload: event })
    return 1
  }

  buildBookIndex(): SyncBookSummary[] {
    const byDoc = new Map<string, SyncBookSummary>()
    for (const copy of this.bookCopies.list()) {
      const existing = byDoc.get(copy.documentId)
      const updatedAtMs = Date.parse(copy.savedAt) || 0
      if (!existing || copy.revision > existing.revision || (copy.revision === existing.revision && updatedAtMs > existing.updatedAtMs)) {
        byDoc.set(copy.documentId, {
          documentId: copy.documentId,
          title: copy.name,
          revision: copy.revision,
          manifestSha256: copy.manifestHash ?? copy.id,
          parentManifestSha256: copy.parentManifestSha256 ?? null,
          updatedAtMs,
          distanceM: copy.distanceM,
          waypointCount: copy.waypointCount,
          deleted: false
        })
      }
    }
    for (const tomb of this.store.state.tombstones) {
      const existing = byDoc.get(tomb.documentId)
      if (!existing || tomb.deletedAtMs >= existing.updatedAtMs) {
        byDoc.set(tomb.documentId, {
          documentId: tomb.documentId,
          title: tomb.title,
          revision: tomb.revision,
          manifestSha256: tomb.manifestSha256,
          parentManifestSha256: null,
          updatedAtMs: tomb.deletedAtMs,
          distanceM: 0,
          waypointCount: 0,
          deleted: true
        })
      }
    }
    return [...byDoc.values()]
  }

  private checkAccess(req: IncomingMessage, res: ServerResponse): boolean {
    if (req.headers.origin) {
      sendJson(res, 403, { error: 'Origin not allowed' })
      return false
    }
    if (!isTrustedSyncRemote(req.socket.remoteAddress)) {
      sendJson(res, 403, { error: 'Untrusted network' })
      return false
    }
    return true
  }

  private async handleRequest(req: IncomingMessage, res: ServerResponse): Promise<void> {
    if (!this.checkAccess(req, res)) return
    const method = req.method ?? 'GET'
    const url = new URL(req.url ?? '/', 'https://localhost')
    const pathname = url.pathname

    try {
      if (method === 'POST' && pathname === '/api/v1/pair') {
        const body = await readJsonBody(req)
        const result = this.pairing.consumePairRequest(body)
        if (!result.ok) {
          sendJson(res, result.status, { error: result.error })
          return
        }
        this.stravaOffers.revoke(result.device.deviceId)
        this.onEvent?.({ type: 'devices-changed', devices: this.getStatus().devices,
          pairedDeviceId: String(body.deviceId) })
        sendJson(res, 200, {
          deviceId: this.store.state.deviceId,
          deviceName: this.store.state.deviceName,
          authToken: result.authToken
        })
        return
      }

      const device = this.pairing.authenticate(req)
      if (!device) {
        sendJson(res, 401, { error: 'Unauthorized' })
        return
      }

      if (method === 'POST' && pathname === '/api/v1/strava/app') {
        res.setHeader('Cache-Control', 'no-store')
        const app = this.stravaOffers.claim(device.deviceId, (await readJsonBody(req)).key)
        if (!app) return sendJson(res, 404, { error: 'Expired' })
        return sendJson(res, 200, app)
      }

      if (method === 'POST' && pathname === '/api/v1/handoff/received') {
        const receipt = this.receipts.accept(device.deviceId, await readJsonBody(req))
        if (!receipt) return sendJson(res, 409, { error: 'Stale or incomplete receipt' })
        this.onEvent?.(receipt)
        return sendJson(res, 200, { ok: true })
      }

      if (method === 'GET' && pathname === '/api/v1/status') {
        sendJson(res, 200, {
          deviceId: this.store.state.deviceId,
          deviceName: this.store.state.deviceName,
          port: this.actualPort,
          protocol: SYNC_PROTOCOL_VERSION,
          serverTimeMs: Date.now(),
          bookCount: this.buildBookIndex().filter((b) => !b.deleted).length
        })
        return
      }

      if (method === 'GET' && pathname === '/api/v1/books') {
        sendJson(res, 200, { books: this.buildBookIndex() })
        return
      }

      if (method === 'GET' && pathname === '/api/v1/rides/index') {
        handleRideIndexRequest(res, this.rideSync)
        return
      }

      if (method === 'PUT' && pathname.startsWith('/api/v1/rides/')) {
        const rawEncoded = pathname.slice('/api/v1/rides/'.length)
        let decoded = ''
        try {
          decoded = decodeURIComponent(rawEncoded)
        } catch {
          sendJson(res, 400, { error: 'Invalid ride id' })
          return
        }
        await handleRideUploadRequest(req, res, decoded, device.deviceId, this.rideSync, this.onEvent)
        return
      }

      if (method === 'GET' && pathname.startsWith('/api/v1/tiles/')) {
        const rawEncoded = pathname.slice('/api/v1/tiles/'.length)
        let decoded = ''
        try {
          decoded = decodeURIComponent(rawEncoded)
        } catch {
          sendJson(res, 400, { error: 'Invalid tile name' })
          return
        }
        await handleTileRelayRequest(req, res, decoded, this.tileRelay)
        return
      }

      const getMatch = /^\/api\/v1\/books\/([^/]+)\/([0-9a-f]{64})$/i.exec(pathname)
      if (method === 'GET' && getMatch) {
        const docId = decodeURIComponent(getMatch[1])
        const manifestSha = getMatch[2].toLowerCase()
        const copy = this.bookCopies.list().find(
          (c) => c.documentId === docId && ((c.manifestHash ?? '').toLowerCase() === manifestSha || c.id.toLowerCase() === manifestSha)
        )
        const raw = copy ? this.bookCopies.getRawBytes(copy.id) : this.receipts.part(device.deviceId, docId, manifestSha)
        if (!raw) {
          sendJson(res, 404, { error: 'Not found' })
          return
        }
        res.writeHead(200, {
          'Content-Type': 'application/vnd.meridian.route+zip',
          'Content-Length': raw.byteLength,
          'Cache-Control': 'no-store'
        })
        res.end(Buffer.from(raw))
        return
      }

      const docMatch = /^\/api\/v1\/books\/([^/]+)$/.exec(pathname)
      if (method === 'PUT' && docMatch) {
        const raw = await readRawBody(req, MERIDIAN_LIMITS.zipBytes)
        const bytes = new Uint8Array(raw.buffer, raw.byteOffset, raw.byteLength)
        const parsed = await readMeridianBook(bytes)
        const saved = this.bookCopies.save(bytes, parsed)
        this.store.state.tombstones = this.store.state.tombstones.filter((t) => t.documentId !== saved.documentId)
        this.store.saveState()
        const summary: SyncBookSummary = {
          documentId: saved.documentId,
          title: saved.name,
          revision: saved.revision,
          manifestSha256: saved.manifestHash ?? saved.id,
          parentManifestSha256: saved.parentManifestSha256 ?? null,
          updatedAtMs: Date.parse(saved.savedAt) || Date.now(),
          distanceM: saved.distanceM,
          waypointCount: saved.waypointCount,
          deleted: false
        }
        this.broadcast({ type: 'index-changed', summary }, device.deviceId)
        this.onEvent?.({ type: 'book-updated', summary, sourceDeviceId: device.deviceId })
        sendJson(res, 200, summary)
        return
      }

      if (method === 'DELETE' && docMatch) {
        const docId = decodeURIComponent(docMatch[1])
        const existing = this.buildBookIndex().find((b) => b.documentId === docId)
        const tomb: Tombstone = {
          documentId: docId,
          manifestSha256: existing?.manifestSha256 ?? '0'.repeat(64),
          revision: (existing?.revision ?? 0) + 1,
          title: existing?.title ?? '',
          deletedAtMs: Date.now()
        }
        this.store.state.tombstones = [...this.store.state.tombstones.filter((t) => t.documentId !== docId), tomb]
        this.store.saveState()
        this.broadcast({ type: 'index-changed', documentId: docId, deleted: true }, device.deviceId)
        this.onEvent?.({ type: 'book-deleted', documentId: docId })
        sendJson(res, 200, { ok: true })
        return
      }

      sendJson(res, 404, { error: 'Not found' })
    } catch (err) {
      const msg = (err as Error).message
      if (msg === 'PAYLOAD_TOO_LARGE') sendJson(res, 413, { error: '文件超过 16 MiB 上限' })
      else sendJson(res, 400, { error: msg || '请求无效' })
    }
  }

  private handleUpgrade(req: IncomingMessage, socket: Socket, _head: Buffer): void {
    if (req.headers.origin || !isTrustedSyncRemote(req.socket.remoteAddress)) {
      socket.write('HTTP/1.1 403 Forbidden\r\n\r\n')
      socket.destroy()
      return
    }
    const url = new URL(req.url ?? '/', 'https://localhost')
    if (url.pathname !== '/api/v1/ws') {
      socket.write('HTTP/1.1 404 Not Found\r\n\r\n')
      socket.destroy()
      return
    }
    const device = this.pairing.authenticate(req)
    const wsKey = req.headers['sec-websocket-key']
    if (!device || typeof wsKey !== 'string') {
      socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n')
      socket.destroy()
      return
    }
    const accept = crypto
      .createHash('sha1')
      .update(`${wsKey}258EAFA5-E914-47DA-95CA-C5AB0DC85B11`)
      .digest('base64')
    socket.write(
      `HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${accept}\r\n\r\n`
    )
    const client: ActiveWsClient = {
      socket,
      deviceId: device.deviceId,
      send(msg: unknown) {
        if (!socket.destroyed) socket.write(wsEncodeFrame(0x1, Buffer.from(JSON.stringify(msg), 'utf8')))
      },
      close() {
        if (!socket.destroyed) {
          try { socket.write(wsEncodeFrame(0x8, Buffer.alloc(0))) } catch { /* ignore */ }
          socket.destroy()
        }
      }
    }
    this.wsClients.add(client)
    this.onEvent?.({ type: 'devices-changed', devices: this.getStatus().devices })
    socket.on('data', (chunk: Buffer) => {
      if (chunk.length >= 2) {
        const opcode = chunk[0] & 0x0f
        if (opcode === 0x8) {
          client.close()
        } else if (opcode === 0x9) {
          socket.write(wsEncodeFrame(0xa, Buffer.alloc(0)))
        }
      }
    })
    const cleanup = () => {
      if (this.wsClients.delete(client)) {
        this.onEvent?.({ type: 'devices-changed', devices: this.getStatus().devices })
      }
    }
    socket.on('close', cleanup)
    socket.on('error', cleanup)
    client.send({ type: 'hello', deviceId: this.store.state.deviceId, deviceName: this.store.state.deviceName })
  }
}
