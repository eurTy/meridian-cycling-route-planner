/**
 * @file src/main/io/sync/tile-relay.ts
 * @description 受鉴权的局域网离线数据流式供片端点（GET /api/v1/tiles/:name）。
 * 严格使用 `isBRouterTileName` 校验文件名杜绝路径穿越；支持 RFC 9110 Range 断点续传与 ETag/If-Range；
 * 全链路使用 `fs.createReadStream`（64 KiB 缓冲）流式传输，严禁整文件读入 Node 内存。
 */
import fs from 'node:fs'
import type { IncomingMessage, ServerResponse } from 'node:http'
import { isBRouterTileName } from '../../routing/brouter-tiles'

export interface TileRelayProvider {
  resolveTile: (name: string, signal?: AbortSignal) => Promise<string | null>
}

export type ParsedByteRange =
  | { kind: 'full' }
  | { kind: 'partial'; start: number; end: number }
  | { kind: 'invalid' }

export function parseByteRange(rangeHeader: string | undefined, totalSize: number): ParsedByteRange {
  if (!rangeHeader) return { kind: 'full' }
  if (totalSize <= 0) return { kind: 'invalid' }
  const match = /^bytes=(\d*)-(\d*)$/i.exec(rangeHeader.trim())
  if (!match) return { kind: 'invalid' }
  const [, rawStart, rawEnd] = match
  if (!rawStart && !rawEnd) return { kind: 'invalid' }

  if (!rawStart) {
    const suffix = Number(rawEnd)
    if (!Number.isSafeInteger(suffix) || suffix <= 0) return { kind: 'invalid' }
    const start = Math.max(0, totalSize - suffix)
    return { kind: 'partial', start, end: totalSize - 1 }
  }

  const start = Number(rawStart)
  if (!Number.isSafeInteger(start) || start < 0 || start >= totalSize) return { kind: 'invalid' }
  if (!rawEnd) return { kind: 'partial', start, end: totalSize - 1 }

  const end = Number(rawEnd)
  if (!Number.isSafeInteger(end) || end < start) return { kind: 'invalid' }
  return { kind: 'partial', start, end: Math.min(end, totalSize - 1) }
}

function sendRelayJson(res: ServerResponse, status: number, body: Record<string, unknown>): void {
  const buf = Buffer.from(JSON.stringify(body), 'utf8')
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': buf.length,
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff'
  })
  res.end(buf)
}

function buildEtag(stat: fs.Stats): string {
  return `"${stat.size.toString(16)}-${Math.floor(stat.mtimeMs).toString(16)}"`
}

export async function handleTileRelayRequest(
  req: IncomingMessage,
  res: ServerResponse,
  rawName: string,
  provider?: TileRelayProvider
): Promise<void> {
  if (!rawName || rawName.includes('/') || rawName.includes('\\') || rawName.includes('..') || !isBRouterTileName(rawName)) {
    sendRelayJson(res, 400, { error: 'Invalid tile name' })
    return
  }
  if (!provider) {
    sendRelayJson(res, 404, { error: 'Tile relay unavailable' })
    return
  }

  const controller = new AbortController()
  const onClose = () => {
    if (!res.writableEnded) controller.abort()
  }
  req.once('close', onClose)

  try {
    const filePath = await provider.resolveTile(rawName, controller.signal)
    if (controller.signal.aborted || res.destroyed) return
    if (!filePath) {
      sendRelayJson(res, 404, { error: 'Tile not found' })
      return
    }
    const stat = await fs.promises.stat(filePath).catch(() => null)
    if (!stat?.isFile()) {
      sendRelayJson(res, 404, { error: 'Tile not found' })
      return
    }

    const etag = buildEtag(stat)
    const ifRange = typeof req.headers['if-range'] === 'string' ? req.headers['if-range'] : undefined
    const allowRange = !ifRange || ifRange.trim() === etag
    const rangeHeader = allowRange && typeof req.headers.range === 'string' ? req.headers.range : undefined
    const parsed = parseByteRange(rangeHeader, stat.size)

    if (parsed.kind === 'invalid') {
      res.writeHead(416, {
        'Content-Range': `bytes */${stat.size}`,
        'Accept-Ranges': 'bytes',
        'ETag': etag,
        'Cache-Control': 'no-store'
      })
      res.end()
      return
    }

    const start = parsed.kind === 'partial' ? parsed.start : 0
    const end = parsed.kind === 'partial' ? parsed.end : Math.max(0, stat.size - 1)
    const contentLength = parsed.kind === 'partial' ? (end - start + 1) : stat.size

    const headers: Record<string, string | number> = {
      'Content-Type': 'application/octet-stream',
      'Content-Length': contentLength,
      'Accept-Ranges': 'bytes',
      'ETag': etag,
      'Cache-Control': 'no-store',
      'X-Content-Type-Options': 'nosniff'
    }
    if (parsed.kind === 'partial') {
      headers['Content-Range'] = `bytes ${start}-${end}/${stat.size}`
    }

    res.writeHead(parsed.kind === 'partial' ? 206 : 200, headers)
    if (stat.size === 0 || contentLength === 0) {
      res.end()
      return
    }

    const stream = fs.createReadStream(filePath, {
      start,
      end,
      highWaterMark: 64 * 1024
    })
    stream.on('error', () => {
      if (!res.headersSent) sendRelayJson(res, 500, { error: 'Stream read failed' })
      else res.destroy()
    })
    res.once('close', () => {
      stream.destroy()
    })
    stream.pipe(res)
  } catch (err) {
    if (controller.signal.aborted || res.destroyed) return
    sendRelayJson(res, 503, { error: (err as Error).message || 'Tile relay error' })
  } finally {
    req.off('close', onClose)
  }
}
