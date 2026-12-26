import crypto from 'node:crypto'
import fs from 'node:fs'
import https from 'node:https'
import os from 'node:os'
import path from 'node:path'
import { afterEach, describe, expect, it } from 'vitest'
import { GeoPackageStore } from '../main/db/geopackage'
import { BookCopiesStore } from '../main/io/book-copies'
import {
  DeviceSyncManager,
  MAX_RIDE_UPLOAD_BYTES,
  createGeoPackageRideSyncProvider
} from '../main/io/sync'
import { parsePairingUri } from '../shared/sync-protocol'
import { Encoder, Profile } from '@garmin/fitsdk'

const tempDirs: string[] = []
function makeTempDir(prefix: string): string {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), prefix))
  tempDirs.push(dir)
  return dir
}

afterEach(() => {
  while (tempDirs.length > 0) {
    const dir = tempDirs.pop()!
    fs.rmSync(dir, { recursive: true, force: true })
  }
})

function httpsRequest(
  port: number,
  method: string,
  reqPath: string,
  opts: {
    headers?: Record<string, string>
    body?: Buffer | string
  } = {}
): Promise<{ status: number; json: Record<string, unknown> }> {
  return new Promise((resolve, reject) => {
    const req = https.request(
      {
        host: '127.0.0.1',
        port,
        path: reqPath,
        method,
        rejectUnauthorized: false,
        headers: opts.headers
      },
      (res) => {
        const chunks: Buffer[] = []
        res.on('data', (c: Buffer) => chunks.push(c))
        res.on('end', () => {
          const text = Buffer.concat(chunks).toString('utf8')
          try {
            resolve({ status: res.statusCode ?? 0, json: text ? JSON.parse(text) : {} })
          } catch {
            resolve({ status: res.statusCode ?? 0, json: { raw: text } })
          }
        })
      }
    )
    req.on('error', reject)
    if (opts.body !== undefined) req.write(opts.body)
    req.end()
  })
}

const SAMPLE_GPX = `<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" creator="test">
  <trk><name>Shanghai Ride</name><trkseg>
    <trkpt lat="31.2300" lon="121.4700"><ele>10</ele><time>2026-12-20T01:00:00Z</time></trkpt>
    <trkpt lat="31.2350" lon="121.4750"><ele>14</ele><time>2026-12-20T01:02:00Z</time></trkpt>
    <trkpt lat="31.2400" lon="121.4800"><ele>12</ele><time>2026-12-20T01:04:00Z</time></trkpt>
    <trkpt lat="31.2450" lon="121.4850"><ele>18</ele><time>2026-12-20T01:06:00Z</time></trkpt>
  </trkseg></trk>
</gpx>`

const SAMPLE_TCX = `<?xml version="1.0" encoding="UTF-8"?>
<TrainingCenterDatabase xmlns="http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2">
  <Activities><Activity Sport="Biking"><Id>2026-12-21T02:00:00Z</Id>
    <Lap StartTime="2026-12-21T02:00:00Z"><Track>
      <Trackpoint><Time>2026-12-21T02:00:00Z</Time><Position><LatitudeDegrees>31.2100</LatitudeDegrees><LongitudeDegrees>121.4400</LongitudeDegrees></Position><AltitudeMeters>8</AltitudeMeters></Trackpoint>
      <Trackpoint><Time>2026-12-21T02:02:00Z</Time><Position><LatitudeDegrees>31.2180</LatitudeDegrees><LongitudeDegrees>121.4480</LongitudeDegrees></Position><AltitudeMeters>12</AltitudeMeters></Trackpoint>
    </Track></Lap>
  </Activity></Activities>
</TrainingCenterDatabase>`

function makeSampleFit(): Buffer {
  const enc = new Encoder()
  const base = new Date('2026-12-22T03:00:00Z')
  enc.writeMesg({
    mesgNum: Profile.MesgNum.FILE_ID,
    type: 'activity',
    manufacturer: 'garmin',
    product: 1,
    timeCreated: base
  } as never)
  for (let i = 0; i < 4; i++) {
    const latDeg = 31.25 + i * 0.005
    const lonDeg = 121.49 + i * 0.005
    enc.writeMesg({
      mesgNum: Profile.MesgNum.RECORD,
      timestamp: new Date(base.getTime() + i * 60_000),
      positionLat: Math.round((latDeg * 2147483648) / 180),
      positionLong: Math.round((lonDeg * 2147483648) / 180),
      altitude: 10 + i * 2
    } as never)
  }
  enc.writeMesg({
    mesgNum: Profile.MesgNum.SESSION,
    startTime: base,
    totalElapsedTime: 180,
    totalDistance: 2800
  } as never)
  return Buffer.from(enc.close())
}

describe('M4 desktop ride sync receiver', () => {
  it('supports GET index, PUT FIT/GPX/TCX, idempotent dedup, privacy clipping, 400/401/413 guards', async () => {
    const dir = makeTempDir('meridian-ride-sync-')
    const gpkgPath = path.join(dir, 'footprints.gpkg')
    const store = new GeoPackageStore()
    await store.openOrCreate(gpkgPath)
    // Privacy zone centered right on the first point of SAMPLE_GPX (31.2300, 121.4700), 600 m radius
    store.savePrivacyZone({
      zoneId: 'home',
      name: 'Home',
      shapeType: 'circle',
      coordinates: [[121.47, 31.23]],
      radiusM: 600,
      exitGates: [],
      enabled: true,
      createdAt: '2026-12-20T00:00:00Z'
    })

    const bookCopies = new BookCopiesStore(path.join(dir, 'copies'))
    const events: string[] = []
    const mgr = new DeviceSyncManager({
      dataDir: path.join(dir, 'sync'),
      bookCopies,
      bindAddress: '127.0.0.1',
      port: 0,
      enableMdns: false,
      enableUdp: false,
      rideSync: createGeoPackageRideSyncProvider(store, path.join(dir, 'sync', 'rides')),
      onEvent: (ev) => { events.push(ev.type) }
    })

    try {
      await mgr.start()
      const status = mgr.getStatus()
      const port = status.port!
      const session = await mgr.startPairingSession()
      const parsed = parsePairingUri(session.pairingUri)!
      const pairRes = await httpsRequest(port, 'POST', '/api/v1/pair', {
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ pairToken: parsed.pairToken, deviceId: 'phone-1', deviceName: 'Test Phone' })
      })
      expect(pairRes.status).toBe(200)
      const token = String(pairRes.json.authToken)
      const auth = { Authorization: `Bearer ${token}` }

      // 401 without auth
      const unauth = await httpsRequest(port, 'GET', '/api/v1/rides/index')
      expect(unauth.status).toBe(401)

      // 403 on browser Origin header (CORS guard)
      const cors = await httpsRequest(port, 'GET', '/api/v1/rides/index', {
        headers: { ...auth, Origin: 'https://evil.example' }
      })
      expect(cors.status).toBe(403)

      // Empty index initially
      const idx0 = await httpsRequest(port, 'GET', '/api/v1/rides/index', { headers: auth })
      expect(idx0.status).toBe(200)
      expect(idx0.json.rides).toEqual([])

      // Upload GPX -> clipped by privacy zone
      const gpxBuf = Buffer.from(SAMPLE_GPX, 'utf8')
      const gpxSha = crypto.createHash('sha256').update(gpxBuf).digest('hex')
      const upGpx = await httpsRequest(port, 'PUT', '/api/v1/rides/ride-gpx-1', {
        headers: {
          ...auth,
          'Content-Type': 'application/octet-stream',
          'X-Meridian-Format': 'gpx',
          'X-Meridian-Sha256': gpxSha
        },
        body: gpxBuf
      })
      expect(upGpx.status).toBe(200)
      expect(upGpx.json.duplicate).toBe(false)
      expect(Number(upGpx.json.clippedSegments)).toBeGreaterThanOrEqual(1)

      // Verify desktop privacy clipping actually removed the home center point from the stored segment!
      const segs = store.listSegments()
      expect(segs.length).toBeGreaterThanOrEqual(1)
      const firstCoord = segs[0].coordinates[0]
      expect(Math.hypot(firstCoord[0] - 121.47, firstCoord[1] - 31.23)).toBeGreaterThan(0.004)

      // Re-uploading same GPX returns 200 duplicate: true
      const dupGpx = await httpsRequest(port, 'PUT', '/api/v1/rides/ride-gpx-1', {
        headers: {
          ...auth,
          'Content-Type': 'application/octet-stream',
          'X-Meridian-Format': 'gpx',
          'X-Meridian-Sha256': gpxSha
        },
        body: gpxBuf
      })
      expect(dupGpx.status).toBe(200)
      expect(dupGpx.json.duplicate).toBe(true)

      // SHA mismatch -> 400
      const badSha = await httpsRequest(port, 'PUT', '/api/v1/rides/ride-bad-sha', {
        headers: {
          ...auth,
          'Content-Type': 'application/octet-stream',
          'X-Meridian-Format': 'gpx',
          'X-Meridian-Sha256': '0'.repeat(64)
        },
        body: gpxBuf
      })
      expect(badSha.status).toBe(400)

      // Declared > 50 MB -> 413
      const tooBig = await httpsRequest(port, 'PUT', '/api/v1/rides/ride-huge', {
        headers: {
          ...auth,
          'Content-Type': 'application/octet-stream',
          'Content-Length': String(MAX_RIDE_UPLOAD_BYTES + 1),
          'X-Meridian-Format': 'fit',
          'X-Meridian-Sha256': 'a'.repeat(64)
        }
      })
      expect(tooBig.status).toBe(413)

      // Upload TCX
      const tcxBuf = Buffer.from(SAMPLE_TCX, 'utf8')
      const tcxSha = crypto.createHash('sha256').update(tcxBuf).digest('hex')
      const upTcx = await httpsRequest(port, 'PUT', '/api/v1/rides/ride-tcx-1', {
        headers: {
          ...auth,
          'Content-Type': 'application/octet-stream',
          'X-Meridian-Format': 'tcx',
          'X-Meridian-Sha256': tcxSha
        },
        body: tcxBuf
      })
      expect(upTcx.status).toBe(200)
      expect(upTcx.json.duplicate).toBe(false)

      // Upload FIT
      const fitBuf = makeSampleFit()
      const fitSha = crypto.createHash('sha256').update(fitBuf).digest('hex')
      const upFit = await httpsRequest(port, 'PUT', '/api/v1/rides/ride-fit-1', {
        headers: {
          ...auth,
          'Content-Type': 'application/octet-stream',
          'X-Meridian-Format': 'fit',
          'X-Meridian-Sha256': fitSha
        },
        body: fitBuf
      })
      expect(upFit.status).toBe(200)
      expect(upFit.json.duplicate).toBe(false)

      // Index now contains all 3 archived rides
      const idxFinal = await httpsRequest(port, 'GET', '/api/v1/rides/index', { headers: auth })
      expect(idxFinal.status).toBe(200)
      expect((idxFinal.json.rides as unknown[]).length).toBe(3)
      expect(events).toContain('ride-received')
    } finally {
      await mgr.stop()
    }
  })
})
