import type {
  CuePoint,
  CyclingStrategy,
  RouteAlternative,
  RouteLeg,
  RoutePart,
  RouteRiskSegment,
  RouteWaypoint
} from './types'

export const MERIDIAN_BOOK_FORMAT = 'meridian' as const
export const MERIDIAN_BOOK_VERSION = 1 as const
export const MERIDIAN_BOOK_MIME = 'application/vnd.meridian.route+zip' as const
export const MERIDIAN_BOOK_EXT = 'meridian' as const

export const MERIDIAN_TRANSFER_MESSAGE = '当前 .meridian 格式不支持无损导出含换乘的路线。请按骑行段分别导出 FIT，或选择「发送至手机」分段发送。'

export class MeridianTransferUnsupportedError extends Error {
  readonly code = 'MERIDIAN_V1_TRANSFER_UNSUPPORTED'
  constructor() {
    super(MERIDIAN_TRANSFER_MESSAGE)
    this.name = 'MeridianTransferUnsupportedError'
  }
}

export const MERIDIAN_LIMITS = {
  zipBytes: 16 * 1024 * 1024,
  expandedBytes: 32 * 1024 * 1024,
  entryBytes: 8 * 1024 * 1024,
  manifestBytes: 2 * 1024 * 1024,
  maxEntries: 4096,
  maxPoints: 150_000,
  maxWaypoints: 4096,
  maxLegDistanceM: 250_000
} as const

export type MeridianSourceDevice = 'desktop' | 'android' | 'unknown'

export function parseSourceDevice(createdBy: unknown): MeridianSourceDevice {
  if (typeof createdBy !== 'string') return 'unknown'
  if (/android/i.test(createdBy)) return 'android'
  if (/desktop|windows|meridian\/1/i.test(createdBy)) return 'desktop'
  return 'unknown'
}

export interface MeridianProvenance {
  documentId: string
  revision: number
  manifestHash: string
  parentManifestSha256: string | null
  sourceDevice?: MeridianSourceDevice
  createdBy?: string
}

export interface MeridianBookCopyMeta {
  id: string
  name: string
  documentId: string
  revision: number
  manifestHash?: string
  parentManifestSha256?: string | null
  sourceDevice: MeridianSourceDevice
  distanceM: number
  waypointCount: number
  legCount: number
  savedAt: string
  bytes: number
}

export interface MeridianBookLegInput {
  leg: RouteLeg
  mergedStops?: number[]
}

export interface MeridianBookInput {
  name: string
  waypoints: RouteWaypoint[]
  legs: MeridianBookLegInput[]
  cuePoints: CuePoint[]
}

export interface MeridianBookSummary {
  name: string
  distanceM: number
  waypointCount: number
  legCount: number
  legModes: CyclingStrategy[]
  isMixedStrategy: boolean
  hasMissingElevation: boolean
  alternativeCount: number
  bendCount: number
  mergedStopCount: number
}

export interface MeridianBookOpenResult {
  name: string
  waypoints: RouteWaypoint[]
  legs: RouteLeg[]
  mergedStopsByLeg: Record<number, number[]>
  cuePoints: CuePoint[]
  origin: MeridianProvenance
  readOnly: string | null
  boundsText: string
  summary: MeridianBookSummary
}

export interface MeridianBookExportResult {
  savedPath: string
  origin: MeridianProvenance
  bytesWritten: number
}

export interface LanInterfaceInfo {
  name: string
  address: string
  netmask: string
  cidr: string | null
  virtual: boolean
}

export interface LanTransferStartRequest {
  input: MeridianBookInput
  origin?: MeridianProvenance | null
  preferredAddress?: string
}

export interface LanTransferStartResult {
  url: string
  qrDataUrl: string
  address: string
  port: number
  expiresAt: number
  interfaces: LanInterfaceInfo[]
  boundsText: string
  summary: MeridianBookSummary
}

export interface LanTransferIncomingEvent {
  source: 'file' | 'lan'
  book: MeridianBookOpenResult
  filePath?: string
}

export interface MeridianV1ManifestEntry {
  path: string
  bytes: number
  sha256: string
}

export interface MeridianV1Manifest {
  format: typeof MERIDIAN_BOOK_FORMAT
  version: typeof MERIDIAN_BOOK_VERSION
  documentId: string
  revision: number
  parentManifestSha256: string | null
  crs: 'EPSG:4326'
  positionOrder: 'lon,lat,eleM'
  createdBy: string
  entries: MeridianV1ManifestEntry[]
}

export interface MeridianV1Via {
  id: string
  role: 'bend' | 'merged-stop'
  ll: [number, number]
}

export interface MeridianV1Part {
  first: number
  last: number
  source: 'local-brouter' | 'online-brouter' | 'amap' | 'ferry' | 'direct'
  profile?: string
  structure?: 'bridge' | 'tunnel' | 'ferry' | 'direct'
  gradeUnknown?: boolean
  roadRef?: string
}

export interface MeridianV1Risk {
  kind: RouteRiskSegment['kind']
  label: string
  distanceM: number
  access?: RouteRiskSegment['access']
}

export interface MeridianV1Track {
  id: string
  positions: [number, number, number | null][]
  parts: MeridianV1Part[]
  risks: MeridianV1Risk[]
  audit: 'complete' | 'partial' | 'unknown'
  mode?: CyclingStrategy
  via?: MeridianV1Via[]
  mergedBreaks?: number[]
}

export interface MeridianV1Leg {
  id: string
  from: string
  to: string
  mode: CyclingStrategy
  via: MeridianV1Via[]
  selected: string
  alternatives: string[]
  mergedBreaks: number[]
}

export interface MeridianV1Route {
  name: string
  waypoints: { id: string; ll: [number, number]; label: string; region: string }[]
  avoid: { id: string; ll: [number, number]; radiusM: number }[]
  legs: MeridianV1Leg[]
  cues: { id: string; kind: CuePoint['type']; track: string; index: number; text: string }[]
}

export function formatBookBounds(points: readonly (readonly [number, number] | readonly [number, number, number?])[]): string {
  let west = 180
  let east = -180
  let south = 90
  let north = -90
  for (const p of points) {
    const lon = p[0]
    const lat = p[1]
    if (!Number.isFinite(lon) || !Number.isFinite(lat)) continue
    if (lon < west) west = lon
    if (lon > east) east = lon
    if (lat < south) south = lat
    if (lat > north) north = lat
  }
  if (west > east) return '尚无路线'
  return `经度 ${west.toFixed(4)} 至 ${east.toFixed(4)}，纬度 ${south.toFixed(4)} 至 ${north.toFixed(4)}`
}

export type { RouteAlternative, RoutePart }
