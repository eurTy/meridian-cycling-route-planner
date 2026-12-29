// From the repository root with the installed desktop dependencies:
// node node_modules/vite-node/vite-node.mjs --config vitest.config.ts --mode test android/tools/desktop-interop-fixtures.ts
// Default to verification. Pass --create only for new inputs. Never regenerate JSON expectations.
import assert from 'node:assert/strict'
import crypto from 'node:crypto'
import { existsSync, readFileSync, writeFileSync } from 'node:fs'
import { mock } from 'node:test'
import { readMeridianBook, writeMeridianBook } from '../../src/main/io/meridian-book'
import { buildRouteGpxXml } from '../../src/main/io/route-exporter'
import { useAppStore } from '../../src/renderer/src/store/useAppStore'
import type { CuePoint, RouteLeg } from '../../src/shared/types'

const root = new URL('../../docs/interop/fixtures/', import.meta.url)
const create = process.argv.includes('--create')

function checkInput(file: string, bytes: Uint8Array) {
  const url = new URL(file, root)
  if (create && !existsSync(url)) writeFileSync(url, bytes, { flag: 'wx' })
  const stored = readFileSync(url)
  const actual = file.endsWith('.gpx') ? Buffer.from(stored.toString('utf8').replace(/\r\n/g, '\n')) : stored
  assert.ok(actual.equals(bytes), file + ' differs from the desktop encoder. Review the input before replacing it.')
}

async function encode(id: string) {
  const source: {
    name: string
    waypoints: [number, number][]
    legs: Pick<RouteLeg, 'mode' | 'coordinates' | 'distanceM'>[]
    cuePoints: CuePoint[]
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
  const book = await writeMeridianBook(input)
  const opened = await readMeridianBook(book.bytes)
  assert.equal(opened.origin.parentManifestSha256, null)
  const gpx = buildRouteGpxXml(plan)
  checkInput(id + '-desktop.gpx', Buffer.from(gpx))
  checkInput(id + '-desktop.meridian', book.bytes)
  console.log(id, { planM: plan.totalDistanceM, bookM: book.summary.distanceM,
    readM: opened.summary.distanceM, segments: gpx.match(/<trkseg>/g)?.length })

  // A byte-identical freehand control locates information loss before the phone receives the book.
  if (id === 'transfer-water') {
    const control = structuredClone(input)
    const link = control.legs[1].leg
    assert.equal(link.mode, 'transfer')
    link.mode = 'freehand'
    link.coordinates = source.waypoints.slice(1, 3)
    link.distanceM = 5000
    const direct = await writeMeridianBook(control)
    console.log('transfer and explicit freehand encode identically:', Buffer.from(book.bytes).equals(direct.bytes))
  }
}

// Use a first-generation document with a stable ID and real null parent.
mock.timers.enable({ apis: ['Date'], now: Date.UTC(2026, 0, 1) })
let documentId = '00000000-0000-4000-8000-000000000001'
mock.method(crypto, 'randomUUID', () => documentId)
try {
  await encode('transfer-water')
  documentId = '00000000-0000-4000-8000-000000000002'
  await encode('continuous-water')
} finally {
  mock.restoreAll()
  mock.timers.reset()
}
