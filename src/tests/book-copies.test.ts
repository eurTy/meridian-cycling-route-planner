import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { BookCopiesStore } from '../main/io/book-copies'
import { readMeridianBook, writeMeridianBook } from '../main/io/meridian-book'
import type { MeridianBookInput } from '../shared/meridian-book'

function sampleInput(name: string): MeridianBookInput {
  return {
    name,
    waypoints: [
      { id: 'w0', lon: 115.86, lat: 28.68, label: '起' },
      { id: 'w1', lon: 115.89, lat: 28.69, label: '终' }
    ],
    legs: [
      {
        leg: {
          id: 'l0',
          fromIndex: 0,
          toIndex: 1,
          fromWaypointId: 'w0',
          toWaypointId: 'w1',
          mode: 'cycle-main',
          coordinates: [
            [115.86, 28.68, 12],
            [115.89, 28.69, 20]
          ],
          distanceM: 3100,
          ascentM: 8,
          descentM: 0
        }
      }
    ],
    cuePoints: []
  }
}

describe('BookCopiesStore', () => {
  let tmpDir: string

  beforeEach(() => {
    tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'meridian-copies-'))
  })

  afterEach(() => {
    fs.rmSync(tmpDir, { recursive: true, force: true })
  })

  it('saves, deduplicates by hash, lists newest first, opens and deletes copies', async () => {
    const store = new BookCopiesStore(tmpDir)
    const a = await writeMeridianBook(sampleInput('路线 A'))
    const parsedA = await readMeridianBook(a.bytes)
    const metaA1 = store.save(a.bytes, parsedA)
    const metaA2 = store.save(a.bytes, parsedA)
    expect(metaA1.id).toBe(metaA2.id)
    expect(store.list()).toHaveLength(1)

    await new Promise((r) => setTimeout(r, 15))
    const b = await writeMeridianBook(sampleInput('路线 B'))
    const parsedB = await readMeridianBook(b.bytes)
    const metaB = store.save(b.bytes, parsedB)

    const listed = store.list()
    expect(listed.map((i) => i.id)).toEqual([metaB.id, metaA1.id])
    expect(listed[0].sourceDevice).toBe('desktop')

    const reopened = await store.open(metaA1.id)
    expect(reopened.name).toBe('路线 A')
    expect(reopened.origin.documentId).toBe(a.origin.documentId)

    await expect(store.open('../evil')).rejects.toThrow(/无效/)
    expect(() => store.delete('../evil')).toThrow(/无效/)
  })

  it('rejects invalid copy id on delete and enforces max retention limit', async () => {
    const store = new BookCopiesStore(tmpDir, 2)
    expect(() => store.delete('not-a-sha256')).toThrow(/无效/)

    const ids: string[] = []
    for (let i = 1; i <= 3; i++) {
      const built = await writeMeridianBook(sampleInput(`路线 ${i}`))
      const parsed = await readMeridianBook(built.bytes)
      ids.push(store.save(built.bytes, parsed).id)
      await new Promise((r) => setTimeout(r, 15))
    }
    const listed = store.list()
    expect(listed).toHaveLength(2)
    expect(listed.map((x) => x.id)).toEqual([ids[2], ids[1]])
    expect(store.delete(ids[1])).toBe(true)
    expect(store.list()).toHaveLength(1)
  })
})
