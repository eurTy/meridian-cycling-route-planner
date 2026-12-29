// Verify both inputs first. --jvm writes the freshly encoded continuous book to stdout.
// node node_modules/vite-node/vite-node.mjs --config vitest.config.ts --mode test android/tools/desktop-interop-fixtures.ts
import assert from 'node:assert/strict'
import crypto from 'node:crypto'
import { readFileSync } from 'node:fs'
import { mock } from 'node:test'
import { readMeridianBook, writeMeridianBook } from '../../src/main/io/meridian-book'
import { buildRouteGpxXml } from '../../src/main/io/route-exporter'
import { useAppStore } from '../../src/renderer/src/store/useAppStore'
import { MeridianTransferUnsupportedError } from '../../src/shared/meridian-book'
import type { CuePoint, RouteLeg } from '../../src/shared/types'

const root = new URL('../../docs/interop/fixtures/', import.meta.url)

function checkInput(file: string, bytes: Uint8Array) {
  const stored = readFileSync(new URL(file, root))
  const actual = file.endsWith('.gpx') ? Buffer.from(stored.toString('utf8').replace(/\r\n/g, '\n')) : stored
  assert.ok(actual.equals(bytes), file + ' differs from the desktop encoder. Review the input before replacing it.')
}

function prepare(id: string) {
  const source: {
    name: string
    waypoints: [number, number][]
    legs: Pick<RouteLeg, 'mode' | 'coordinates' | 'distanceM'>[]
    cuePoints: CuePoint[]
    expected: { ridingM: number }
  } = JSON.parse(readFileSync(new URL(id + '.json', root), 'utf8'))
  const waypoints = source.waypoints.map(([lon, lat], i) => ({ id: 'w' + i, lon, lat }))
  const legs = source.legs.map((leg, i): RouteLeg => ({
    ...leg, id: 'l' + i, fromIndex: i, toIndex: i + 1,
    fromWaypointId: waypoints[i].id, toWaypointId: waypoints[i + 1].id,
    ascentM: 0, descentM: 0,
    parts: leg.mode === 'transfer' ? undefined :
      [{ startIndex: 0, endIndex: leg.coordinates.length - 1, source: 'local-brouter' }]
  }))
  useAppStore.setState({ routeName: source.name, waypoints, legs, cuePoints: source.cuePoints })
  const plan = useAppStore.getState().getRoutePlan()
  const input = useAppStore.getState().buildMeridianBookInput()
  assert.equal(plan.totalDistanceM, source.expected.ridingM)
  assert.deepEqual(input.legs.map(({ leg }) => leg.mode), source.legs.map(leg => leg.mode))
  assert.deepEqual(input.cuePoints.map(c => [c.name, c.distanceM]), [['Water', 500]])
  checkInput(id + '-desktop.gpx', Buffer.from(buildRouteGpxXml(plan)))
  return { source, input }
}

async function verifyTransfer() {
  const { input, source } = prepare('transfer-water')
  const control = structuredClone(input)
  const link = control.legs[1].leg
  assert.equal(link.mode, 'transfer')
  assert.deepEqual(link.coordinates, [])
  assert.equal(link.distanceM, 0)
  await assert.rejects(writeMeridianBook(input), MeridianTransferUnsupportedError)

  // G03 lost its type in v1. A genuine freehand still produces those exact historical bytes.
  link.mode = 'freehand'
  link.coordinates = source.waypoints.slice(1, 3)
  link.distanceM = 5000
  const direct = await writeMeridianBook(control)
  checkInput('transfer-water-desktop.meridian', direct.bytes)
  assert.equal((await readMeridianBook(direct.bytes)).legs[1].mode, 'freehand')
}

async function encodeContinuous() {
  const { input, source } = prepare('continuous-water')
  const book = await writeMeridianBook(input)
  assert.equal(book.summary.distanceM, source.expected.ridingM)
  const opened = await readMeridianBook(book.bytes)
  assert.equal(opened.origin.parentManifestSha256, null)
  assert.equal(opened.summary.distanceM, source.expected.ridingM)
  assert.deepEqual(opened.legs.map(l => l.mode), source.legs.map(l => l.mode))
  assert.deepEqual(opened.cuePoints.map(c => [c.name, c.distanceM]), [['Water', 500]])
  checkInput('continuous-water-desktop.meridian', book.bytes)
  return book.bytes
}

mock.timers.enable({ apis: ['Date'], now: Date.UTC(2026, 0, 1) })
let documentId = '00000000-0000-4000-8000-000000000001'
mock.method(crypto, 'randomUUID', () => documentId)
try {
  await verifyTransfer()
  documentId = '00000000-0000-4000-8000-000000000002'
  const bytes = await encodeContinuous()
  if (process.argv.includes('--jvm')) process.stdout.write(bytes)
  else console.log('Transfer refused, G03 freehand matched, continuous book verified:', bytes.length, 'bytes')
} finally {
  mock.restoreAll()
  mock.timers.reset()
}
