import crypto from 'node:crypto'
import fs from 'node:fs'
import https from 'node:https'
import os from 'node:os'
import path from 'node:path'
import { afterEach, describe, expect, it } from 'vitest'
import { BookCopiesStore } from '../main/io/book-copies'
import { DeviceSyncManager, isTrustedSyncRemote, parseByteRange } from '../main/io/device-sync'

const tempDirs: string[] = []
function makeTempDir(): string {
  const d = fs.mkdtempSync(path.join(os.tmpdir(), 'meridian-tile-relay-'))
  tempDirs.push(d)
  return d
}

afterEach(() => {
  while (tempDirs.length > 0) {
    fs.rmSync(tempDirs.pop()!, { recursive: true, force: true })
  }
})

function httpsRequest(
  port: number,
  reqPath: string,
  headers: Record<string, string>,
  expectedSha256?: string
): Promise<{ status: number; headers: Record<string, string | string[] | undefined>; body: Buffer }> {
  return new Promise((resolve, reject) => {
    const req = https.request(
      {
        hostname: '127.0.0.1',
        port,
        method: 'GET',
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
          resolve({ status: res.statusCode ?? 0, headers: res.headers, body: Buffer.concat(chunks) })
        })
      }
    )
    req.on('error', reject)
    req.end()
  })
}

async function pairClient(port: number, pairingUri: string): Promise<string> {
  const pairToken = new URL(pairingUri).searchParams.get('pairToken')!
  return new Promise((resolve, reject) => {
    const payload = Buffer.from(JSON.stringify({ pairToken, deviceId: 'mob_relay', deviceName: 'Phone' }), 'utf8')
    const req = https.request(
      {
        hostname: '127.0.0.1',
        port,
        method: 'POST',
        path: '/api/v1/pair',
        headers: { 'Content-Type': 'application/json', 'Content-Length': payload.length },
        rejectUnauthorized: false
      },
      (res) => {
        const chunks: Buffer[] = []
        res.on('data', (c: Buffer) => chunks.push(c))
        res.on('end', () => {
          const parsed = JSON.parse(Buffer.concat(chunks).toString('utf8')) as { authToken: string }
          resolve(parsed.authToken)
        })
      }
    )
    req.on('error', reject)
    req.write(payload)
    req.end()
  })
}

describe('M3 tile relay endpoint', () => {
  it('parses RFC 9110 byte ranges strictly', () => {
    expect(parseByteRange(undefined, 100)).toEqual({ kind: 'full' })
    expect(parseByteRange('bytes=10-19', 100)).toEqual({ kind: 'partial', start: 10, end: 19 })
    expect(parseByteRange('bytes=50-', 100)).toEqual({ kind: 'partial', start: 50, end: 99 })
    expect(parseByteRange('bytes=-15', 100)).toEqual({ kind: 'partial', start: 85, end: 99 })
    expect(parseByteRange('bytes=100-120', 100)).toEqual({ kind: 'invalid' })
    expect(parseByteRange('bytes=20-10', 100)).toEqual({ kind: 'invalid' })
    expect(parseByteRange('items=0-5', 100)).toEqual({ kind: 'invalid' })
  })

  it('rejects public remote addresses for sync/tile access', () => {
    const sampleIfaces = [
      { name: 'Wi-Fi', address: '192.168.71.10', netmask: '255.255.255.0', cidr: '192.168.71.0/24', virtual: false }
    ]
    expect(isTrustedSyncRemote('8.8.8.8', sampleIfaces, false)).toBe(false)
    expect(isTrustedSyncRemote('1.1.1.1', sampleIfaces, false)).toBe(false)
    expect(isTrustedSyncRemote('192.168.71.42', sampleIfaces, false)).toBe(true)
    expect(isTrustedSyncRemote('100.64.12.34', sampleIfaces, false)).toBe(true)
  })

  it('streams full tile (200), resumes Range (206), rejects invalid range (416), traversal (400), and unauth (401)', async () => {
    const base = makeTempDir()
    const tileDir = path.join(base, 'tiles')
    fs.mkdirSync(tileDir, { recursive: true })
    const sampleContent = crypto.randomBytes(128 * 1024)
    const sampleFile = path.join(tileDir, 'E120_N30.rd5')
    fs.writeFileSync(sampleFile, sampleContent)

    const copies = new BookCopiesStore(path.join(base, 'copies'))
    const sync = new DeviceSyncManager({
      dataDir: path.join(base, 'sync'),
      bookCopies: copies,
      bindAddress: '127.0.0.1',
      port: 0,
      enableMdns: false,
      enableUdp: false,
      tileRelay: {
        resolveTile: async (name) => (name === 'E120_N30.rd5' ? sampleFile : null)
      }
    })
    await sync.start()
    try {
      const port = sync.port!
      const session = await sync.startPairingSession()
      const authToken = await pairClient(port, session.pairingUri)

      // 401 without Bearer token
      const unauth = await httpsRequest(port, '/api/v1/tiles/E120_N30.rd5', {}, sync.fingerprint)
      expect(unauth.status).toBe(401)

      // 400 path traversal / invalid tile name
      const trav1 = await httpsRequest(port, '/api/v1/tiles/..%2Fsecret', { Authorization: `Bearer ${authToken}` }, sync.fingerprint)
      expect(trav1.status).toBe(400)
      const trav2 = await httpsRequest(port, '/api/v1/tiles/bad.rd5', { Authorization: `Bearer ${authToken}` }, sync.fingerprint)
      expect(trav2.status).toBe(400)

      // 200 full stream
      const full = await httpsRequest(port, '/api/v1/tiles/E120_N30.rd5', { Authorization: `Bearer ${authToken}` }, sync.fingerprint)
      expect(full.status).toBe(200)
      expect(full.headers['accept-ranges']).toBe('bytes')
      expect(Number(full.headers['content-length'])).toBe(sampleContent.length)
      expect(full.body.equals(sampleContent)).toBe(true)

      const etag = String(full.headers.etag)
      expect(etag.startsWith('"')).toBe(true)

      // 206 partial Range resume
      const partial = await httpsRequest(
        port,
        '/api/v1/tiles/E120_N30.rd5',
        { Authorization: `Bearer ${authToken}`, Range: 'bytes=1024-4095', 'If-Range': etag },
        sync.fingerprint
      )
      expect(partial.status).toBe(206)
      expect(partial.headers['content-range']).toBe(`bytes 1024-4095/${sampleContent.length}`)
      expect(partial.body.equals(sampleContent.subarray(1024, 4096))).toBe(true)

      // 416 out-of-range
      const oob = await httpsRequest(
        port,
        '/api/v1/tiles/E120_N30.rd5',
        { Authorization: `Bearer ${authToken}`, Range: `bytes=${sampleContent.length + 10}-` },
        sync.fingerprint
      )
      expect(oob.status).toBe(416)

      // 404 missing valid tile name
      const missing = await httpsRequest(port, '/api/v1/tiles/E125_N30.rd5', { Authorization: `Bearer ${authToken}` }, sync.fingerprint)
      expect(missing.status).toBe(404)
    } finally {
      await sync.stop()
    }
  })
})
