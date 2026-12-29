import { describe, expect, it } from 'vitest'
import JSZip from 'jszip'
import { readMeridianBook, sha256Hex, writeMeridianBook } from '../main/io/meridian-book'
import type { MeridianBookInput } from '../shared/meridian-book'
import type { RouteLeg, RouteWaypoint } from '../shared/types'
import { writeBookOrRefuseTransfer } from './route-interop'

const wp = (id: string, lon: number, lat: number, label: string, subtitle = ''): RouteWaypoint => ({
  id,
  lon,
  lat,
  label,
  place: subtitle ? { title: label, subtitle } : undefined
})

function makeSampleInput(): MeridianBookInput {
  const w0 = wp('w0', 115.861, 28.68, '起点', '红谷滩')
  const w1 = wp('w1', 115.888, 28.69, '补给点', '东湖区')
  const w2 = wp('w2', 115.896, 28.688, '终点', '青山湖')
  const leg0: RouteLeg = {
    id: 'leg0',
    fromIndex: 0,
    toIndex: 1,
    fromWaypointId: w0.id,
    toWaypointId: w1.id,
    mode: 'cycle-main',
    viaCoords: [[115.878, 28.685]],
    coordinates: [
      [115.861, 28.68, 7.25],
      [115.878, 28.685, 20.5],
      [115.888, 28.69, 16.0]
    ],
    distanceM: 3000,
    ascentM: 13,
    descentM: 4,
    parts: [
      { startIndex: 0, endIndex: 1, source: 'local-brouter', profile: 'cycling-main-road' },
      { startIndex: 1, endIndex: 2, source: 'online-brouter', profile: 'cycling-main-road', gradeUnknown: true }
    ],
    originalPath: {
      coordinates: [
        [115.861, 28.68, 7.25],
        [115.888, 28.69, 16.0]
      ],
      distanceM: 2800,
      ascentM: 9,
      descentM: 0,
      parts: [{ startIndex: 0, endIndex: 1, source: 'local-brouter' }]
    }
  }
  const leg1: RouteLeg = {
    id: 'leg1',
    fromIndex: 1,
    toIndex: 2,
    fromWaypointId: w1.id,
    toWaypointId: w2.id,
    mode: 'cycle-low-climb',
    coordinates: [
      [115.888, 28.69, 16.0],
      [115.892, 28.689], // missing elevation -> null
      [115.896, 28.688, 21.75]
    ],
    distanceM: 900,
    ascentM: 0,
    descentM: 0,
    parts: [{ startIndex: 0, endIndex: 2, source: 'local-brouter', profile: 'cycling-distance' }],
    risks: [{ kind: 'bridge', label: '参考桥梁', distanceM: 100, coordinates: [] }]
  }
  return {
    name: '多策略跨端样本',
    waypoints: [w0, w1, w2],
    legs: [{ leg: leg0 }, { leg: leg1 }],
    cuePoints: [{ id: 'c1', name: '补水', type: 'water', lon: 115.888, lat: 28.69, distanceM: 3000 }]
  }
}

describe('.meridian v1 book exchange', () => {
  it('roundtrips three generations preserving documentId, incrementing revision, chaining parent hash, multi-strategy, bends, alternatives and null elevations', async () => {
    const sample = makeSampleInput()
    let { bytes, origin } = await writeMeridianBook(sample)
    const initialDocId = origin.documentId
    expect(origin.revision).toBe(1)
    expect(origin.parentManifestSha256).toBeNull()

    let expectedParent: string | null = null
    for (let gen = 1; gen <= 3; gen++) {
      const opened = await readMeridianBook(bytes)
      expect(opened.readOnly).toBeNull()
      expect(opened.origin.documentId).toBe(initialDocId)
      expect(opened.origin.revision).toBe(gen)
      expect(opened.origin.parentManifestSha256).toBe(expectedParent)
      expect(opened.origin.sourceDevice).toBe('desktop')
      expect(opened.origin.createdBy).toBe('Meridian Desktop/1.2')
      expect(opened.summary.isMixedStrategy).toBe(true)
      expect(opened.summary.legModes).toEqual(['cycle-main', 'cycle-low-climb'])
      expect(opened.summary.hasMissingElevation).toBe(true)
      expect(opened.summary.bendCount).toBe(1)
      expect(opened.summary.alternativeCount).toBe(1)
      expect(opened.legs[0].originalPath?.coordinates.length).toBe(2)
      expect(opened.legs[1].coordinates[1].length).toBe(2) // missing ele stays 2D, never zero-filled
      expect(opened.legs[0].parts?.[1].gradeUnknown).toBe(true)
      expect(opened.cuePoints).toHaveLength(1)
      expect(opened.cuePoints[0].type).toBe('water')

      expectedParent = opened.origin.manifestHash
      const next = await writeMeridianBook(
        {
          name: opened.name,
          waypoints: opened.waypoints,
          legs: opened.legs.map((leg, i) => ({ leg, mergedStops: opened.mergedStopsByLeg[i] })),
          cuePoints: opened.cuePoints
        },
        opened.origin
      )
      bytes = next.bytes
      origin = next.origin
    }
  })

  it('writes standard DOS DEFLATE ZIP without data descriptor bit (Android PortableArchive compatible)', async () => {
    const { bytes } = await writeMeridianBook(makeSampleInput())
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
    expect(view.getUint32(0, true)).toBe(0x04034b50)
    const flags = view.getUint16(6, true)
    expect(flags & 0x41).toBe(0) // not encrypted, no strong encryption
    expect(flags & 0x08).toBe(0) // no data descriptor mismatch
  })

  it('preserves merged-stop roles and breaks across > 250 km merged leg', async () => {
    const w0 = wp('a', 0, 0, '起')
    const w1 = wp('b', 2.8, 0, '终')
    const leg: RouteLeg = {
      id: 'long',
      fromIndex: 0,
      toIndex: 1,
      fromWaypointId: w0.id,
      toWaypointId: w1.id,
      mode: 'cycle-shortest',
      viaCoords: [[1.4, 0]],
      mergedBreaks: [1],
      coordinates: [
        [0, 0, 10],
        [1.4, 0, 25],
        [2.8, 0, 12]
      ],
      distanceM: 311_000,
      ascentM: 15,
      descentM: 13
    }
    const { bytes } = await writeMeridianBook({ name: '长段', waypoints: [w0, w1], legs: [{ leg, mergedStops: [0] }], cuePoints: [] })
    const opened = await readMeridianBook(bytes)
    expect(opened.readOnly).toBeNull()
    expect(opened.mergedStopsByLeg[0]).toEqual([0])
    expect(opened.legs[0].mergedBreaks).toEqual([1])
    expect(opened.summary.mergedStopCount).toBe(1)
  })

  it('marks prohibited risks and avoid zones read-only, and rejects tampered/unknown-version/traversal archives', async () => {
    const { bytes } = await writeMeridianBook(makeSampleInput())
    const zip = await JSZip.loadAsync(bytes)

    // Prohibited risk -> readOnly
    const t0 = JSON.parse(await zip.file('tracks/t0_0.json')!.async('string'))
    t0.risks.push({ kind: 'bridge', label: '禁骑大桥', distanceM: 50, access: 'prohibited' })
    const repack = async (mutate: (z: JSZip) => Promise<void>) => {
      const copy = await JSZip.loadAsync(bytes)
      await mutate(copy)
      const manifestRaw = Buffer.from(await copy.file('manifest.json')!.async('uint8array'))
      const manifest = JSON.parse(manifestRaw.toString('utf8'))
      const newEntries = []
      for (const path of Object.keys(copy.files)) {
        if (path === 'manifest.json' || copy.files[path].dir) continue
        const data = await copy.file(path)!.async('uint8array')
        newEntries.push({ path, bytes: data.byteLength, sha256: sha256Hex(data) })
      }
      manifest.entries = newEntries
      copy.file('manifest.json', Buffer.from(JSON.stringify(manifest), 'utf8'), { compression: 'DEFLATE', createFolders: false })
      return new Uint8Array(await copy.generateAsync({ type: 'nodebuffer', compression: 'DEFLATE', streamFiles: false, platform: 'DOS' }))
    }

    const prohibitedBytes = await repack(async (z) => {
      z.file('tracks/t0_0.json', Buffer.from(JSON.stringify(t0), 'utf8'), { compression: 'DEFLATE', createFolders: false })
    })
    const openedProhibited = await readMeridianBook(prohibitedBytes)
    expect(openedProhibited.readOnly).toBeTruthy()

    // Tampered route.json without updating manifest -> reject
    const tamperedZip = await JSZip.loadAsync(bytes)
    tamperedZip.file('route.json', Buffer.from((await tamperedZip.file('route.json')!.async('string')) + ' ', 'utf8'))
    const tamperedBytes = new Uint8Array(await tamperedZip.generateAsync({ type: 'nodebuffer', compression: 'DEFLATE', streamFiles: false, platform: 'DOS' }))
    await expect(readMeridianBook(tamperedBytes)).rejects.toThrow()

    // Unknown version -> reject
    const badVerZip = await JSZip.loadAsync(bytes)
    const m = JSON.parse(await badVerZip.file('manifest.json')!.async('string'))
    m.version = 99
    badVerZip.file('manifest.json', Buffer.from(JSON.stringify(m), 'utf8'))
    const badVerBytes = new Uint8Array(await badVerZip.generateAsync({ type: 'nodebuffer', compression: 'DEFLATE', streamFiles: false, platform: 'DOS' }))
    await expect(readMeridianBook(badVerBytes)).rejects.toThrow(/版本/)

    // Path traversal member -> reject
    const traversalZip = await JSZip.loadAsync(bytes)
    traversalZip.file('../evil.json', Buffer.from('{}', 'utf8'))
    const traversalBytes = new Uint8Array(await traversalZip.generateAsync({ type: 'nodebuffer', compression: 'DEFLATE', streamFiles: false, platform: 'DOS' }))
    await expect(readMeridianBook(traversalBytes)).rejects.toThrow()
  })

  it('preserves an initial transfer as a break or explicitly refuses the unsupported conversion', async () => {
    const base = makeSampleInput()
    const transfer: RouteLeg = {
      id: 'leg0', fromIndex: 0, toIndex: 1, fromWaypointId: 'w0', toWaypointId: 'w1',
      mode: 'transfer', coordinates: [], distanceM: 0, ascentM: 0, descentM: 0
    }
    const transferOut = await writeBookOrRefuseTransfer({ ...base, legs: [{ leg: transfer }, base.legs[1]] })
    if (transferOut === null) return
    const transferIn = await readMeridianBook(transferOut.bytes)
    expect.soft(transferIn.legs[0]).toMatchObject({ mode: 'transfer', coordinates: [], distanceM: 0 })
    expect(transferIn.legs[0].parts?.some(part => part.source === 'direct')).not.toBe(true)
  })

  it('rejects pending legs and roundtrips freehand, ferry and direct fallback legs editably', async () => {
    const base = makeSampleInput()
    await expect(writeMeridianBook({ ...base, legs: [{ leg: { ...base.legs[0].leg, isPending: true } }, base.legs[1]] })).rejects.toThrow(/计算中/)

    // Freehand leg -> direct part, re-imports as mode='freehand' and editable
    const freehandOut = await writeMeridianBook({ ...base, legs: [{ leg: { ...base.legs[0].leg, mode: 'freehand' } }, base.legs[1]] })
    const freehandIn = await readMeridianBook(freehandOut.bytes)
    expect(freehandIn.readOnly).toBeNull()
    expect(freehandIn.legs[0].mode).toBe('freehand')
    expect(freehandIn.legs[0].parts?.every((p) => p.source === 'direct' && p.gradeUnknown === true)).toBe(true)

    // Ferry-only leg -> exports as ferry part and stays editable
    const ferryOut = await writeMeridianBook({ ...base, legs: [{ leg: { ...base.legs[0].leg, mode: 'ferry' } }, base.legs[1]] })
    const ferryIn = await readMeridianBook(ferryOut.bytes)
    expect(ferryIn.readOnly).toBeNull()
    expect(ferryIn.legs[0].parts?.every((p) => p.ferry !== undefined && p.gradeUnknown === true)).toBe(true)

    // Direct fallback leg -> exports as direct part and stays editable
    const fallbackOut = await writeMeridianBook({ ...base, legs: [{ leg: { ...base.legs[0].leg, isDirectFallback: true } }, base.legs[1]] })
    const fallbackIn = await readMeridianBook(fallbackOut.bytes)
    expect(fallbackIn.readOnly).toBeNull()
    expect(fallbackIn.legs[0].mode).toBe('freehand')
    expect(fallbackIn.legs[0].parts?.[0].source).toBe('direct')
  })
})
