import { afterEach, expect, it, vi } from 'vitest'
import { parsePlan } from '../main/strava/routes'
import { useAppStore } from '../renderer/src/store/useAppStore'
import type { Coord } from '../shared/types'

const state = useAppStore.getState
const line: Coord[] = [[115, 28, 10], [115.01, 28.01, 11], [115.02, 28, 12], [115.03, 28.01, 13], [115.04, 28, 14]]
const segment = '<trkseg>' + line.map(([x, y, z]) =>
  '<trkpt lon="' + x + '" lat="' + y + '"><ele>' + z + '</ele></trkpt>').join('') + '</trkseg>'
const source = '<gpx><trk>' + segment + '</trk></gpx>'
const route = vi.fn(async (coordinates: Coord[]) =>
  ({ coordinates, source: 'direct', distanceM: 1, ascentM: 0, descentM: 0 }))

afterEach(() => {
  vi.unstubAllGlobals()
  route.mockClear()
  useAppStore.setState(useAppStore.getInitialState(), true)
})

it('edits a track-only GPX in the planner without reducing its adjoining shapes to straight lines', async () => {
  vi.stubGlobal('window', { roadplan: { computeRoute: route } })
  useAppStore.setState({ mode: 'footprint', bookReadOnly: 'previous', activeModal: 'strava' })
  state().startPlan(parsePlan(source, 'test'))
  expect(state()).toMatchObject({ mode: 'planner', activeModal: 'none', bookReadOnly: null })
  expect(state().legs[0].coordinates).toEqual(line)
  await state().insertWaypointAtLeg(0, 115.02, 28)
  expect(state().waypoints).toHaveLength(3)
  await state().moveWaypoint(1, 115.02, 28.002)
  expect(state().legs[0].coordinates[1]).toEqual(line[1])
  expect(state().legs[1].coordinates[1]).toEqual(line[3])
  await state().removeWaypoint(1)
  expect(state().legs[0].coordinates).toEqual([line[0], line[1], line[3], line[4]])
  expect(route).not.toHaveBeenCalled()
})

it('reverses and edits one track without bridging the gap or changing its neighbor', async () => {
  vi.stubGlobal('window', { roadplan: { computeRoute: route } })
  const xml = source.replace(segment, segment + segment.replaceAll('115', '116'))
  state().startPlan(parsePlan(xml, 'two tracks'))
  await state().reverseRoute()
  expect(state().legs[2].coordinates).toEqual([...line].reverse())
  const other = state().legs[0].coordinates
  await state().insertWaypointAtLeg(2, 115.018, 27.98)
  expect(state().legs[0].coordinates).toEqual(other)
  expect(state().legs[1]).toMatchObject({ mode: 'transfer', coordinates: [], distanceM: 0 })
  const edited = state().legs.slice(2).flatMap(l => l.coordinates)
  expect(edited).toEqual(expect.arrayContaining(line))
  expect(route).not.toHaveBeenCalled()
})

it('keeps cues on the same freehand geometry after dragging an endpoint and reversing', async () => {
  vi.stubGlobal('window', { roadplan: { computeRoute: route } })
  state().startPlan(parsePlan(source, 'test'))
  state().addCuePoint({ name: 'Spring', type: 'water', lon: line[1][0], lat: line[1][1] })
  const distance = state().cuePoints[0].distanceM
  await state().moveWaypoint(0, 114.98, 28)
  const moved = state().cuePoints[0]
  expect(moved.detached).toBeFalsy()
  expect(moved.distanceM).toBeGreaterThan(distance)
  expect(moved.anchor?.legId).toBe(state().legs[0].id)
  await state().reverseRoute()
  const [leg] = state().legs
  expect(leg.mode).toBe('freehand')
  expect(leg.coordinates.slice(0, 4)).toEqual(line.slice(1).reverse())
  expect(state().cuePoints[0].anchor?.legId).toBe(leg.id)
  expect(state().cuePoints[0].distanceM).toBeCloseTo(leg.distanceM - moved.distanceM, 0)
  expect(route).not.toHaveBeenCalled()
})

it('reverses a two-stop track when exchanging the rows in the sidebar', async () => {
  vi.stubGlobal('window', { roadplan: { computeRoute: route } })
  state().startPlan(parsePlan(source, 'test'))
  await state().reorderWaypoints(1, 0)
  expect(route).not.toHaveBeenCalled()
  expect(state().legs[0].coordinates).toEqual([...line].reverse())
  expect(state().legs[0].mode).toBe('freehand')
})

it('changes the start from search without rerouting the rest of a track', async () => {
  vi.stubGlobal('window', { roadplan: { computeRoute: route } })
  state().startPlan(parsePlan(source, 'test'))
  await state().setStartWaypoint(114.98, 28, 'Park')
  expect(route).not.toHaveBeenCalled()
  expect(state().waypoints[0].label).toBe('Park')
  expect(state().legs[0].coordinates.slice(1)).toEqual(line.slice(1))
})
