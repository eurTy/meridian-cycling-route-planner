import { afterEach, describe, expect, it, vi } from 'vitest'
import { isSameSubnet, LanTransferManager } from '../main/io/lan-transfer'
import { readMeridianBook, writeMeridianBook } from '../main/io/meridian-book'
import type { MeridianBookInput } from '../shared/meridian-book'

function makeMinimalInput(): MeridianBookInput {
  return {
    name: '局域网测试路线',
    waypoints: [
      { id: 'w0', lon: 115.86, lat: 28.68, label: '起点' },
      { id: 'w1', lon: 115.89, lat: 28.69, label: '终点' }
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
          coordinates: [
            [115.86, 28.68, 12],
            [115.89, 28.69, 20]
          ],
          distanceM: 3100,
          ascentM: 8,
          descentM: 0
        }
      }
    ],
    cuePoints: []
  }
}

describe('LAN QR transfer manager', () => {
  const manager = new LanTransferManager()

  afterEach(async () => {
    await manager.stop()
  })

  it('validates same-subnet IPv4 checks strictly', () => {
    expect(isSameSubnet('192.0.2.50', '192.0.2.189', '255.255.255.0')).toBe(true)
    expect(isSameSubnet('::ffff:192.0.2.50', '192.0.2.189', '255.255.255.0')).toBe(true)
    expect(isSameSubnet('198.51.100.50', '192.0.2.189', '255.255.255.0')).toBe(false)
    expect(isSameSubnet('203.0.113.2', '192.0.2.189', '255.255.255.0')).toBe(false)
    expect(isSameSubnet('127.0.0.1', '127.0.0.1', '255.0.0.0')).toBe(true)
  })

  it('serves QR page and .meridian download, rejects wrong token with 404, validates upload and notifies callback', async () => {
    const built = await writeMeridianBook(makeMinimalInput())
    const onReceived = vi.fn()
    const started = await manager.start({
      bookBytes: built.bytes,
      summary: built.summary,
      boundsText: built.boundsText,
      preferredAddress: '127.0.0.1',
      onReceived
    })
    expect(started.qrDataUrl.startsWith('data:image/png;base64,')).toBe(true)

    // Wrong token -> 404
    const badRes = await fetch(`http://127.0.0.1:${started.port}/t/deadbeef/book.meridian`)
    expect(badRes.status).toBe(404)

    // Valid HTML landing page
    const pageRes = await fetch(started.url)
    expect(pageRes.status).toBe(200)
    const html = await pageRes.text()
    expect(html).toContain('局域网测试路线')
    expect(pageRes.headers.get('access-control-allow-origin')).toBeNull()

    // Download .meridian
    const dlRes = await fetch(`${started.url}book.meridian`)
    expect(dlRes.status).toBe(200)
    expect(dlRes.headers.get('content-type')).toBe('application/vnd.meridian.route+zip')
    const downloaded = new Uint8Array(await dlRes.arrayBuffer())
    const opened = await readMeridianBook(downloaded)
    expect(opened.origin.documentId).toBe(built.origin.documentId)

    // Invalid upload -> 400
    const badUp = await fetch(`${started.url}upload`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/vnd.meridian.route+zip' },
      body: new Uint8Array([1, 2, 3, 4])
    })
    expect(badUp.status).toBe(400)
    expect(onReceived).not.toHaveBeenCalled()

    // Valid upload -> 200 and callback fires
    const okUp = await fetch(`${started.url}upload`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/vnd.meridian.route+zip' },
      body: Buffer.from(built.bytes)
    })
    expect(okUp.status).toBe(200)
    expect(onReceived).toHaveBeenCalledOnce()
    expect(onReceived.mock.calls[0][0].origin.documentId).toBe(built.origin.documentId)
  })

  it('auto-expires after TTL', async () => {
    const built = await writeMeridianBook(makeMinimalInput())
    const onExpired = vi.fn()
    const started = await manager.start({
      bookBytes: built.bytes,
      summary: built.summary,
      boundsText: built.boundsText,
      preferredAddress: '127.0.0.1',
      ttlMs: 120,
      onReceived: () => undefined,
      onExpired
    })
    expect(manager.isRunning).toBe(true)
    await new Promise((resolve) => setTimeout(resolve, 250))
    expect(onExpired).toHaveBeenCalledOnce()
    expect(manager.isRunning).toBe(false)
    await expect(fetch(started.url)).rejects.toThrow()
  })
})
