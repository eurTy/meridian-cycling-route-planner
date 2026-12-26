/**
 * @file src/main/io/sync/rides.ts
 * @description M4 手机 → 电脑单向历史骑行记录接收端点（受鉴权 + 50 MB 流式限额 + SHA-256 校验 + 桌面端隐私区裁剪）。
 * 删除语义为单向：桌面端删除足迹绝不向手机发送删除指令。
 */
import crypto from 'node:crypto'
import fs from 'node:fs'
import path from 'node:path'
import type { IncomingMessage, ServerResponse } from 'node:http'
import { computeGeodesicLengthMeters } from '../../../shared/geo'
import type { SyncEventPayload, SyncRideIndexEntry } from '../../../shared/sync-protocol'
import type { GeoPackageStore } from '../../db/geopackage'
import { clipLineByPrivacyZones } from '../privacy-clip'
import { ingestTracksIntoStore, parseFitBuffer, parseXmlTrackBuffer } from '../track-importer'

export const MAX_RIDE_UPLOAD_BYTES = 50 * 1024 * 1024

const SAFE_RIDE_ID = /^[A-Za-z0-9._-]{1,128}$/
const SHA256_HEX = /^[0-9a-f]{64}$/i
const VALID_FORMATS = new Set(['fit', 'gpx', 'tcx'])

export type RideFormat = 'fit' | 'gpx' | 'tcx'

export interface RideIngestResult {
  duplicate: boolean
  recordId: string
  fileName: string
  distanceM: number
  clippedSegments: number
}

export interface RideSyncProvider {
  listIndex(): SyncRideIndexEntry[]
  ingestRide(params: {
    id: string
    format: RideFormat
    sha256: string
    bytes: Buffer
  }): Promise<RideIngestResult>
}

function sendRideJson(res: ServerResponse, status: number, body: unknown): void {
  const buf = Buffer.from(JSON.stringify(body), 'utf8')
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': buf.length,
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff'
  })
  res.end(buf)
}

export function readBoundedStream(req: IncomingMessage, maxBytes: number): Promise<Buffer> {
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

export function handleRideIndexRequest(res: ServerResponse, provider?: RideSyncProvider): void {
  if (!provider) {
    sendRideJson(res, 200, { rides: [] })
    return
  }
  sendRideJson(res, 200, { rides: provider.listIndex() })
}

export async function handleRideUploadRequest(
  req: IncomingMessage,
  res: ServerResponse,
  rideId: string,
  sourceDeviceId: string,
  provider?: RideSyncProvider,
  onEvent?: (event: SyncEventPayload) => void
): Promise<void> {
  if (!provider) {
    sendRideJson(res, 503, { error: 'Ride sync unavailable' })
    return
  }
  if (!SAFE_RIDE_ID.test(rideId)) {
    sendRideJson(res, 400, { error: 'Invalid ride id' })
    return
  }

  const formatRaw = typeof req.headers['x-meridian-format'] === 'string'
    ? req.headers['x-meridian-format'].trim().toLowerCase()
    : ''
  if (!VALID_FORMATS.has(formatRaw)) {
    sendRideJson(res, 400, { error: 'Invalid or missing X-Meridian-Format header' })
    return
  }
  const format = formatRaw as RideFormat

  const expectedSha = typeof req.headers['x-meridian-sha256'] === 'string'
    ? req.headers['x-meridian-sha256'].trim().toLowerCase()
    : ''
  if (!SHA256_HEX.test(expectedSha)) {
    sendRideJson(res, 400, { error: 'Invalid or missing X-Meridian-Sha256 header' })
    return
  }

  const declaredLen = typeof req.headers['content-length'] === 'string'
    ? Number(req.headers['content-length'])
    : NaN
  if (Number.isFinite(declaredLen) && declaredLen > MAX_RIDE_UPLOAD_BYTES) {
    res.setHeader('Connection', 'close')
    sendRideJson(res, 413, { error: '文件超过 50 MB 上限' })
    req.destroy()
    return
  }

  let bytes: Buffer
  try {
    bytes = await readBoundedStream(req, MAX_RIDE_UPLOAD_BYTES)
  } catch (err) {
    if ((err as Error).message === 'PAYLOAD_TOO_LARGE') {
      sendRideJson(res, 413, { error: '文件超过 50 MB 上限' })
      return
    }
    sendRideJson(res, 400, { error: '读取上传数据失败' })
    return
  }

  const actualSha = crypto.createHash('sha256').update(bytes).digest('hex')
  if (actualSha !== expectedSha) {
    sendRideJson(res, 400, { error: 'SHA-256 checksum mismatch' })
    return
  }

  try {
    const result = await provider.ingestRide({ id: rideId, format, sha256: actualSha, bytes })
    onEvent?.({
      type: 'ride-received',
      recordId: result.recordId,
      fileName: result.fileName,
      distanceM: result.distanceM,
      duplicate: result.duplicate,
      sourceDeviceId
    })
    sendRideJson(res, 200, {
      ok: true,
      duplicate: result.duplicate,
      recordId: result.recordId,
      distanceM: result.distanceM,
      clippedSegments: result.clippedSegments
    })
  } catch (err) {
    sendRideJson(res, 400, { error: (err as Error).message || '解析骑行记录失败' })
  }
}

function writeFileAtomic(targetPath: string, bytes: Buffer): void {
  fs.mkdirSync(path.dirname(targetPath), { recursive: true })
  const tmpPath = `${targetPath}.tmp-${process.pid}-${Date.now()}`
  try {
    fs.writeFileSync(tmpPath, bytes)
    fs.renameSync(tmpPath, targetPath)
  } catch (err) {
    try { fs.rmSync(tmpPath, { force: true }) } catch { /* ignore */ }
    throw err
  }
}

/**
 * Default GeoPackage-backed ride intake provider:
 * - Idempotent dedup by `rawSha256`
 * - Parses FIT / GPX / TCX using existing `track-importer.ts`
 * - Applies desktop privacy-zone clipping when creating footprint draft segments
 * - Never propagates desktop deletions back to phone
 */
export function createGeoPackageRideSyncProvider(
  store: GeoPackageStore,
  ridesDir: string
): RideSyncProvider {
  return {
    listIndex(): SyncRideIndexEntry[] {
      return store.listRecords().map((r) => ({
        id: r.recordId,
        rawSha256: r.fileSha256,
        deleted: false
      }))
    },
    async ingestRide({ id, format, sha256, bytes }): Promise<RideIngestResult> {
      const existingBySha = store.listRecords().find(
        (r) => r.fileSha256.toLowerCase() === sha256.toLowerCase()
      )
      if (existingBySha) {
        return {
          duplicate: true,
          recordId: existingBySha.recordId,
          fileName: existingBySha.fileName,
          distanceM: existingBySha.rawDistanceM,
          clippedSegments: 0
        }
      }

      const fileName = `${id}.${format}`
      const parsed = format === 'fit'
        ? parseFitBuffer(bytes, fileName, sha256)
        : parseXmlTrackBuffer(bytes.toString('utf8'), format, fileName, sha256)

      if (parsed.points.length === 0) {
        throw new Error('文件中未包含有效轨迹点')
      }

      const savedRawPath = path.join(ridesDir, `${sha256}.${format}`)
      if (!fs.existsSync(savedRawPath)) {
        writeFileAtomic(savedRawPath, bytes)
      }
      parsed.sourcePath = savedRawPath

      const report = ingestTracksIntoStore(store, [parsed], [savedRawPath])
      if (report.importedRecords.length === 0) {
        const dup = report.duplicateFiles[0]
        const existingRec = dup?.existingRecordId
          ? store.listRecords().find((r) => r.recordId === dup.existingRecordId)
          : null
        return {
          duplicate: true,
          recordId: existingRec?.recordId ?? id,
          fileName: existingRec?.fileName ?? fileName,
          distanceM: existingRec?.rawDistanceM ?? Math.round(parsed.rawDistanceM),
          clippedSegments: 0
        }
      }

      const rec = report.importedRecords[0]
      const privacyZones = store.listPrivacyZones().filter((z) => z.enabled)
      const rawLines = parsed.subTracks.length > 0
        ? parsed.subTracks.map((st) => st.map((p) => [p.lon, p.lat] as [number, number]))
        : [parsed.points.map((p) => [p.lon, p.lat] as [number, number])]

      const nowIso = new Date().toISOString()
      let clippedSegments = 0
      for (const line of rawLines) {
        if (line.length < 2) continue
        const pieces = privacyZones.length > 0 ? clipLineByPrivacyZones(line, privacyZones) : [line]
        for (const piece of pieces) {
          if (piece.length < 2) continue
          const lenM = computeGeodesicLengthMeters(piece)
          if (lenM < 5) continue
          store.upsertSegment({
            segmentId: `seg_sync_${crypto.randomUUID()}`,
            coordinates: piece,
            kind: 'cycling',
            roadRole: 'unknown',
            direction: 'forward',
            layerLevel: 0,
            status: 'draft',
            passes: 1,
            lengthM: Math.round(lenM),
            osmWayIds: [],
            journeyId: null,
            recordId: rec.recordId,
            notes: '手机回传自动生成（已应用桌面隐私区裁切）',
            createdAt: nowIso,
            updatedAt: nowIso
          })
          clippedSegments++
        }
      }

      await store.save()
      return {
        duplicate: false,
        recordId: rec.recordId,
        fileName: rec.fileName,
        distanceM: rec.rawDistanceM,
        clippedSegments
      }
    }
  }
}
