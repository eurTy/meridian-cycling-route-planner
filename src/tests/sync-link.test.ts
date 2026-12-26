import crypto from 'node:crypto'
import fs from 'node:fs'
import https from 'node:https'
import net from 'node:net'
import os from 'node:os'
import path from 'node:path'
import { afterEach, describe, expect, it } from 'vitest'
import { BookCopiesStore } from '../main/io/book-copies'
import {
  DeviceSyncManager,
  FIREWALL_RULE_PROFILE,
  FIREWALL_RULE_TCP,
  FIREWALL_RULE_UDP,
  SYNC_PORTS,
  UDP_PROBE_QUERY,
  buildFirewallFixCommand,
  buildUdpDiscoveryResponse,
  resolveCandidatePorts
} from '../main/io/device-sync'
import { SYNC_PROTOCOL_VERSION } from '../shared/sync-protocol'

const tempDirs: string[] = []
function makeTempDir(): string {
  const d = fs.mkdtempSync(path.join(os.tmpdir(), 'meridian-sync-link-'))
  tempDirs.push(d)
  return d
}

afterEach(() => {
  while (tempDirs.length > 0) {
    const d = tempDirs.pop()!
    fs.rmSync(d, { recursive: true, force: true })
  }
})

function occupyPort(port: number, host = '127.0.0.1'): Promise<net.Server> {
  return new Promise((resolve, reject) => {
    const s = net.createServer()
    s.once('error', reject)
    s.listen(port, host, () => resolve(s))
  })
}

function closeServer(server: net.Server): Promise<void> {
  return new Promise((resolve) => server.close(() => resolve()))
}

function httpsGetJson(
  port: number,
  reqPath: string,
  headers: Record<string, string>,
  expectedSha256: string
): Promise<{ status: number; data: Record<string, unknown> }> {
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
          const actual = crypto.createHash('sha256').update(cert.raw).digest('hex').toLowerCase()
          return actual === expectedSha256.toLowerCase() ? undefined : new Error('cert pin mismatch')
        }
      },
      (res) => {
        const chunks: Buffer[] = []
        res.on('data', (c: Buffer) => chunks.push(c))
        res.on('end', () => {
          resolve({
            status: res.statusCode ?? 0,
            data: JSON.parse(Buffer.concat(chunks).toString('utf8')) as Record<string, unknown>
          })
        })
      }
    )
    req.on('error', reject)
    req.end()
  })
}

describe('M1 fixed port & persistence', () => {
  it('resolveCandidatePorts puts valid lastPort first without duplicates', () => {
    expect(resolveCandidatePorts(undefined)).toEqual([...SYNC_PORTS])
    expect(resolveCandidatePorts(48444)).toEqual([48444, 48443, 48445, 48446, 48447])
    expect(resolveCandidatePorts(9999)).toEqual([...SYNC_PORTS])
  })

  it('falls forward from 48443 to 48444 on EADDRINUSE and reuses lastPort on restart', async () => {
    const base = makeTempDir()
    const dataDir = path.join(base, 'sync')
    const copies = new BookCopiesStore(path.join(base, 'copies'))
    const blocker = await occupyPort(48443)
    const manager1 = new DeviceSyncManager({
      dataDir,
      bookCopies: copies,
      bindAddress: '127.0.0.1',
      enableMdns: false,
      enableUdp: false
    })
    try {
      await manager1.start()
      expect(manager1.port).toBe(48444)
      expect(manager1.port).not.toBe(0)
      await manager1.stop()

      const saved = JSON.parse(fs.readFileSync(path.join(dataDir, 'sync-state.json'), 'utf8')) as { lastPort?: number }
      expect(saved.lastPort).toBe(48444)
    } finally {
      await manager1.stop()
      await closeServer(blocker)
    }

    // After blocker releases 48443, next launch should reuse lastPort=48444.
    const manager2 = new DeviceSyncManager({
      dataDir,
      bookCopies: copies,
      bindAddress: '127.0.0.1',
      enableMdns: false,
      enableUdp: false
    })
    try {
      await manager2.start()
      expect(manager2.port).toBe(48444)
    } finally {
      await manager2.stop()
    }
  })

  it('never uses port 0 under production default options', async () => {
    const base = makeTempDir()
    const copies = new BookCopiesStore(path.join(base, 'copies'))
    const manager = new DeviceSyncManager({
      dataDir: path.join(base, 'sync'),
      bookCopies: copies,
      bindAddress: '127.0.0.1',
      enableMdns: false,
      enableUdp: false
    })
    try {
      await manager.start()
      expect(SYNC_PORTS).toContain(manager.port)
      expect(manager.port).toBeGreaterThan(0)
    } finally {
      await manager.stop()
    }
  })
})

describe('M1 UDP discovery responder & /api/v1/status', () => {
  const sampleIfaces = [
    { name: 'Wi-Fi', address: '192.168.71.10', netmask: '255.255.255.0', cidr: '192.168.71.0/24', virtual: false }
  ]

  it('replies with v/deviceId/port/name to trusted LAN remote and omits cert/token', () => {
    const reply = buildUdpDiscoveryResponse({
      message: Buffer.from(UDP_PROBE_QUERY, 'ascii'),
      remoteIp: '192.168.71.42',
      deviceId: 'desk_test01',
      deviceName: 'Rider PC',
      port: 48443,
      interfaces: sampleIfaces,
      allowLoopback: false
    })
    expect(reply).not.toBeNull()
    const parsed = JSON.parse(reply!.toString('utf8')) as Record<string, unknown>
    expect(parsed).toEqual({
      v: 1,
      deviceId: 'desk_test01',
      port: 48443,
      name: 'Rider PC'
    })
    expect(parsed).not.toHaveProperty('cert')
    expect(parsed).not.toHaveProperty('certSha256')
    expect(parsed).not.toHaveProperty('token')
    expect(parsed).not.toHaveProperty('authToken')
  })

  it('ignores public remote addresses like 8.8.8.8 and malformed queries', () => {
    expect(buildUdpDiscoveryResponse({
      message: Buffer.from(UDP_PROBE_QUERY, 'ascii'),
      remoteIp: '8.8.8.8',
      deviceId: 'desk_test01',
      deviceName: 'Rider PC',
      port: 48443,
      interfaces: sampleIfaces,
      allowLoopback: false
    })).toBeNull()

    expect(buildUdpDiscoveryResponse({
      message: Buffer.from('OTHER?', 'ascii'),
      remoteIp: '192.168.71.42',
      deviceId: 'desk_test01',
      deviceName: 'Rider PC',
      port: 48443,
      interfaces: sampleIfaces,
      allowLoopback: false
    })).toBeNull()
  })

  it('/api/v1/status returns bound port and protocol version 1', async () => {
    const base = makeTempDir()
    const copies = new BookCopiesStore(path.join(base, 'copies'))
    const sync = new DeviceSyncManager({
      dataDir: path.join(base, 'sync'),
      bookCopies: copies,
      bindAddress: '127.0.0.1',
      port: 0,
      enableMdns: false,
      enableUdp: false
    })
    await sync.start()
    try {
      const port = sync.port!
      const session = await sync.startPairingSession()
      const pairToken = new URL(session.pairingUri).searchParams.get('pairToken')!
      const pairRes = await new Promise<{ authToken: string }>((resolve, reject) => {
        const payload = Buffer.from(JSON.stringify({ pairToken, deviceId: 'mob_1', deviceName: 'Phone' }), 'utf8')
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
            res.on('end', () => resolve(JSON.parse(Buffer.concat(chunks).toString('utf8')) as { authToken: string }))
          }
        )
        req.on('error', reject)
        req.write(payload)
        req.end()
      })

      const status = await httpsGetJson(
        port,
        '/api/v1/status',
        { Authorization: `Bearer ${pairRes.authToken}` },
        sync.fingerprint
      )
      expect(status.status).toBe(200)
      expect(status.data.port).toBe(port)
        expect(status.data.protocol).toBe(SYNC_PROTOCOL_VERSION)
    } finally {
      await sync.stop()
    }
  })

  it('builds profile=any firewall commands removing legacy rules', () => {
    const cmd = buildFirewallFixCommand()
    expect(cmd).toContain(`name="${FIREWALL_RULE_TCP}" dir=in action=allow protocol=TCP localport=48443-48447 profile=any`)
    expect(cmd).toContain(`name="${FIREWALL_RULE_UDP}" dir=in action=allow protocol=UDP localport=48450 profile=any`)
    expect(cmd).toContain('delete rule name="Meridian Sync TCP"')
    expect(cmd).toContain('delete rule name="Meridian Sync UDP"')
    expect(FIREWALL_RULE_PROFILE).toBe('any')
  })
})
