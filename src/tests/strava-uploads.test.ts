import { expect, it } from 'vitest'
import { Uploads, duplicateId, type Ledger } from '../main/strava/uploads'
import { toGpx } from '../main/strava/rides'
import { grant, stub } from './strava-stub'
import type { ActivityRecord } from '../shared/types'

function ride(id: string): ActivityRecord {
  return { recordId: id, fileSha256: id, sport: 'cycling', fileFormat: 'fit',
    startedAt: '2026-01-01T00:00:00Z', endedAt: '2026-01-01T00:00:02Z' } as ActivityRecord
}
const file = async () => ({ bytes: Buffer.from('original'), format: 'fit' as const })

it('keeps pending upload across restart and polls at most once per second', async () => {
  const times: number[] = []
  const posts: string[] = []
  const id = '9630000000000000012'
  const server = await stub((req, res, body) => {
    if (req.url === '/oauth/token') return res.end(grant())
    if (req.url === '/api/v3/uploads') {
      posts.push(body)
      return res.writeHead(201).end('{"id":' + id + '}')
    }
    if (req.url !== '/api/v3/uploads/' + id) return res.writeHead(404).end()
    times.push(Date.now())
    if (times.length === 1) return res.writeHead(429).end()
    res.end('{"activity_id":999999999999999999}')
  })
  try {
    const client = server.client()
    client.configure({ clientId: '7', secret: 'fixture' })
    await client.authorize(false)
    let disk: Ledger = {}
    const load = () => new Uploads(server.client(), structuredClone(disk), data => { disk = structuredClone(data) }, file)
    const queue = load()
    const rows = [ride('a')]
    await Promise.all([queue.run(rows, 'single'), queue.run(rows, 'batch')])
    expect(disk['7/a']).toMatchObject({ upload: id, error: expect.stringContaining('频繁') })
    await load().run(rows, 'resume')
    await load().run(rows, 'single')
    expect(posts).toHaveLength(1)
    expect(posts[0]).toContain('filename="ride.fit"')
    expect(posts[0]).toContain('original')
    expect(times[1] - times[0]).toBeGreaterThanOrEqual(1000)
    expect(disk['7/a']).toEqual({ activity: '999999999999999999' })
  } finally { server.close() }
}, 10000)

it('never backfills on opt-in, skips plans, distinguishes duplicates, errors and accounts', async () => {
  let posts = 0
  let id = 1
  const server = await stub((req, res) => {
    if (req.url === '/oauth/token') return res.end(grant('fake', Date.now() / 1000 + 3600, id))
    posts++
    if (posts === 2) return res.end('{"activity_id":123,"error":"invalid file"}')
    res.writeHead(400).end('{"error":"ride.fit duplicate of activity <a href=\'/activities/999\'>Ride</a>"}')
  })
  try {
    const c = server.client()
    c.configure({ clientId: '7', secret: 'fixture' })
    await c.authorize(false)
    const data: Ledger = {}
    const q = new Uploads(c, data, () => {}, file)
    const old = ride('old')
    const fresh = ride('new')
    await q.run([old], 'auto')
    c.automatic(true)
    await q.run([fresh, { ...ride('plan'), startedAt: null }, { ...ride('other'), sport: 'running' }], 'auto')
    expect(posts).toBe(1)
    expect(data['1/new'].activity).toBe('999')
    await q.run([old, fresh], 'batch')
    expect(posts).toBe(2)
    expect(data['1/old'].activity).toBeUndefined()
    expect(data['1/old'].error).toBeTruthy()
    id++
    await c.authorize(true)
    expect(c.status().automatic).toBe(false)
    expect(q.status([fresh])).toEqual({})
    await q.run([fresh], 'single')
    expect(data['2/new'].activity).toBe('999')
    expect(duplicateId('test.gpx duplicate of activity 123')).toBe('123')
    expect(duplicateId('duplicate file 123')).toBe('')
  } finally { server.close() }
})

it('retains real times and segment breaks and refuses route files', () => {
  const segment = (s: number) => '<trkseg><trkpt lat="1" lon="2"><time>2026-01-01T00:00:0' + s + 'Z</time></trkpt></trkseg>'
  const result = toGpx('<gpx><trk>' + segment(1) + segment(2) + '</trk></gpx>', false).toString()
  expect(result).toContain('</trkseg><trkseg>')
  expect(result).toContain('2026-01-01T00:00:02.000Z')
  expect(() => toGpx('<gpx><rte>' + segment(1) + segment(2) + '</rte></gpx>', false)).toThrow()
  expect(() => toGpx('<gpx><trk>' + segment(2) + segment(1) + '</trk></gpx>', false)).toThrow()
})
