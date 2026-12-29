import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { readMeridianBook } from '../main/io/meridian-book'
import { buildRouteFitBytes } from '../main/io/route-exporter'
import { useAppStore } from '../renderer/src/store/useAppStore'
import { navigationExportIssue } from '../shared/geo'
import { transferSections } from '../shared/transfer-sections'
import type { CuePoint, RouteLeg, RoutePlan, RouteWaypoint } from '../shared/types'
import { decodeFit, decodeGpx, metresPerDegree, readFixture, writeBookOrRefuseTransfer } from './route-interop'

interface Fixture {
  name: string
  waypoints: [number, number][]
  legs: Pick<RouteLeg, 'mode' | 'coordinates' | 'distanceM'>[]
  cuePoints: CuePoint[]
  expected: {
    ridingM: number
    sections: { startM: number; distanceM: number; waterM: number | null }[]
  }
}

const state = useAppStore.getState
const initial = state()
afterEach(() => useAppStore.setState(initial, true))

const wp = ([lon, lat]: [number, number], i: number): RouteWaypoint => ({ id: 'w' + i, lon, lat })

function planFrom(fixture: Fixture) {
  const waypoints = fixture.waypoints.map(wp)
  const legs = fixture.legs.map((leg, i): RouteLeg => ({
    ...leg, id: 'l' + i, fromIndex: i, toIndex: i + 1,
    fromWaypointId: waypoints[i].id, toWaypointId: waypoints[i + 1].id,
    ascentM: 0, descentM: 0,
    parts: leg.mode === 'transfer' ? undefined :
      [{ startIndex: 0, endIndex: leg.coordinates.length - 1, source: 'local-brouter' }]
  }))
  useAppStore.setState({ routeName: fixture.name, waypoints, legs, cuePoints: fixture.cuePoints })
  return state().getRoutePlan()
}

function expectWater(cues: CuePoint[]) {
  expect(cues).toMatchObject([{ name: 'Water', type: 'water', lat: 0 }])
  expect(cues[0].detached).not.toBe(true)
  expect(cues[0].lon * metresPerDegree).toBeCloseTo(500, 5)
  expect(cues[0].distanceM).toBeCloseTo(500, 5)
}

function expectGpx(plan: RoutePlan, { sections }: Fixture['expected']) {
  const gpx = decodeGpx(plan)
  expect(gpx.cues).toMatchObject([{ name: 'Water', type: 'water' }])
  expect(gpx.cues[0].eastM).toBeCloseTo(500, 1)
  expect.soft(gpx.segments, 'GPX riding sections').toEqual(sections.map(({ startM, distanceM }) => ({
    startM: expect.closeTo(startM, 1),
    endM: expect.closeTo(startM + distanceM, 1),
    distanceM: expect.closeTo(distanceM, 1)
  })))
}

function expectFit(plan: RoutePlan, { sections }: Fixture['expected']) {
  if (sections.length > 1) expect.soft(() => buildRouteFitBytes(plan)).toThrow('分开导出')
  const metresPerSemicircleUnit = metresPerDegree * 180 / 2147483648
  const courses = transferSections(plan).map(decodeFit).map(({ records, distanceM, cues }) => ({
    startM: Number(records[0].positionLong) * metresPerSemicircleUnit,
    endM: Number(records.at(-1)!.positionLong) * metresPerSemicircleUnit,
    distanceM,
    cues: cues.map(({ name, type, distance }) => ({ name, type, distance }))
  }))
  expect.soft(courses, 'decoded FIT courses').toEqual(sections.map(({ startM, distanceM, waterM }) => ({
    startM: expect.closeTo(startM, 1),
    endM: expect.closeTo(startM + distanceM, 1),
    distanceM,
    cues: waterM === null ? [] : [{ name: 'Water', type: 'water', distance: waterM }]
  })))
}

describe.each(['transfer-water.json', 'continuous-water.json'])('desktop interchange / %s', file => {
  let fixture: Fixture
  let plan: RoutePlan
  beforeEach(() => {
    fixture = readFixture<Fixture>(file)
    plan = planFrom(structuredClone(fixture))
    expect(plan.totalDistanceM).toBe(fixture.expected.ridingM)
    expect(plan.legs).toMatchObject(fixture.legs)
    expect(navigationExportIssue(plan.legs)).toBeUndefined()
    expectWater(plan.cuePoints)
    if (file === 'transfer-water.json') {
      const [, a, b] = plan.waypoints
      expect((b.lon - a.lon) * metresPerDegree).toBeCloseTo(5000, 5)
      expect(plan.legs[1]).toMatchObject({ mode: 'transfer', coordinates: [], distanceM: 0 })
    }
  })

  async function exchange() {
    const input = state().buildMeridianBookInput()
    expect(input.legs.map(({ leg }) => leg)).toMatchObject(fixture.legs)
    expectWater(input.cuePoints)
    const written = await writeBookOrRefuseTransfer(input)
    if (written === null) {
      expect(file).toBe('transfer-water.json')
      return null
    }
    const opened = await readMeridianBook(written.bytes)
    if (file === 'continuous-water.json') expect(opened.readOnly).toBeNull()
    return { written, opened }
  }

  it('exports only riding geometry and a single Water waypoint in GPX', () => {
    expectGpx(plan, fixture.expected)
  })

  it('exports one FIT course per riding section with Water only in the first course', () => {
    expectFit(plan, fixture.expected)
  })

  it('keeps the 500 m Water cue through the .meridian roundtrip', async () => {
    const result = await exchange()
    if (result) expectWater(result.opened.cuePoints)
  })

  it('preserves 2000 m and every section boundary at write and read, or explicitly refuses a transfer', async () => {
    const result = await exchange()
    if (!result) return
    const { written, opened } = result
    const { ridingM } = fixture.expected
    expect.soft(written.summary.distanceM, 'writer summary').toBeCloseTo(ridingM, 5)
    expect.soft(opened.summary.distanceM, 'reader summary').toBeCloseTo(ridingM, 5)
    expect.soft(opened.legs.map(leg => [leg.fromIndex, leg.toIndex])).toEqual(fixture.legs.map((_, i) => [i, i + 1]))
    expect.soft(opened.legs.map(leg => leg.mode)).toEqual(fixture.legs.map(leg => leg.mode))
    for (const [i, leg] of fixture.legs.entries()) {
      expect.soft(opened.legs[i].distanceM, 'leg ' + i).toBeCloseTo(leg.distanceM, 5)
      expect.soft(opened.legs[i].coordinates).toEqual(leg.coordinates)
      expect.soft(opened.legs[i].parts?.some(p => p.source === 'direct'), 'direct leg ' + i).not.toBe(true)
    }
    useAppStore.setState({ waypoints: opened.waypoints, legs: opened.legs, cuePoints: opened.cuePoints })
    const restored = state().getRoutePlan()
    expect.soft(restored.totalDistanceM, 'reopened plan').toBeCloseTo(ridingM, 5)
    expect(navigationExportIssue(restored.legs)).toBeUndefined()
    expectGpx(restored, fixture.expected)
    expectFit(restored, fixture.expected)
  })
})
