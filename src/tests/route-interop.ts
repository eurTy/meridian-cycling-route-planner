import { Decoder, Stream } from '@garmin/fitsdk'
import { DOMParser, type Element } from '@xmldom/xmldom'
import { readFileSync } from 'node:fs'
import { expect } from 'vitest'
import { writeMeridianBook } from '../main/io/meridian-book'
import { buildRouteFitBytes, buildRouteGpxXml } from '../main/io/route-exporter'
import type { MeridianBookInput } from '../shared/meridian-book'
import type { RoutePlan } from '../shared/types'

export function readFixture<T>(file: string): T {
  return JSON.parse(readFileSync(new URL('../../docs/interop/fixtures/' + file, import.meta.url), 'utf8'))
}

// Only a refusal by the writer that explicitly identifies unsupported transfers is safe.
// In particular, a corrupt archive or a failure during readback must fail the test.
export async function writeBookOrRefuseTransfer(input: MeridianBookInput) {
  try {
    return await writeMeridianBook(input)
  } catch (error) {
    if (!input.legs.some(({ leg }) => leg.mode === 'transfer') || !(error instanceof Error)) throw error
    const unsupported = /不支持(?:无损)?(?:导出|保存|写入)?(?:包含|含有|含)?(?:换乘|非骑行接续)/
    const lossy = /(?:换乘|非骑行接续)段?(?:暂不支持|不支持|无法无损|不能无损)/
    if (!unsupported.test(error.message) && !lossy.test(error.message) &&
        !/(?:unsupported|cannot preserve) transfers?\b/i.test(error.message)) throw error
    return null
  }
}

// The fixtures lie on the equator. Measure the actual XML independently of the planner.
export const metresPerDegree = 6371008.8 * Math.PI / 180

export function decodeGpx(plan: RoutePlan) {
  const doc = new DOMParser().parseFromString(buildRouteGpxXml(plan), 'text/xml')
  expect(doc.documentElement?.localName).toBe('gpx')
  const eastM = (point: Element) => {
    expect(Number.parseFloat(point.getAttribute('lat') ?? '')).toBe(0)
    const lon = Number.parseFloat(point.getAttribute('lon') ?? '')
    expect(Number.isFinite(lon)).toBe(true)
    return lon * metresPerDegree
  }
  const segments = Array.from(doc.getElementsByTagName('trkseg'), segment => {
    const points = Array.from(segment.getElementsByTagName('trkpt'), eastM)
    expect(points.length).toBeGreaterThanOrEqual(2)
    let distanceM = 0
    for (let i = 1; i < points.length; i++) distanceM += Math.abs(points[i] - points[i - 1])
    return { startM: points[0], endM: points.at(-1)!, distanceM }
  })
  expect(segments.length).toBeGreaterThan(0)
  const cues = Array.from(doc.getElementsByTagName('wpt'), point => ({
    name: point.getElementsByTagName('name')[0]?.textContent,
    type: point.getElementsByTagName('type')[0]?.textContent,
    eastM: eastM(point)
  }))
  return { segments, cues, hasElevation: doc.getElementsByTagName('ele').length > 0 }
}

export function decodeFit(plan: RoutePlan) {
  const bytes = buildRouteFitBytes(plan, new Date('2026-01-01T00:00:00Z'))
  const decoder = new Decoder(Stream.fromByteArray(Array.from(bytes)))
  expect(decoder.isFIT()).toBe(true)
  const { messages, errors } = decoder.read()
  expect(errors).toEqual([])
  expect(messages.fileIdMesgs?.[0]?.type).toBe('course')
  const records = messages.recordMesgs ?? []
  expect(records.length).toBeGreaterThanOrEqual(2)
  expect(records[0].distance).toBe(0)
  return { records, distanceM: records.at(-1)!.distance, cues: messages.coursePointMesgs ?? [] }
}
