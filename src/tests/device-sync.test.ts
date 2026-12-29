import crypto from 'node:crypto'
import fs from 'node:fs'
import https from 'node:https'
import os from 'node:os'
import path from 'node:path'
import { afterEach, describe, expect, it } from 'vitest'
import {
  buildPairingUri,
  parsePairingUri,
  reconcileSyncIndex,
  type SyncBookSummary
} from '../shared/sync-protocol'
import { BookCopiesStore } from '../main/io/book-copies'
import { DeviceSyncManager, generateSelfSignedSyncCert } from '../main/io/device-sync'
import { writeMeridianBook } from '../main/io/meridian-book'

const tempDirs: string[] = []
function makeTempDir(): string {
  const d = fs.mkdtempSync(path.join(os.tmpdir(), 'meridian-sync-test-'))
  tempDirs.push(d)
  return d
}

afterEach(() => {
  while (tempDirs.length > 0) {
    const d = tempDirs.pop()!
    fs.rmSync(d, { recursive: true, force: true })
  }
})

function httpsRequest(
  port: number,
  method: string,
  reqPath: string,
  headers: Record<string, string>,
  body?: Buffer | string,
  expectedSha256?: string
): Promise<{ status: number; body: Buffer; text: string }> {
  return new Promise((resolve, reject) => {
    const req = https.request(
      {
        hostname: '127.0.0.1',
        port,
        method,
        path: reqPath,
        headers,
        rejectUnauthorized: false,
        checkServerIdentity: (_host, cert) => {
          if (!expectedSha256) return undefined
          const actual = crypto.createHash('sha256').update(cert.raw).digest('hex').toLowerCase()
          return actual === expectedSha256.toLowerCase() ? undefined : new Error('cert pin mismatch')
        }
      },
      (res) => {
        const chunks: Buffer[] = []
        res.on('data', (c: Buffer) => chunks.push(c))
        res.on('end', () => {
          const buf = Buffer.concat(chunks)
          resolve({ status: res.statusCode ?? 0, body: buf, text: buf.toString('utf8') })
        })
      }
    )
    req.on('error', reject)
    if (body) req.write(body)
    req.end()
  })
}

function makeSummary(overrides: Partial<SyncBookSummary>): SyncBookSummary {
  return {
    documentId: 'doc_1',
    title: '测试路线',
    revision: 1,
    manifestSha256: 'a'.repeat(64),
    parentManifestSha256: null,
    updatedAtMs: 1000,
    distanceM: 5000,
    waypointCount: 2,
    deleted: false,
    ...overrides
  }
}

describe('sync-protocol', () => {
  it('round-trips pairing URI and rejects malformed inputs', () => {
    const uri = buildPairingUri({
      v: 1,
      deviceId: 'desk_abc123',
      name: 'My PC',
      hosts: ['192.168.1.10', '100.64.0.2'],
      port: 48443,
      certSha256: 'ab'.repeat(32),
      pairToken: '0123456789abcdef0123456789abcdef'
    })
    const parsed = parsePairingUri(uri)
    expect(parsed).toEqual({
      v: 1,
      deviceId: 'desk_abc123',
      name: 'My PC',
      hosts: ['192.168.1.10', '100.64.0.2'],
      port: 48443,
      certSha256: 'ab'.repeat(32),
      pairToken: '0123456789abcdef0123456789abcdef'
    })
    expect(parsePairingUri('https://example.com')).toBeNull()
    expect(parsePairingUri(uri.replace('v=1', 'v=2'))).toBeNull()
    expect(parsePairingUri(uri.replace('ab'.repeat(32), 'bad'))).toBeNull()
  })

  it('reconciles skip, fast-forward pull/push, delete, and conflict branches', () => {
    const local = [
      makeSummary({ documentId: 'same', revision: 2, manifestSha256: '1'.repeat(64) }),
      makeSummary({ documentId: 'local_only', revision: 1, manifestSha256: '2'.repeat(64) }),
      makeSummary({ documentId: 'ff_remote', revision: 1, manifestSha256: '3'.repeat(64) }),
      makeSummary({ documentId: 'ff_local', revision: 2, manifestSha256: '4'.repeat(64), parentManifestSha256: '5'.repeat(64) }),
      makeSummary({ documentId: 'conflict', revision: 2, manifestSha256: '6'.repeat(64), parentManifestSha256: '0'.repeat(64) }),
      makeSummary({ documentId: 'del_remote', revision: 1, manifestSha256: '7'.repeat(64), updatedAtMs: 100 })
    ]
    const remote = [
      makeSummary({ documentId: 'same', revision: 2, manifestSha256: '1'.repeat(64) }),
      makeSummary({ documentId: 'remote_only', revision: 1, manifestSha256: '8'.repeat(64) }),
      makeSummary({ documentId: 'ff_remote', revision: 2, manifestSha256: '9'.repeat(64), parentManifestSha256: '3'.repeat(64) }),
      makeSummary({ documentId: 'ff_local', revision: 1, manifestSha256: '5'.repeat(64) }),
      makeSummary({ documentId: 'conflict', revision: 2, manifestSha256: 'a'.repeat(64), parentManifestSha256: '0'.repeat(64) }),
      makeSummary({ documentId: 'del_remote', revision: 1, manifestSha256: '7'.repeat(64), deleted: true, updatedAtMs: 200 })
    ]
    const map = new Map(reconcileSyncIndex(local, remote).map((a) => [a.documentId, a.kind]))
    expect(map.get('same')).toBe('SKIP')
    expect(map.get('local_only')).toBe('PUSH')
    expect(map.get('remote_only')).toBe('PULL')
    expect(map.get('ff_remote')).toBe('PULL')
    expect(map.get('ff_local')).toBe('PUSH')
    expect(map.get('conflict')).toBe('CONFLICT')
    expect(map.get('del_remote')).toBe('DELETE_LOCAL')
  })
})

describe('DeviceSyncManager', () => {
  it('generates a valid ECDSA P-256 self-signed X.509 certificate', () => {
    const { certPem, keyPem, certSha256 } = generateSelfSignedSyncCert('Meridian Sync Test')
    expect(certPem).toContain('BEGIN CERTIFICATE')
    expect(keyPem).toContain('BEGIN PRIVATE KEY')
    expect(certSha256).toMatch(/^[0-9a-f]{64}$/)
    const parsed = new crypto.X509Certificate(certPem)
    expect(parsed.subject).toContain('CN=Meridian Sync Test')
  })

  it('pairs once over pinned TLS, rejects CORS and reused token, and syncs .meridian books', async () => {
    const base = makeTempDir()
    const copies = new BookCopiesStore(path.join(base, 'copies'))
    const sync = new DeviceSyncManager({
      dataDir: path.join(base, 'sync'),
      bookCopies: copies,
      bindAddress: '127.0.0.1',
      port: 0,
      enableMdns: false
    })
    await sync.start()
    try {
      const port = sync.port!
      const session = await sync.startPairingSession()
      const parsedUri = parsePairingUri(session.pairingUri)!
      expect(parsedUri.certSha256).toBe(sync.fingerprint)

      // CORS Origin must be rejected
      const corsRes = await httpsRequest(port, 'GET', '/api/v1/status', { Origin: 'https://evil.example' }, undefined, sync.fingerprint)
      expect(corsRes.status).toBe(403)

      // Unauthenticated request rejected
      const unauthRes = await httpsRequest(port, 'GET', '/api/v1/books', {}, undefined, sync.fingerprint)
      expect(unauthRes.status).toBe(401)

      // Pair with single-use token
      const pairBody = JSON.stringify({ pairToken: parsedUri.pairToken, deviceId: 'mob_1', deviceName: 'Pixel Test' })
      const pairRes = await httpsRequest(port, 'POST', '/api/v1/pair', { 'Content-Type': 'application/json' }, pairBody, sync.fingerprint)
      expect(pairRes.status).toBe(200)
      const { authToken } = JSON.parse(pairRes.text) as { authToken: string }
      expect(authToken.length).toBeGreaterThanOrEqual(32)

      // Reusing single-use token must fail
      const reuseRes = await httpsRequest(port, 'POST', '/api/v1/pair', { 'Content-Type': 'application/json' }, pairBody, sync.fingerprint)
      expect(reuseRes.status).toBe(401)

      // Upload a real .meridian v1 book
      const built = await writeMeridianBook({
        name: '同步样本',
        waypoints: [
          { id: 'w0', lon: 115.86, lat: 28.68, label: '起' },
          { id: 'w1', lon: 115.88, lat: 28.69, label: '终' }
        ],
        legs: [
          {
            leg: {
              id: 'l0',
              fromIndex: 0,
              toIndex: 1,
              fromWaypointId: 'w0',
              toWaypointId: 'w1',
              mode: 'cycle-main',
              coordinates: [[115.86, 28.68, 20], [115.88, 28.69, 25]],
              distanceM: 2200,
              ascentM: 5,
              descentM: 0,
              parts: [{ startIndex: 0, endIndex: 1, source: 'local-brouter' }],
              risks: []
            }
          }
        ],
        cuePoints: []
      })

      const authHeaders = { Authorization: `Bearer ${authToken}` }
      const putRes = await httpsRequest(
        port,
        'PUT',
        `/api/v1/books/${encodeURIComponent(built.origin.documentId)}`,
        { ...authHeaders, 'Content-Type': 'application/vnd.meridian.route+zip' },
        Buffer.from(built.bytes),
        sync.fingerprint
      )
      expect(putRes.status).toBe(200)
      const uploaded = JSON.parse(putRes.text) as SyncBookSummary
      expect(uploaded.documentId).toBe(built.origin.documentId)
      expect(uploaded.title).toBe('同步样本')

      // List index and download exact bytes back
      const idxRes = await httpsRequest(port, 'GET', '/api/v1/books', authHeaders, undefined, sync.fingerprint)
      expect(idxRes.status).toBe(200)
      const { books } = JSON.parse(idxRes.text) as { books: SyncBookSummary[] }
      expect(books).toHaveLength(1)

      const dlRes = await httpsRequest(
        port,
        'GET',
        `/api/v1/books/${encodeURIComponent(uploaded.documentId)}/${uploaded.manifestSha256}`,
        authHeaders,
        undefined,
        sync.fingerprint
      )
      expect(dlRes.status).toBe(200)
      expect(dlRes.body.equals(Buffer.from(built.bytes))).toBe(true)

      // Persisted paired device list survives restart so desktop auto-starts silently
      const reloaded = new DeviceSyncManager({
        dataDir: path.join(base, 'sync'),
        bookCopies: copies,
        bindAddress: '127.0.0.1',
        port: 0,
        enableMdns: false
      })
      expect(reloaded.isRunning).toBe(false)
      expect(reloaded.getStatus().devices.map((d) => d.deviceId)).toEqual(['mob_1'])
      await reloaded.start()
      expect(reloaded.isRunning).toBe(true)
      await reloaded.stop()

      // Unpair revokes access immediately
      expect(sync.unpairDevice('mob_1')).toBe(true)
      const afterUnpair = await httpsRequest(port, 'GET', '/api/v1/books', authHeaders, undefined, sync.fingerprint)
      expect(afterUnpair.status).toBe(401)
    } finally {
      await sync.stop()
    }
  })
})

it('delivers a Strava app only to the explicitly selected paired phone and only once', async () => {
  const base = makeTempDir()
  const sync = new DeviceSyncManager({
    dataDir: path.join(base, 'sync'), bookCopies: new BookCopiesStore(path.join(base, 'copies')),
    bindAddress: '127.0.0.1', port: 0, enableMdns: false, enableUdp: false
  })
  await sync.start()
  try {
    const port = sync.port!
    async function pair(deviceId: string) {
      const session = await sync.startPairingSession()
      const pairToken = parsePairingUri(session.pairingUri)!.pairToken
      const response = await httpsRequest(port, 'POST', '/api/v1/pair', {},
        JSON.stringify({ pairToken, deviceId, deviceName: deviceId }), sync.fingerprint)
      return { Authorization: 'Bearer ' + JSON.parse(response.text).authToken }
    }
    const first = await pair('phone-a')
    const other = await pair('phone-b')
    const app = { clientId: '77', secret: 'fixture-only' }
    expect(sync.offerStravaApp('phone-b', app)).toBe(false)
    const offer = new Promise<string>((resolve, reject) => {
      const req = https.request({
        hostname: '127.0.0.1', port, path: '/api/v1/ws', rejectUnauthorized: false,
        headers: { ...first, Upgrade: 'websocket', Connection: 'Upgrade',
          'Sec-WebSocket-Key': crypto.randomBytes(16).toString('base64') }
      })
      req.on('error', reject)
      req.on('upgrade', (res, socket) => {
        const cert = (res.socket as import('node:tls').TLSSocket).getPeerCertificate()
        if (crypto.createHash('sha256').update(cert.raw).digest('hex') !== sync.fingerprint) {
          socket.destroy()
          reject(new Error('Test certificate pin mismatch'))
          return
        }
        let bytes = ''
        socket.on('data', chunk => {
          bytes += chunk.toString()
          const key = bytes.match(/"type":"strava-app","key":"([a-f0-9]+)"/)?.[1]
          if (key) {
            socket.destroy()
            if (bytes.includes(app.secret)) reject(new Error('Secret in notification'))
            else resolve(key)
          }
        })
        if (!sync.offerStravaApp('phone-a', app)) reject(new Error('Device unavailable'))
      })
      req.end()
    })
    const body = JSON.stringify({ key: await offer })
    const take = (headers: Record<string, string>) =>
      httpsRequest(port, 'POST', '/api/v1/strava/app', headers, body, sync.fingerprint)
    expect((await take({})).status).toBe(401)
    expect((await take(other)).status).toBe(404)
    expect(JSON.parse((await take(first)).text)).toEqual(app)
    expect((await take(first)).status).toBe(404)
    expect(JSON.stringify(sync.getStatus())).not.toContain(app.secret)
  } finally { await sync.stop() }
})
