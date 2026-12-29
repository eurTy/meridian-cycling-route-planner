import { readFileSync } from 'node:fs'
import { afterEach, expect, it } from 'vitest'
import { readMeridianBook, writeMeridianBook } from '../main/io/meridian-book'
import { buildRouteFitBytes, buildRouteGeoJson, buildRouteGpxXml } from '../main/io/route-exporter'
import { parseXmlTrackBuffer } from '../main/io/track-importer'
import { useAppStore } from '../renderer/src/store/useAppStore'
import { navigationExportIssue } from '../shared/geo'
import type { CuePoint, RouteLeg } from '../shared/types'
import { decodeFit, decodeGpx, metresPerDegree, readFixture } from './route-interop'

type Point = [number, number]
interface PlanInput {
  waypoints: Point[]
  legs: Pick<RouteLeg, 'mode' | 'coordinates' | 'distanceM'>[]
  cuePoints: CuePoint[]
  expected: { ridingM: number; sections: { startM: number; distanceM: number; waterM: number | null }[] }
}
interface Join {
  id: string
  gapM: number
  providerLeg: 0 | 1
  reviewOnly: boolean
  auditIncomplete: boolean
  coordinates: [Point, Point]
  expected: { cyclingDistance: number; navigationEligible: boolean }
}
const index = readFixture<{
  schemaVersion: number
  routes: {
    G01: { rt: string; plan: string }
    G02: { rt: string; gpx: string; reference: string; pointTimes: number }
    G03: { rt: string; legacyBook: string; reference: string }
    G04: { rt: string; plan: string; gpx: string; book: string }
    G05: { rt: string; gpx: string; expected: {
      points: number; start: string; durationS: number; sectionsM: number[]; cyclingDistance: number
    } }
    G06: { rt: string; matrix: string }
  }
  joins: { rt: string; base: string; source: 'amap'; cases: Join[] }
}>('route-cases.json')
const { routes, joins } = index
const bytes = (file: string) => readFileSync(new URL('../../docs/interop/fixtures/' + file, import.meta.url))
const initial = useAppStore.getState()
afterEach(() => useAppStore.setState(initial, true))

function loadPlan(file: string) {
  const { waypoints, legs, cuePoints, expected } = readFixture<PlanInput>(file)
  useAppStore.setState({
    waypoints: waypoints.map(([lon, lat], i) => ({ id: 'w' + i, lon, lat })),
    legs: legs.map((leg, i) => ({
      ...leg, id: 'l' + i, fromIndex: i, toIndex: i + 1, ascentM: 0, descentM: 0,
      fromWaypointId: 'w' + i, toWaypointId: 'w' + (i + 1),
      parts: leg.mode === 'transfer' ? undefined :
        [{ startIndex: 0, endIndex: leg.coordinates.length - 1, source: 'local-brouter' }]
    })),
    cuePoints
  })
  return { plan: useAppStore.getState().getRoutePlan(), expected }
}

it('binds all twelve fixtures to the seven regressions, including both one-flag alternatives', () => {
  expect(index.schemaVersion).toBe(1)
  expect(Object.fromEntries(Object.entries(routes).map(([key, row]) => [key, row.rt]))).toEqual({
    G01: 'RT-01', G02: 'RT-02', G03: 'RT-03', G04: 'RT-05', G05: 'RT-04', G06: 'RT-07'
  })
  expect(routes.G02.reference).toBe('G01')
  expect(routes.G03.reference).toBe('G01')
  expect(joins).toMatchObject({ rt: 'RT-06', base: 'G04', source: 'amap' })
  expect(joins.cases.map(c => c.expected.navigationEligible)).toEqual([true, true, false, false, false, false])
  expect(joins.cases.map(c => [c.id, c.gapM, c.providerLeg, c.reviewOnly, c.auditIncomplete])).toEqual([
    ['G07', 0, 0, true, true], ['G08', 2, 0, true, true], ['G09', 30, 0, true, false],
    ['G10', 250, 0, true, true], ['G11', 251, 0, true, true], ['G12', 30, 1, false, true]
  ])
  const doc = readFileSync(new URL('../../docs/interop/route-contract.md', import.meta.url), 'utf8')
  const documented = Array.from(doc.matchAll(/^\|\s*(G\d\d)\s*\|\s*(RT-\d\d)\s*\|/gm), m => [m[1], m[2]])
  expect(documented).toEqual([
    ...Object.entries(routes).map(([id, route]) => [id, route.rt]),
    ...joins.cases.map(c => [c.id, joins.rt])
  ])
})

it('G01 / RT-01 keeps transfer endpoints without a line in the editable draft', () => {
  const { plan, expected } = loadPlan(routes.G01.plan)
  const features = buildRouteGeoJson(plan).features
  expect(plan.totalDistanceM).toBe(expected.ridingM)
  expect(features[1]).toMatchObject({ geometry: null, properties: {
    mode: 'transfer', distanceM: 0, waypoints: plan.waypoints.slice(1, 3).map(p => [p.lon, p.lat])
  } })
  expect(features.filter(f => f.properties?.cueType === 'water')).toMatchObject([
    { properties: { name: 'Water', distanceM: expected.sections[0].waterM } }
  ])
})

it('G02 / RT-02 sees a GPX break and no trackpoint time despite metadata time', () => {
  const { gpx, pointTimes } = routes.G02
  const track = parseXmlTrackBuffer(bytes(gpx).toString('utf8'), 'gpx', gpx, 'synthetic')
  expect(track.points).toHaveLength(5)
  expect(track.points.filter(p => p.timeMs != null)).toHaveLength(pointTimes)
  expect(track.startedAt).toBeNull()
  expect(track.anomalies).toContainEqual(expect.objectContaining({
    type: 'timer_pause', startIndex: 2, endIndex: 3, gapDistanceM: 5000
  }))
})

it('G03 / RT-03 does not infer transfer intent from a legacy direct line', async () => {
  const opened = await readMeridianBook(bytes(routes.G03.legacyBook))
  expect(opened.legs[1]).toMatchObject({ mode: 'freehand', parts: [{ source: 'direct' }] })
  expect(opened.cuePoints).toMatchObject([{ type: 'water', name: 'Water', distanceM: 500 }])
})

it('G04 / RT-05 agrees across the continuous source, GPX, book and FIT', async () => {
  const { plan, expected } = loadPlan(routes.G04.plan)
  const book = await readMeridianBook(bytes(routes.G04.book))
  const gpx = parseXmlTrackBuffer(bytes(routes.G04.gpx).toString('utf8'), 'gpx', routes.G04.gpx, 'synthetic')
  expect(gpx.points.map(p => p.lon * metresPerDegree)).toEqual(
    [0, 500, 1000, 2000].map(m => expect.closeTo(m, 1)))
  expect(book.summary.distanceM).toBe(expected.ridingM)
  expect(book.legs.map(l => l.mode)).toEqual(['cycle-main', 'cycle-main'])
  expect(decodeFit(plan)).toMatchObject({
    distanceM: expected.ridingM, cues: [{ type: 'water', distance: expected.sections[0].waterM }]
  })
})

it('G05 / RT-04 separates the ten-minute pause in a timed history', () => {
  const { gpx, expected } = routes.G05
  const track = parseXmlTrackBuffer(bytes(gpx).toString('utf8'), 'gpx', gpx, 'synthetic')
  expect(track.points).toHaveLength(expected.points)
  const start = Date.parse(expected.start)
  expect(track.points.map(p => p.timeMs)).toEqual([0, 60, 120, 720, 780, expected.durationS].map(t => start + t * 1000))
  const lengths = track.subTracks.map(points => points.slice(1).reduce((sum, p, i) =>
    sum + Math.abs(p.lon - points[i].lon) * metresPerDegree, 0))
  expect(lengths).toEqual(expected.sectionsM.map(m => expect.closeTo(m, 5)))
  expect(lengths.reduce((a, b) => a + b, 0)).toBeCloseTo(expected.cyclingDistance, 5)
})

it('G06 / RT-07 requires all four lengths and their continuous controls', () => {
  const matrix = readFixture<{ id: string; gapM: number; cases: {
    legs: number; continuousM: number; expectedM: number
  }[] }>(routes.G06.matrix)
  expect([matrix.id, matrix.gapM]).toEqual(['G06', 2])
  expect(matrix.cases.map(c => [c.legs, c.continuousM, c.expectedM])).toEqual([
    [2, 2000, 1998], [3, 3000, 2996], [6, 6000, 5990], [11, 11000, 10980]
  ])
})

it.each(['unverified', 'prohibited'] as const)('retains %s access on a continuous review-only AMap path through v1', async access => {
  const { plan } = loadPlan(routes.G04.plan)
  const [first, next] = plan.legs
  const coordinates = first.coordinates
  const path = { coordinates, distanceM: first.distanceM, ascentM: 0, descentM: 0,
    parts: [{ source: 'amap-cycling' as const, startIndex: 0, endIndex: coordinates.length - 1 }],
    risks: [{ kind: 'bridge' as const, label: 'Bridge', access, coordinates, distanceM: 30 }] }
  useAppStore.setState({ legs: [{ ...first, review: {
    reason: 'strategy', label: 'AMap', amapUrl: '', options: [],
    alternatives: [{ id: 'preview', section: 0, source: 'amap', reviewOnly: true, anchor: [0, 0], path }]
  } }, next] })
  useAppStore.getState().selectRouteAlternative(first.id, 'preview')
  const { bytes } = await writeMeridianBook(useAppStore.getState().buildMeridianBookInput())
  const book = await readMeridianBook(bytes)
  expect(book.readOnly).toContain('通行风险')
  expect(book.legs[0]).toMatchObject({ coordinates, auditIncomplete: true, risks: [{ access }] })
  if (access === 'prohibited') expect(navigationExportIssue(book.legs)).toContain('禁骑')
  else expect(navigationExportIssue(book.legs)).toBeUndefined()
})

it.each(joins.cases)('$id / RT-06 selects AMap leg $providerLeg with a $gapM m gap', async row => {
  const { plan } = loadPlan(routes.G04.plan)
  const { providerLeg: i, coordinates, expected } = row
  const leg = plan.legs[i]
  const distanceM = Math.abs(coordinates[1][0] - coordinates[0][0]) * metresPerDegree
  expect(coordinates.map(p => p[1])).toEqual([0, 0])
  expect(Math.abs(coordinates[1 - i][0] - plan.waypoints[1].lon) * metresPerDegree).toBeCloseTo(row.gapM, 6)
  expect(distanceM + plan.legs[1 - i].distanceM).toBeCloseTo(expected.cyclingDistance, 6)
  const legs = plan.legs.slice()
  legs[i] = { ...leg, review: {
    reason: 'strategy', label: row.id, amapUrl: '', options: [],
    alternatives: [{
      id: row.id, section: 0, source: joins.source, reviewOnly: row.reviewOnly, anchor: coordinates[0],
      path: {
        coordinates: structuredClone(coordinates), distanceM: Math.round(distanceM), ascentM: 0, descentM: 0,
        auditIncomplete: row.auditIncomplete, parts: [{ source: 'amap-cycling', startIndex: 0, endIndex: 1 }]
      }
    }]
  } }
  useAppStore.setState({ legs })
  useAppStore.getState().selectRouteAlternative(leg.id, row.id)
  const selected = useAppStore.getState().getRoutePlan()
  expect(selected.legs[i].selectedAlternativeId).toBe(row.id)
  expect(selected.legs[i].review?.alternatives?.[0]).toMatchObject({
    reviewOnly: row.reviewOnly, path: { coordinates, auditIncomplete: row.auditIncomplete }
  })
  expect.soft(selected.totalDistanceM, 'ridden edges only').toBe(expected.cyclingDistance)
  const active = { coordinates, distanceM: Math.round(distanceM), parts: [{ source: 'amap-cycling', startIndex: 0, endIndex: 1 }] }
  expect.soft(useAppStore.getState().legs[i]).toMatchObject(active)
  expect.soft(selected.legs[i]).toMatchObject(active)
  const issue = navigationExportIssue(selected.legs)
  const input = useAppStore.getState().buildMeridianBookInput()
  if (!expected.navigationEligible) {
    const refusal = /未接通|骑行直连|未经核实的连接/
    expect.soft(issue, 'navigation gate').toEqual(expect.stringMatching(refusal))
    expect.soft(() => buildRouteGpxXml(selected), 'GPX').toThrow(refusal)
    expect.soft(() => buildRouteFitBytes(selected), 'FIT').toThrow(refusal)
    expect.soft(buildRouteGeoJson(selected).features[i]).toMatchObject({
      geometry: { coordinates }, properties: { draftOnly: true, navigationWarning: expect.stringMatching(refusal) }
    })
    await expect(writeMeridianBook(input)).rejects.toThrow(/断点/)
    useAppStore.getState().undoPlanner()
    expect(decodeFit(useAppStore.getState().getRoutePlan()).distanceM).toBe(2000)
    useAppStore.getState().redoPlanner()
    const replay = useAppStore.getState().getRoutePlan()
    expect(replay.legs[i]).toMatchObject(active)
    expect(navigationExportIssue(replay.legs)).toMatch(refusal)
  } else {
    expect(issue).toBeUndefined()
    const gpxM = decodeGpx(selected).segments.reduce((sum, segment) => sum + segment.distanceM, 0)
    expect.soft(gpxM, 'within GPX sections').toBeCloseTo(expected.cyclingDistance, 1)
    expect.soft(decodeFit(selected).distanceM, 'last FIT record').toBe(expected.cyclingDistance)
    const book = await readMeridianBook((await writeMeridianBook(input)).bytes)
    expect(book.legs[i]).toMatchObject({ coordinates, auditIncomplete: true })
    expect(book.summary.distanceM).toBeCloseTo(expected.cyclingDistance, 6)
    expect(navigationExportIssue(book.legs)).toBeUndefined()
  }
})
