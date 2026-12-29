/**
 * @file src/main/io/meridian-book.ts
 * @description `.meridian` v1 路书交换包纯 Node 编解码器。
 * 严格遵循 `meridian-v1.md` 与 Android 端 `PortableArchive.kt` / `PortableReader.kt` 约束：
 * - ZIP 必须为标准 DEFLATE、无数据描述符、无目录条目、无加密/链接/ZIP64；
 * - 读入校验中央目录、成员白名单、大小上限、SHA-256 与几何/引用完整性；
 * - 导出采用白名单序列化，绝不写入高德 Key、隐私区、搜索历史、日志或绝对路径。
 */
import crypto from 'node:crypto'
import JSZip from 'jszip'
import {
  computeElevationGain,
  computeGeodesicLengthMeters,
  fastHaversineMeters,
  ROAD_JOIN_M
} from '../../shared/geo'
import { projectLine } from '../../shared/route-projection'
import { isValidElevation } from '../../shared/elevation-quality'
import {
  formatBookBounds,
  MERIDIAN_BOOK_FORMAT,
  MERIDIAN_BOOK_VERSION,
  MERIDIAN_LIMITS,
  MeridianTransferUnsupportedError,
  parseSourceDevice,
  type MeridianBookInput,
  type MeridianBookOpenResult,
  type MeridianBookSummary,
  type MeridianProvenance,
  type MeridianV1Leg,
  type MeridianV1Manifest,
  type MeridianV1Part,
  type MeridianV1Risk,
  type MeridianV1Route,
  type MeridianV1Track,
  type MeridianV1Via
} from '../../shared/meridian-book'
import {
  plannerMode,
  type Coord,
  type CuePoint,
  type CyclingStrategy,
  type RouteLeg,
  type RoutePart,
  type RouteRiskSegment,
  type RouteSource,
  type RouteWaypoint
} from '../../shared/types'

const MEMBER_PATTERN = /^(manifest\.json|preview\.webp|route\.json|tracks\/[A-Za-z0-9_-]{1,96}\.json)$/
const ID_PATTERN = /^[A-Za-z0-9_-]{1,96}$/
const DIGEST_PATTERN = /^[0-9a-f]{64}$/
const VALID_MODES = new Set<string>(['cycle-main', 'cycle-low-climb', 'cycle-shortest'])
const VALID_CUE_KINDS = new Set<string>(['lodging', 'water', 'food', 'summit', 'generic'])
const VALID_RISK_KINDS = new Set<string>(['contraflow', 'tunnel', 'bridge', 'steep', 'road-access'])
const SAFETY_KEY_PATTERN = /^(access|audit.+|blocked.*|banned.*|restrictions?|safety.*|forbidden.*)$/i
const utf8Strict = new TextDecoder('utf-8', { fatal: true })

export function sha256Hex(bytes: Uint8Array): string {
  return crypto.createHash('sha256').update(bytes).digest('hex')
}

function assert(cond: unknown, message: string): asserts cond {
  if (!cond) throw new Error(message)
}

function maxEntrySize(path: string): number {
  return path === 'manifest.json' ? MERIDIAN_LIMITS.manifestBytes : MERIDIAN_LIMITS.entryBytes
}

function isObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function hasSafetyKey(obj: Record<string, unknown>): boolean {
  return Object.keys(obj).some((key) => SAFETY_KEY_PATTERN.test(key))
}

function assertNoDuplicateJsonKeys(text: string): void {
  const stack: Set<string>[] = []
  let i = 0
  const n = text.length
  const skipWs = () => { while (i < n && (text[i] === ' ' || text[i] === '\t' || text[i] === '\r' || text[i] === '\n')) i++ }
  const readString = (): string => {
    const start = i
    i++ // skip opening quote
    while (i < n) {
      const ch = text[i]
      if (ch === '\\') { i += 2; continue }
      if (ch === '"') {
        i++
        return JSON.parse(text.slice(start, i)) as string
      }
      i++
    }
    throw new Error('路书 JSON 字符串未闭合')
  }
  const parseValue = (depth: number): void => {
    assert(depth <= 24, '路书数据结构嵌套过深')
    skipWs()
    const ch = text[i]
    if (ch === '{') {
      i++
      const keys = new Set<string>()
      stack.push(keys)
      skipWs()
      if (text[i] === '}') { i++; stack.pop(); return }
      while (true) {
        skipWs()
        assert(text[i] === '"', '路书 JSON 字段名无效')
        const key = readString()
        assert(!keys.has(key), '路书包含重复字段')
        keys.add(key)
        skipWs()
        assert(text[i] === ':', '路书 JSON 格式错误')
        i++
        parseValue(depth + 1)
        skipWs()
        if (text[i] === ',') { i++; continue }
        assert(text[i] === '}', '路书 JSON 对象未闭合')
        i++
        stack.pop()
        return
      }
    } else if (ch === '[') {
      i++
      skipWs()
      if (text[i] === ']') { i++; return }
      while (true) {
        parseValue(depth + 1)
        skipWs()
        if (text[i] === ',') { i++; continue }
        assert(text[i] === ']', '路书 JSON 数组未闭合')
        i++
        return
      }
    } else if (ch === '"') {
      readString()
    } else {
      while (i < n && !',]} \t\r\n'.includes(text[i])) i++
    }
  }
  parseValue(0)
}

function decodeStrictJson(bytes: Uint8Array): Record<string, unknown> {
  assert(!(bytes.length >= 3 && bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf), '路书 JSON 不得包含 BOM')
  let text: string
  try {
    text = utf8Strict.decode(bytes)
  } catch {
    throw new Error('路书文件不是有效的 UTF-8 编码')
  }
  assertNoDuplicateJsonKeys(text)
  let parsed: unknown
  try {
    parsed = JSON.parse(text)
  } catch {
    throw new Error('路书 JSON 解析失败')
  }
  assert(isObject(parsed), '路书 JSON 根节点必须为对象')
  return parsed
}

function readIdentifier(value: unknown, seen?: Set<string>, label = '路书 ID'): string {
  assert(typeof value === 'string' && ID_PATTERN.test(value), `${label} 无效`)
  if (seen) {
    assert(!seen.has(value), `${label} 重复: ${value}`)
    seen.add(value)
  }
  return value
}

function readFinite(value: unknown, label: string): number {
  assert(typeof value === 'number' && Number.isFinite(value), `${label} 数值无效`)
  return value
}

function readPoint(value: unknown, withEle: boolean): [number, number] | [number, number, number | null] {
  assert(Array.isArray(value) && value.length === (withEle ? 3 : 2), '路书坐标格式无效')
  const lon = readFinite(value[0], '经度')
  const lat = readFinite(value[1], '纬度')
  assert(lon >= -180 && lon <= 180 && lat >= -90 && lat <= 90, '路书坐标超出范围')
  if (!withEle) return [lon, lat]
  const rawEle = value[2]
  if (rawEle === null) return [lon, lat, null]
  const ele = readFinite(rawEle, '高程')
  assert(ele >= -1000 && ele <= 12000, '路书高程超出范围')
  return [lon, lat, ele]
}

function pointToCoord(p: [number, number, number | null]): Coord {
  return p[2] === null ? [p[0], p[1]] : [p[0], p[1], p[2]]
}

function distanceMeters(a: readonly [number, number, ...unknown[]], b: readonly [number, number, ...unknown[]]): number {
  return fastHaversineMeters(a[0], a[1], b[0], b[1])
}

function assertTrackJoin(previous: Coord[], current: Coord[], index: number) {
  assert(distanceMeters(previous[previous.length - 1], current[0]) <= ROAD_JOIN_M,
    `第 ${index} 段与第 ${index + 1} 段之间存在断点，请调整路点后重算或用 GeoJSON 保存草稿`)
}

/**
 * Inspect ZIP central directory before inflating so encrypted entries,
 * symlinks, ZIP64, path traversal and oversized archives are rejected upfront.
 */
function inspectZipCentralDirectory(raw: Uint8Array): Map<string, number> {
  assert(raw.length <= MERIDIAN_LIMITS.zipBytes, '路书压缩包超过 16 MiB 上限')
  assert(raw.length >= 22, '路书 ZIP 不完整')
  const view = new DataView(raw.buffer, raw.byteOffset, raw.byteLength)
  let eocd = -1
  const minEnd = Math.max(0, raw.length - 22 - 65535)
  for (let i = raw.length - 22; i >= minEnd; i--) {
    if (view.getUint32(i, true) === 0x06054b50 && i + 22 + view.getUint16(i + 20, true) === raw.length) {
      eocd = i
      break
    }
  }
  assert(eocd >= 0, '路书 ZIP 不完整')
  const diskNo = view.getUint16(eocd + 4, true)
  const cdDisk = view.getUint16(eocd + 6, true)
  const entriesOnDisk = view.getUint16(eocd + 8, true)
  const totalEntries = view.getUint16(eocd + 10, true)
  const cdSize = view.getUint32(eocd + 12, true)
  const cdOffset = view.getUint32(eocd + 16, true)
  assert(diskNo === 0 && cdDisk === 0 && entriesOnDisk === totalEntries, '不支持分卷路书 ZIP')
  assert(totalEntries !== 0xffff && cdSize !== 0xffffffff && cdOffset !== 0xffffffff, '不支持 ZIP64 路书')
  assert(totalEntries >= 3 && totalEntries <= MERIDIAN_LIMITS.maxEntries, '路书条目数量超出限制')
  assert(cdOffset > 0 && cdOffset < eocd && cdOffset + cdSize === eocd, '路书 ZIP 目录索引损坏')

  const names = new Map<string, number>()
  let expanded = 0
  let at = cdOffset
  for (let n = 0; n < totalEntries; n++) {
    assert(at + 46 <= eocd && view.getUint32(at, true) === 0x02014b50, '路书 ZIP 条目头损坏')
    const flags = view.getUint16(at + 8, true)
    const method = view.getUint16(at + 10, true)
    const compSize = view.getUint32(at + 20, true)
    const uncompSize = view.getUint32(at + 24, true)
    const nameLen = view.getUint16(at + 28, true)
    const extraLen = view.getUint16(at + 30, true)
    const commentLen = view.getUint16(at + 32, true)
    const entryDisk = view.getUint16(at + 34, true)
    const externalAttrs = view.getUint32(at + 38, true)
    const mode = (externalAttrs >>> 16) & 0xf000
    const localOffset = view.getUint32(at + 42, true)

    assert(entryDisk === 0 && (flags & 0x41) === 0, '不支持加密或分卷路书')
    assert(mode === 0 || mode === 0x8000, '不支持包含链接或特殊文件的路书')
    assert(at + 46 + nameLen + extraLen + commentLen <= eocd, '路书 ZIP 条目越界')
    const path = utf8Strict.decode(raw.subarray(at + 46, at + 46 + nameLen))
    assert(MEMBER_PATTERN.test(path) && !names.has(path), `路书条目无效或重名: ${path}`)
    assert(compSize !== 0xffffffff && uncompSize !== 0xffffffff, '不支持 ZIP64 路书条目')
    assert(uncompSize <= maxEntrySize(path), `路书条目过大: ${path}`)
    expanded += uncompSize
    assert(expanded <= MERIDIAN_LIMITS.expandedBytes, '路书解压总量超过 32 MiB 上限')

    assert(localOffset >= 0 && localOffset + 30 < eocd && view.getUint32(localOffset, true) === 0x04034b50, '路书本地文件头损坏')
    assert(view.getUint16(localOffset + 6, true) === flags, '路书 ZIP 标志位不一致')
    assert(view.getUint16(localOffset + 8, true) === method, '路书 ZIP 压缩方式不一致')
    const localNameLen = view.getUint16(localOffset + 26, true)
    assert(localNameLen === nameLen, '路书 ZIP 文件名长度不一致')
    const localName = utf8Strict.decode(raw.subarray(localOffset + 30, localOffset + 30 + localNameLen))
    assert(localName === path, '路书 ZIP 文件名不一致')

    names.set(path, uncompSize)
    at += 46 + nameLen + extraLen + commentLen
  }
  assert(at === eocd, '路书 ZIP 目录结尾不匹配')
  return names
}

function mapSourceToDesktop(source: string): RouteSource {
  if (source === 'local-brouter') return 'local-brouter'
  if (source === 'online-brouter') return 'online-brouter'
  if (source === 'amap' || source === 'amap-bike') return 'amap-cycling'
  if (source === 'ferry') return 'local-brouter'
  return 'direct'
}

function mapSourceToV1(source: RouteSource, ferry?: RoutePart['ferry']): MeridianV1Part['source'] {
  if (ferry) return 'ferry'
  if (source === 'local-go' || source === 'local-brouter') return 'local-brouter'
  if (source === 'online-brouter') return 'online-brouter'
  if (source === 'amap-cycling') return 'amap'
  return 'direct'
}

function modeToProfile(mode: CyclingStrategy, source: MeridianV1Part['source']): string {
  if (source === 'amap') return 'amap-bike'
  if (mode === 'cycle-main') return 'cycling-main-road'
  return 'cycling-distance'
}

function projectStopsMonotonic(
  coords: readonly Coord[],
  stops: readonly [number, number][]
): { endIndex: number; alongM: number; errorM: number; fraction: number }[] {
  const results: { endIndex: number; alongM: number; errorM: number; fraction: number }[] = []
  let seg = 1
  let minFrac = 0
  let cum = 0
  const along = new Float64Array(coords.length)
  for (let i = 1; i < coords.length; i++) {
    cum += distanceMeters(coords[i - 1], coords[i])
    along[i] = cum
  }
  for (const [lon, lat] of stops) {
    const scale = Math.cos((lat * Math.PI) / 180)
    let best = { endIndex: seg, alongM: along[seg], errorM: Infinity, fraction: minFrac }
    for (let i = seg; i < coords.length; i++) {
      const a = coords[i - 1]
      const b = coords[i]
      const vx = (b[0] - a[0]) * scale
      const vy = b[1] - a[1]
      const denom = Math.max(1e-20, vx * vx + vy * vy)
      const rawT = ((lon - a[0]) * scale * vx + (lat - a[1]) * vy) / denom
      const t = Math.max(i === seg ? minFrac : 0, Math.min(1, rawT))
      const px = a[0] + (b[0] - a[0]) * t
      const py = a[1] + (b[1] - a[1]) * t
      const err = fastHaversineMeters(lon, lat, px, py)
      if (err < best.errorM) {
        best = { endIndex: i, alongM: along[i - 1] + (along[i] - along[i - 1]) * t, errorM: err, fraction: t }
      }
      if (err <= 0.1) break
    }
    seg = best.endIndex
    minFrac = best.fraction
    results.push(best)
  }
  return results
}

function buildTrackPartsForExport(
  coords: readonly Coord[],
  legParts: readonly RoutePart[] | undefined,
  mode: CyclingStrategy,
  risks: readonly RouteRiskSegment[] | undefined
): MeridianV1Part[] {
  const lastIdx = coords.length - 1
  if (!legParts || legParts.length === 0) {
    return [{ first: 0, last: lastIdx, source: 'local-brouter', profile: modeToProfile(mode, 'local-brouter'), gradeUnknown: false }]
  }
  // Normalize coverage across 0..lastIdx cleanly
  const sorted = [...legParts]
    .filter((p) => p.endIndex > p.startIndex && p.startIndex >= 0 && p.endIndex <= lastIdx)
    .sort((a, b) => a.startIndex - b.startIndex || a.endIndex - b.endIndex)
  const out: MeridianV1Part[] = []
  let cursor = 0
  for (const part of sorted) {
    if (part.startIndex > cursor) {
      out.push({
        first: cursor,
        last: part.startIndex,
        source: 'local-brouter',
        profile: modeToProfile(mode, 'local-brouter'),
        gradeUnknown: false
      })
    }
    const start = Math.max(cursor, part.startIndex)
    if (part.endIndex <= start) continue
    const src = mapSourceToV1(part.source, part.ferry)
    const entry: MeridianV1Part = {
      first: start,
      last: part.endIndex,
      source: src,
      profile: part.profile || modeToProfile(mode, src),
      gradeUnknown: Boolean(part.gradeUnknown)
    }
    if (part.ferry) entry.structure = 'ferry'
    else if (src === 'direct') entry.structure = 'direct'
    else if (risks?.length) {
      // Check if this part aligns with a bridge or tunnel risk span
      const pStart = coords[start]
      const pEnd = coords[part.endIndex]
      const match = risks.find(
        (r) =>
          (r.kind === 'bridge' || r.kind === 'tunnel') &&
          r.coordinates.length >= 2 &&
          distanceMeters(r.coordinates[0], pStart) <= 15 &&
          distanceMeters(r.coordinates[r.coordinates.length - 1], pEnd) <= 15
      )
      if (match && (match.kind === 'bridge' || match.kind === 'tunnel')) entry.structure = match.kind
    }
    if (part.roadRef) entry.roadRef = part.roadRef
    out.push(entry)
    cursor = part.endIndex
  }
  if (cursor < lastIdx) {
    out.push({
      first: cursor,
      last: lastIdx,
      source: 'local-brouter',
      profile: modeToProfile(mode, 'local-brouter'),
      gradeUnknown: false
    })
  }
  if (out.length === 0) {
    out.push({ first: 0, last: lastIdx, source: 'local-brouter', profile: modeToProfile(mode, 'local-brouter'), gradeUnknown: false })
  }
  return out
}

function sanitizeRisksForExport(risks: readonly RouteRiskSegment[] | undefined): MeridianV1Risk[] {
  if (!risks?.length) return []
  return risks
    .filter((r) => VALID_RISK_KINDS.has(r.kind))
    .map((r) => {
      const entry: MeridianV1Risk = {
        kind: r.kind,
        label: String(r.label ?? '').slice(0, 200),
        distanceM: Number.isFinite(r.distanceM) ? r.distanceM : 0
      }
      if (r.access === 'prohibited' || r.access === 'unverified') {
        entry.access = r.access
      }
      return entry
    })
}

function buildTrackJson(
  id: string,
  coords: readonly Coord[],
  legParts: readonly RoutePart[] | undefined,
  mode: CyclingStrategy,
  risks: readonly RouteRiskSegment[] | undefined,
  audit: 'complete' | 'partial' | 'unknown',
  via?: MeridianV1Via[],
  mergedBreaks?: number[]
): MeridianV1Track {
  const positions: [number, number, number | null][] = coords.map((p) => {
    assert(Number.isFinite(p[0]) && Number.isFinite(p[1]) && Math.abs(p[0]) <= 180 && Math.abs(p[1]) <= 90, '导出轨迹包含非法坐标')
    const ele = p[2]
    return [p[0], p[1], typeof ele === 'number' && isValidElevation(ele) ? ele : null]
  })
  const parts = buildTrackPartsForExport(coords, legParts, mode, risks)
  const track: MeridianV1Track = {
    id,
    positions,
    parts,
    risks: sanitizeRisksForExport(risks),
    audit
  }
  if (via !== undefined) {
    track.mode = mode
    track.via = via
    track.mergedBreaks = mergedBreaks ?? []
  }
  return track
}

function computeStats(coords: Coord[], parts?: RoutePart[]) {
  const distanceM = computeGeodesicLengthMeters(coords)
  const unknown = new Set<number>()
  for (const p of parts ?? []) {
    if (p.gradeUnknown || p.ferry) {
      for (let i = p.startIndex + 1; i <= p.endIndex; i++) unknown.add(i)
    }
  }
  const gain = computeElevationGain(coords, 0, coords.length - 1, unknown.size ? unknown : undefined)
  return {
    distanceM,
    ascentM: Math.round(gain.ascentM),
    descentM: Math.round(gain.descentM)
  }
}

export async function writeMeridianBook(
  input: MeridianBookInput,
  origin?: MeridianProvenance | null
): Promise<{ bytes: Uint8Array; origin: MeridianProvenance; summary: MeridianBookSummary; boundsText: string }> {
  // v1 requires a track for every leg. Never fabricate an edge across a transfer,
  // even when a restored leg still carries old geometry or a direct fallback.
  if (input.legs.some(({ leg }) => leg.mode === 'transfer')) throw new MeridianTransferUnsupportedError()
  assert(input.waypoints.length >= 2 && input.waypoints.length <= MERIDIAN_LIMITS.maxWaypoints, '路书至少需要 2 个路点')
  assert(input.legs.length === input.waypoints.length - 1, '分段数量与路点数量不匹配')

  const waypointIds = input.waypoints.map((_, i) => `w${i}`)
  const entries = new Map<string, Uint8Array>()
  const v1Legs: MeridianV1Leg[] = []
  const exportedSelectedTracks: { legIndex: number; trackId: string; coords: Coord[] }[] = []
  const allPoints: Coord[] = []
  let totalPoints = 0
  let totalDistanceM = 0
  let hasMissingElevation = false
  let alternativeCount = 0
  let bendCount = 0
  let mergedStopCount = 0
  const legModes: CyclingStrategy[] = []

  for (let i = 0; i < input.legs.length; i++) {
    const { leg, mergedStops = [] } = input.legs[i]
    const fromWp = input.waypoints[i]
    const toWp = input.waypoints[i + 1]
    assert(fromWp && toWp, `第 ${i + 1} 段缺少起终点`)
    assert(!leg.isPending, `第 ${i + 1} 段仍在计算中，请等待完成后再导出路书`)

    const isDirectLike = leg.mode === 'freehand' || !!leg.isDirectFallback
    const isFerryOnly = leg.mode === 'ferry'
    const coords: Coord[] = leg.coordinates.length >= 2
      ? leg.coordinates
      : [[fromWp.lon, fromWp.lat], [toWp.lon, toWp.lat]]

    if (i > 0) assertTrackJoin(exportedSelectedTracks[i - 1].coords, coords, i)

    const mode: CyclingStrategy = (isDirectLike || isFerryOnly)
      ? (leg.requestedMode && VALID_MODES.has(leg.requestedMode) ? leg.requestedMode : 'cycle-main')
      : (plannerMode(leg.mode) as CyclingStrategy)
    assert(VALID_MODES.has(mode), `第 ${i + 1} 段骑行策略不受支持`)
    legModes.push(mode)

    const effectiveParts: RoutePart[] | undefined = isDirectLike
      ? [{ startIndex: 0, endIndex: coords.length - 1, source: 'direct', gradeUnknown: true }]
      : isFerryOnly
        ? [{ startIndex: 0, endIndex: coords.length - 1, source: 'local-brouter', gradeUnknown: true, ferry: { bicycle: 'unknown' } }]
        : leg.parts

    const mergedSet = new Set(mergedStops)
    const viaCoords = leg.viaCoords ?? []
    const via: MeridianV1Via[] = viaCoords.map((pt, j) => {
      assert(Number.isFinite(pt[0]) && Number.isFinite(pt[1]) && Math.abs(pt[0]) <= 180 && Math.abs(pt[1]) <= 90, `第 ${i + 1} 段改道点坐标无效`)
      const role = mergedSet.has(j) ? 'merged-stop' : 'bend'
      if (role === 'merged-stop') mergedStopCount++
      else bendCount++
      return { id: `p${i}_${j}`, role, ll: [pt[0], pt[1]] }
    })

    // Derive verified mergedBreaks aligned with merged-stop via entries
    const stopViaIndices = via.flatMap((v, idx) => (v.role === 'merged-stop' ? [idx] : []))
    let mergedBreaks: number[] = []
    if (stopViaIndices.length > 0) {
      if (leg.mergedBreaks && leg.mergedBreaks.length === stopViaIndices.length &&
          leg.mergedBreaks.every((idx, k) => idx >= 1 && idx < coords.length - 1 && (k === 0 || idx > leg.mergedBreaks![k - 1]))) {
        mergedBreaks = [...leg.mergedBreaks]
      } else {
        const stopPts = stopViaIndices.map((idx) => viaCoords[idx])
        const hits = projectStopsMonotonic(coords, stopPts)
        mergedBreaks = hits.map((h) => {
          const raw = h.fraction > 0.5 ? h.endIndex : h.endIndex - 1
          return Math.max(1, Math.min(coords.length - 2, raw))
        })
      }
      assert(mergedBreaks.every((idx, k) => k === 0 || idx > mergedBreaks[k - 1]), `第 ${i + 1} 段合并切点顺序异常`)
    }

    const legDist = computeGeodesicLengthMeters(coords)
    if (mergedBreaks.length === 0) {
      assert(legDist <= MERIDIAN_LIMITS.maxLegDistanceM, `第 ${i + 1} 段超过 250 km 且未分段合并`)
    }
    totalDistanceM += legDist

    const audit: 'complete' | 'partial' | 'unknown' =
      (isDirectLike || isFerryOnly) ? 'partial' : !effectiveParts?.length ? 'unknown' : leg.auditIncomplete ? 'partial' : 'complete'
    const selectedId = `t${i}_0`
    const selectedTrack = buildTrackJson(selectedId, coords, effectiveParts, mode, leg.risks, audit, via, mergedBreaks)
    totalPoints += selectedTrack.positions.length
    if (selectedTrack.positions.some((p) => p[2] === null)) hasMissingElevation = true
    allPoints.push(...coords)
    entries.set(`tracks/${selectedId}.json`, Buffer.from(JSON.stringify(selectedTrack), 'utf8'))
    exportedSelectedTracks.push({ legIndex: i, trackId: selectedId, coords })

    // Export up to 2 alternatives (originalPath first if valid)
    const altIds: string[] = []
    if (leg.originalPath && leg.originalPath.coordinates.length >= 2) {
      const orig = leg.originalPath
      const origDist = computeGeodesicLengthMeters(orig.coordinates)
      if (origDist <= MERIDIAN_LIMITS.maxLegDistanceM &&
          distanceMeters(orig.coordinates[0], coords[0]) <= 180 &&
          distanceMeters(orig.coordinates[orig.coordinates.length - 1], coords[coords.length - 1]) <= 180) {
        const altId = `t${i}_1`
        const altAudit: 'complete' | 'partial' | 'unknown' = !orig.parts?.length ? 'unknown' : orig.auditIncomplete ? 'partial' : 'complete'
        const altTrack = buildTrackJson(altId, orig.coordinates, orig.parts, mode, orig.risks, altAudit, [], [])
        totalPoints += altTrack.positions.length
        entries.set(`tracks/${altId}.json`, Buffer.from(JSON.stringify(altTrack), 'utf8'))
        altIds.push(altId)
        alternativeCount++
      }
    }

    v1Legs.push({
      id: `l${i}`,
      from: waypointIds[i],
      to: waypointIds[i + 1],
      mode,
      via,
      selected: selectedId,
      alternatives: altIds,
      mergedBreaks
    })
  }

  assert(totalPoints <= MERIDIAN_LIMITS.maxPoints, '路书轨迹点总数超过 150,000 上限')

  // Map cues to nearest vertex on selected tracks
  const cues: MeridianV1Route['cues'] = []
  for (let i = 0; i < input.cuePoints.length; i++) {
    const cp = input.cuePoints[i]
    if (cp.detached) continue
    let best = { trackId: '', index: 0, dist: Infinity }
    for (const tr of exportedSelectedTracks) {
      const hit = projectLine(tr.coords, cp.lon, cp.lat)
      const d = fastHaversineMeters(cp.lon, cp.lat, hit.snappedLon, hit.snappedLat)
      if (d < best.dist) {
        // Pick nearest endpoint of matched segment
        const segIdx = Math.max(0, Math.min(tr.coords.length - 2, hit.segmentEndIndex - 1))
        const dA = fastHaversineMeters(cp.lon, cp.lat, tr.coords[segIdx][0], tr.coords[segIdx][1])
        const dB = fastHaversineMeters(cp.lon, cp.lat, tr.coords[segIdx + 1][0], tr.coords[segIdx + 1][1])
        best = { trackId: tr.trackId, index: dB < dA ? segIdx + 1 : segIdx, dist: d }
      }
    }
    if (best.trackId && best.dist <= 180) {
      cues.push({
        id: ID_PATTERN.test(cp.id) ? cp.id : `c${i}`,
        kind: VALID_CUE_KINDS.has(cp.type) ? cp.type : 'generic',
        track: best.trackId,
        index: best.index,
        text: String(cp.name ?? '').slice(0, 200)
      })
    }
  }

  const routeObj: MeridianV1Route = {
    name: (input.name || '我的骑行路线').slice(0, 120),
    waypoints: input.waypoints.map((w, i) => ({
      id: waypointIds[i],
      ll: [w.lon, w.lat],
      label: String(w.label ?? w.place?.title ?? '').slice(0, 200),
      region: String(w.place?.subtitle ?? '').slice(0, 200)
    })),
    avoid: [],
    legs: v1Legs,
    cues
  }
  entries.set('route.json', Buffer.from(JSON.stringify(routeObj), 'utf8'))

  const documentId = origin && ID_PATTERN.test(origin.documentId) ? origin.documentId : crypto.randomUUID()
  const revision = origin ? origin.revision + 1 : 1
  const parentManifestSha256 = origin ? origin.manifestHash : null

  const manifestEntries = [...entries.entries()].map(([path, buf]) => {
    assert(buf.byteLength <= maxEntrySize(path), `路书条目过大: ${path}`)
    return { path, bytes: buf.byteLength, sha256: sha256Hex(buf) }
  })
  const manifestObj: MeridianV1Manifest = {
    format: MERIDIAN_BOOK_FORMAT,
    version: MERIDIAN_BOOK_VERSION,
    documentId,
    revision,
    parentManifestSha256,
    crs: 'EPSG:4326',
    positionOrder: 'lon,lat,eleM',
    createdBy: 'Meridian Desktop/1.2',
    entries: manifestEntries
  }
  const manifestBytes = Buffer.from(JSON.stringify(manifestObj), 'utf8')
  assert(manifestBytes.byteLength <= MERIDIAN_LIMITS.manifestBytes, '路书清单过大')

  const zip = new JSZip()
  zip.file('manifest.json', manifestBytes, { compression: 'DEFLATE', binary: true, createFolders: false })
  for (const [entryPath, buf] of entries) {
    zip.file(entryPath, buf, { compression: 'DEFLATE', binary: true, createFolders: false })
  }
  const zipBuf = await zip.generateAsync({
    type: 'nodebuffer',
    compression: 'DEFLATE',
    compressionOptions: { level: 6 },
    streamFiles: false,
    platform: 'DOS'
  })
  assert(zipBuf.byteLength <= MERIDIAN_LIMITS.zipBytes, '路书压缩包超过 16 MiB 上限')

  const nextOrigin: MeridianProvenance = {
    documentId,
    revision,
    manifestHash: sha256Hex(manifestBytes),
    parentManifestSha256,
    sourceDevice: 'desktop',
    createdBy: manifestObj.createdBy
  }
  const summary: MeridianBookSummary = {
    name: routeObj.name,
    distanceM: totalDistanceM,
    waypointCount: input.waypoints.length,
    legCount: input.legs.length,
    legModes,
    isMixedStrategy: new Set(legModes).size > 1,
    hasMissingElevation,
    alternativeCount,
    bendCount,
    mergedStopCount
  }
  return {
    bytes: new Uint8Array(zipBuf),
    origin: nextOrigin,
    summary,
    boundsText: formatBookBounds(allPoints)
  }
}

export async function readMeridianBook(rawBytes: Uint8Array): Promise<MeridianBookOpenResult> {
  const names = inspectZipCentralDirectory(rawBytes)
  const archive = await JSZip.loadAsync(rawBytes, { checkCRC32: true })
  const zipKeys = Object.keys(archive.files)
  assert(zipKeys.length === names.size && zipKeys.every((k) => names.has(k) && !archive.files[k].dir), '路书 ZIP 成员不一致')

  const entryBytes = new Map<string, Uint8Array>()
  for (const [path, expectedSize] of names) {
    const file = archive.file(path)
    assert(file, `路书缺少成员: ${path}`)
    const buf = await file.async('uint8array')
    assert(buf.byteLength === expectedSize, `路书条目解压长度异常: ${path}`)
    entryBytes.set(path, buf)
  }

  const manifestRaw = entryBytes.get('manifest.json')
  assert(manifestRaw, '路书缺少 manifest.json')
  const manifest = decodeStrictJson(manifestRaw)
  assert(manifest.format === MERIDIAN_BOOK_FORMAT && manifest.version === MERIDIAN_BOOK_VERSION, '不支持的路书版本')
  assert(manifest.crs === 'EPSG:4326' && manifest.positionOrder === 'lon,lat,eleM', '路书坐标系或顺序不兼容')
  const documentId = readIdentifier(manifest.documentId, undefined, '文档 ID')
  const revision = manifest.revision
  assert(typeof revision === 'number' && Number.isInteger(revision) && revision >= 1 && revision < 0x7fffffff, '路书版本号无效')
  const rawParent = manifest.parentManifestSha256
  assert(rawParent === null || (typeof rawParent === 'string' && DIGEST_PATTERN.test(rawParent)), '路书父版本摘要无效')
  const manifestHash = sha256Hex(manifestRaw)

  assert(Array.isArray(manifest.entries), '路书清单条目缺失')
  const seenEntries = new Set<string>()
  for (const item of manifest.entries) {
    assert(isObject(item), '路书清单项无效')
    const p = item.path
    assert(typeof p === 'string' && p !== 'manifest.json' && MEMBER_PATTERN.test(p), '路书清单路径无效')
    assert(!seenEntries.has(p), '路书清单路径重复')
    seenEntries.add(p)
    const buf = entryBytes.get(p)
    assert(buf, `路书缺少声明文件: ${p}`)
    assert(typeof item.bytes === 'number' && item.bytes === buf.byteLength, `路书条目字节数不符: ${p}`)
    assert(typeof item.sha256 === 'string' && DIGEST_PATTERN.test(item.sha256) && sha256Hex(buf) === item.sha256, `路书条目校验失败: ${p}`)
  }
  const nonManifestKeys = [...entryBytes.keys()].filter((k) => k !== 'manifest.json')
  assert(seenEntries.size === nonManifestKeys.length && seenEntries.has('route.json'), '路书文件清单不完整')

  const routeObj = decodeStrictJson(entryBytes.get('route.json')!)
  let readOnlyReason: string | null = null
  const protect = (reason: string) => { if (!readOnlyReason) readOnlyReason = reason }
  if (hasSafetyKey(routeObj)) protect('路书包含当前版本无法核验的通行条件')

  const name = typeof routeObj.name === 'string' ? routeObj.name.slice(0, 120) : '导入的路书'
  assert(Array.isArray(routeObj.waypoints) && routeObj.waypoints.length >= 2 && routeObj.waypoints.length <= MERIDIAN_LIMITS.maxWaypoints, '路书路点数量无效')
  const wpIds = new Set<string>()
  const wpIdList: string[] = []
  const waypoints: RouteWaypoint[] = routeObj.waypoints.map((item) => {
    assert(isObject(item), '路书路点项无效')
    const id = readIdentifier(item.id, wpIds, '路点 ID')
    wpIdList.push(id)
    const [lon, lat] = readPoint(item.ll, false)
    const label = typeof item.label === 'string' ? item.label : ''
    const region = typeof item.region === 'string' ? item.region : ''
    return {
      id: `wp_${id}`,
      lon,
      lat,
      ...(label ? { label } : {}),
      ...(label || region ? { place: { title: label || region, subtitle: region } } : {})
    }
  })

  if (Array.isArray(routeObj.avoid) && routeObj.avoid.length > 0) {
    const avoidIds = new Set<string>()
    for (const item of routeObj.avoid) {
      assert(isObject(item), '路书避让区无效')
      readIdentifier(item.id, avoidIds, '避让区 ID')
      readPoint(item.ll, false)
      assert(readFinite(item.radiusM, '避让半径') > 0, '避让半径必须大于 0')
    }
    protect('路书包含避让区，当前仅支持只读预览')
  }

  assert(Array.isArray(routeObj.legs) && routeObj.legs.length === waypoints.length - 1, '路书分段数量不匹配')
  const legIdSet = new Set<string>()
  const usedTrackIds = new Map<string, { legIndex: number; slot: number; coords: Coord[] }>()
  const legs: RouteLeg[] = []
  const mergedStopsByLeg: Record<number, number[]> = {}
  const allPoints: Coord[] = []
  let totalPoints = 0
  let totalDistanceM = 0
  let hasMissingElevation = false
  let alternativeCount = 0
  let bendCount = 0
  let mergedStopCount = 0
  const legModes: CyclingStrategy[] = []

  const parseTrackEntry = (
    trackId: string,
    fromWp: RouteWaypoint,
    toWp: RouteWaypoint,
    fallbackMode: CyclingStrategy,
    fallbackVia: MeridianV1Via[],
    fallbackBreaks: number[] | null
  ) => {
    const raw = entryBytes.get(`tracks/${trackId}.json`)
    assert(raw, `路书缺少分段轨迹: ${trackId}`)
    const t = decodeStrictJson(raw)
    assert(t.id === trackId, `轨迹 ID 不一致: ${trackId}`)
    if (hasSafetyKey(t)) protect('路书包含无法核验的通行字段')

    const rawMode = typeof t.mode === 'string' ? t.mode : fallbackMode
    let mode: CyclingStrategy = fallbackMode
    if (VALID_MODES.has(rawMode)) mode = rawMode as CyclingStrategy
    else protect('路书包含未知骑行策略')

    assert(Array.isArray(t.positions) && t.positions.length >= 2, `轨迹 ${trackId} 点数不足`)
    totalPoints += t.positions.length
    assert(totalPoints <= MERIDIAN_LIMITS.maxPoints, '路书轨迹点总数超过 150,000 上限')
    const positions = t.positions.map((p) => readPoint(p, true) as [number, number, number | null])
    const coords = positions.map(pointToCoord)
    if (positions.some((p) => p[2] === null)) hasMissingElevation = true
    assert(distanceMeters(coords[0], [fromWp.lon, fromWp.lat]) <= 180, '轨迹起点与路点偏离过大')
    assert(distanceMeters(coords[coords.length - 1], [toWp.lon, toWp.lat]) <= 180, '轨迹终点与路点偏离过大')

    // Parse via
    const rawVia = Array.isArray(t.via) ? t.via : fallbackVia
    const viaIds = new Set<string>()
    const viaCoords: [number, number][] = []
    const mergedStopIndices: number[] = []
    for (let j = 0; j < rawVia.length; j++) {
      const v = rawVia[j]
      assert(isObject(v), '路书 via 项无效')
      readIdentifier(v.id, viaIds, 'via ID')
      const [lon, lat] = readPoint(v.ll, false)
      if (v.role === 'merged-stop') mergedStopIndices.push(j)
      else if (v.role !== 'bend') protect('路书包含未知途经点类型')
      viaCoords.push([lon, lat])
    }

    const rawBreaks = Array.isArray(t.mergedBreaks) ? t.mergedBreaks : fallbackBreaks
    let mergedBreaks: number[] = []
    if (rawBreaks !== null) {
      mergedBreaks = rawBreaks.map((x) => {
        assert(typeof x === 'number' && Number.isInteger(x) && x >= 1 && x < coords.length - 1, '合并切点下标越界')
        return x
      })
      assert(mergedBreaks.every((idx, k) => k === 0 || idx > mergedBreaks[k - 1]), '合并切点未严格递增')
      assert(mergedBreaks.length === mergedStopIndices.length, '合并切点与保留点数量不一致')
    }

    // Parse parts
    assert(Array.isArray(t.parts) && t.parts.length >= 1, `轨迹 ${trackId} 缺少来源分段`)
    let cursor = 0
    const parts: RoutePart[] = []
    const providers = new Set<string>()
    for (const item of t.parts) {
      assert(isObject(item), '轨迹分段项无效')
      if (hasSafetyKey(item)) protect('路书包含无法核验的分段通行字段')
      const first = item.first
      const last = item.last
      assert(typeof first === 'number' && Number.isInteger(first) && typeof last === 'number' && Number.isInteger(last), '分段范围必须为整数')
      assert(first === cursor && last > first && last < coords.length, '轨迹来源范围不连续')
      const srcStr = typeof item.source === 'string' ? item.source : ''
      if (srcStr !== 'direct' && srcStr !== 'ferry' && !['local-brouter', 'online-brouter', 'amap', 'amap-bike'].includes(srcStr)) {
        protect('路书包含未知路网来源')
      }
      if (srcStr === 'local-brouter' || srcStr === 'online-brouter') providers.add('brouter')
      if (srcStr === 'amap' || srcStr === 'amap-bike') providers.add('amap')

      const desktopPart: RoutePart = {
        startIndex: first,
        endIndex: last,
        source: mapSourceToDesktop(srcStr),
        ...(typeof item.profile === 'string' ? { profile: item.profile } : {}),
        ...(typeof item.roadRef === 'string' ? { roadRef: item.roadRef } : {}),
        ...(item.gradeUnknown === true ? { gradeUnknown: true } : {}),
        ...(srcStr === 'ferry' || item.structure === 'ferry' ? { ferry: { bicycle: 'unknown' } } : {})
      }
      parts.push(desktopPart)
      cursor = last
    }
    assert(cursor === coords.length - 1, '轨迹来源未覆盖完整路线')
    if (providers.size > 1) protect('路书混合了不同算路引擎，当前仅支持只读预览')

    // Parse risks
    const risks: RouteRiskSegment[] = []
    assert(Array.isArray(t.risks), `轨迹 ${trackId} risks 字段无效`)
    for (const item of t.risks) {
      assert(isObject(item), '路书风险项无效')
      const kind = typeof item.kind === 'string' && VALID_RISK_KINDS.has(item.kind) ? (item.kind as RouteRiskSegment['kind']) : 'road-access'
      const access = item.access === 'prohibited' || item.access === 'unverified' ? item.access : undefined
      if (access === 'prohibited' || access === 'unverified') {
        protect('路书包含禁行或待核实通行风险，请在原端确认')
      }
      risks.push({
        kind,
        label: typeof item.label === 'string' ? item.label : '',
        distanceM: typeof item.distanceM === 'number' && Number.isFinite(item.distanceM) ? item.distanceM : 0,
        ...(access ? { access } : {}),
        coordinates: []
      })
    }

    const audit = t.audit
    if (audit !== 'complete' && audit !== 'partial' && audit !== 'unknown') {
      protect('路书包含未知审核状态')
    }

    const stats = computeStats(coords, parts)
    return {
      mode,
      coords,
      parts,
      risks,
      viaCoords,
      mergedStopIndices,
      mergedBreaks,
      auditIncomplete: audit !== 'complete',
      ...stats
    }
  }

  for (let i = 0; i < routeObj.legs.length; i++) {
    const legObj = routeObj.legs[i]
    assert(isObject(legObj), '路书分段项无效')
    if (hasSafetyKey(legObj)) protect('路书包含无法核验的分段通行条件')
    const legId = readIdentifier(legObj.id, legIdSet, '分段 ID')
    assert(legObj.from === wpIdList[i] && legObj.to === wpIdList[i + 1], '路书分段起终点不连续')

    const rawMode = legObj.mode
    let legMode: CyclingStrategy = 'cycle-main'
    if (typeof rawMode === 'string' && VALID_MODES.has(rawMode)) legMode = rawMode as CyclingStrategy
    else protect('路书使用了未知骑行策略')

    assert(Array.isArray(legObj.via), '路书分段 via 字段无效')
    const legVia: MeridianV1Via[] = legObj.via.map((v) => {
      assert(isObject(v), '路书 via 项无效')
      return {
        id: readIdentifier(v.id, undefined, 'via ID'),
        role: v.role === 'merged-stop' ? 'merged-stop' : 'bend',
        ll: readPoint(v.ll, false) as [number, number]
      }
    })
    assert(Array.isArray(legObj.mergedBreaks), '路书分段 mergedBreaks 字段无效')
    const legBreaks = legObj.mergedBreaks.map((x) => {
      assert(typeof x === 'number' && Number.isInteger(x), '合并切点必须为整数')
      return x
    })

    const selectedId = readIdentifier(legObj.selected, undefined, '轨迹 ID')
    assert(!usedTrackIds.has(selectedId), `轨迹 ID 重复引用: ${selectedId}`)
    const selected = parseTrackEntry(selectedId, waypoints[i], waypoints[i + 1], legMode, legVia, legBreaks)
    usedTrackIds.set(selectedId, { legIndex: i, slot: 0, coords: selected.coords })

    assert(Array.isArray(legObj.alternatives), '路书备选列表无效')
    const altTracks: ReturnType<typeof parseTrackEntry>[] = []
    for (let s = 0; s < legObj.alternatives.length; s++) {
      const altId = readIdentifier(legObj.alternatives[s], undefined, '备选轨迹 ID')
      assert(!usedTrackIds.has(altId), `轨迹 ID 重复引用: ${altId}`)
      const alt = parseTrackEntry(altId, waypoints[i], waypoints[i + 1], legMode, legVia, null)
      usedTrackIds.set(altId, { legIndex: i, slot: s + 1, coords: alt.coords })
      altTracks.push(alt)
      alternativeCount++
    }

    if (selected.mergedStopIndices.length > 0) mergedStopsByLeg[i] = selected.mergedStopIndices
    mergedStopCount += selected.mergedStopIndices.length
    bendCount += selected.viaCoords.length - selected.mergedStopIndices.length
    legModes.push(selected.mode)
    totalDistanceM += selected.distanceM
    allPoints.push(...selected.coords)

    const isAllDirect = selected.parts.length > 0 && selected.parts.every((p) => p.source === 'direct')
    const primaryAlt = altTracks[0]
    legs.push({
      id: `leg_${legId}`,
      fromIndex: i,
      toIndex: i + 1,
      fromWaypointId: waypoints[i].id,
      toWaypointId: waypoints[i + 1].id,
      mode: isAllDirect ? 'freehand' : selected.mode,
      viaCoords: selected.viaCoords.length ? selected.viaCoords : undefined,
      mergedBreaks: selected.mergedBreaks.length ? selected.mergedBreaks : undefined,
      coordinates: selected.coords,
      distanceM: selected.distanceM,
      ascentM: selected.ascentM,
      descentM: selected.descentM,
      parts: selected.parts,
      risks: selected.risks.length ? selected.risks : undefined,
      auditIncomplete: selected.auditIncomplete || undefined,
      ...(primaryAlt ? {
        originalPath: {
          coordinates: primaryAlt.coords,
          distanceM: primaryAlt.distanceM,
          ascentM: primaryAlt.ascentM,
          descentM: primaryAlt.descentM,
          parts: primaryAlt.parts,
          risks: primaryAlt.risks.length ? primaryAlt.risks : undefined,
          auditIncomplete: primaryAlt.auditIncomplete || undefined
        }
      } : {})
    })
  }

  const totalTrackFiles = [...entryBytes.keys()].filter((k) => k.startsWith('tracks/')).length
  assert(totalTrackFiles === usedTrackIds.size, '路书包含未引用的轨迹文件')

  // Check leg continuity
  for (let i = 1; i < legs.length; i++) {
    assertTrackJoin(legs[i - 1].coordinates, legs[i].coordinates, i)
  }

  // Restore cues
  const cuePoints: CuePoint[] = []
  assert(Array.isArray(routeObj.cues), '路书 cues 字段无效')
  const cueIds = new Set<string>()
  for (const item of routeObj.cues) {
    assert(isObject(item), '路书提示项无效')
    const id = readIdentifier(item.id, cueIds, '提示 ID')
    const trackId = readIdentifier(item.track, undefined, '提示关联轨迹')
    const trackInfo = usedTrackIds.get(trackId)
    assert(trackInfo, `提示引用了不存在的轨迹: ${trackId}`)
    const index = item.index
    assert(typeof index === 'number' && Number.isInteger(index) && index >= 0 && index < trackInfo.coords.length, '提示下标越界')
    const coord = trackInfo.coords[index]
    const rawKind = typeof item.kind === 'string' && VALID_CUE_KINDS.has(item.kind) ? (item.kind as CuePoint['type']) : 'generic'
    const text = typeof item.text === 'string' ? item.text : ''
    let offsetM = 0
    for (let k = 0; k < trackInfo.legIndex; k++) offsetM += legs[k].distanceM
    for (let k = 1; k <= index; k++) offsetM += distanceMeters(trackInfo.coords[k - 1], trackInfo.coords[k])
    cuePoints.push({
      id: `cp_${id}`,
      name: text,
      type: rawKind,
      lon: coord[0],
      lat: coord[1],
      distanceM: offsetM
    })
  }

  const createdBy = typeof manifest.createdBy === 'string' ? manifest.createdBy.slice(0, 120) : undefined
  const origin: MeridianProvenance = {
    documentId,
    revision,
    manifestHash,
    parentManifestSha256: rawParent,
    sourceDevice: parseSourceDevice(createdBy),
    createdBy
  }
  const summary: MeridianBookSummary = {
    name,
    distanceM: totalDistanceM,
    waypointCount: waypoints.length,
    legCount: legs.length,
    legModes,
    isMixedStrategy: new Set(legModes).size > 1,
    hasMissingElevation,
    alternativeCount,
    bendCount,
    mergedStopCount
  }
  return {
    name,
    waypoints,
    legs,
    mergedStopsByLeg,
    cuePoints,
    origin,
    readOnly: readOnlyReason,
    boundsText: formatBookBounds(allPoints),
    summary
  }
}
