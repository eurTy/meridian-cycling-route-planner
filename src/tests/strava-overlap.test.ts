import { expect, it } from 'vitest'
import type { ServerResponse } from 'node:http'
import type { ActivityRecord } from '../shared/types'
import { Uploads, type Ledger } from '../main/strava/uploads'
import { grant, stub } from './strava-stub'

const rows = ['one', 'two'].map(id => ({
  fileName: 'Saturday.fit', recordId: id, fileSha256: id, sport: 'cycling', fileFormat: 'fit',
  startedAt: '2026-01-01T00:00:00Z', endedAt: '2026-01-01T00:00:02Z'
} as ActivityRecord))
const file = async () => ({ bytes: Buffer.from('ride'), format: 'fit' as const })
const config = { clientId: '55', secret: 'fake' }
function hold() {
  let pause!: (res: ServerResponse) => void
  const reached = new Promise<ServerResponse>(resolve => { pause = resolve })
  return { pause, reached }
}

it('revokes the rotated grant without starting an upload that was waiting for refresh', async () => {
  const gate = hold()
  const calls: string[] = []
  let revoke = ''
  const server = await stub((req, res, body) => {
    calls.push(req.url!)
    if (req.url === '/oauth/token') return gate.pause(res)
    if (req.url === '/oauth/revoke') { revoke = body; return res.end() }
    res.end('{"activity_id":61}')
  })
  try {
    server.vault.write({ ...config, grant: { athlete: '7', access: 'expired', refresh: 'old', expires: 1,
      scopes: ['activity:write'], automatic: true } })
    const c = server.client()
    const ledger: Ledger = {}
    const batch = new Uploads(c, ledger, () => {}, file).run(rows, 'auto')
    const response = await gate.reached
    const revokeTask = c.disconnect()
    response.end(grant('fresh'))
    await Promise.all([batch, revokeTask])
    expect(calls).toEqual(['/oauth/token', '/oauth/revoke'])
    expect(revoke).toBe('token=fresh-rotated')
    expect(c.status()).toMatchObject({ configured: false, connected: false, automatic: false })
    expect(ledger['7/one']?.sending).not.toBe(true)
  } finally { server.close() }
})

it.each([7, 8])('keeps a sent receipt with its owner and stops the old batch after a new app grant to %s', async id => {
  const gate = hold()
  const posted: string[] = []
  let athlete = 7
  const server = await stub((req, res) => {
    if (req.url === '/oauth/token') return res.end(grant('athlete-' + athlete, undefined, athlete))
    if (req.url === '/oauth/revoke') return res.end()
    posted.push(req.headers.authorization!)
    if (posted.length === 1) return gate.pause(res)
    res.end('{"activity_id":777}')
  })
  try {
    const c = server.client()
    c.configure(config)
    await c.authorize(false)
    c.automatic(true)
    const ledger: Ledger = {}
    const queue = new Uploads(c, ledger, () => {}, file)
    const batch = queue.run(rows, 'batch')
    const reply = await gate.reached
    await c.disconnect()
    athlete = id
    c.configure({ clientId: '99', secret: 'replacement' })
    await c.authorize(false)
    reply.end('{"error":"Saturday.fit duplicate of activity <a href=\'/activities/66\'>Saturday</a>"}')
    await batch
    expect(posted).toEqual(['Bearer athlete-7'])
    expect(ledger).toEqual({ '7/one': { activity: '66' } })
    expect(queue.status(rows).one?.activity).toBe(id === 7 ? '66' : undefined)
    expect(c.status().automatic).toBe(false)
  } finally { server.close() }
})

it('stops overlapping batches on a throttled refresh and keeps never-sent rides retryable', async () => {
  const gate = hold()
  const calls: string[] = []
  const server = await stub((req, res) => {
    calls.push(req.url!)
    if (calls.length === 1) return gate.pause(res)
    if (req.url === '/oauth/token') return res.end(grant())
    res.end(JSON.stringify({ activity_id: calls.length }))
  })
  try {
    server.vault.write({ ...config, grant: { athlete: '7', access: 'expired', refresh: 'old', expires: 1,
      scopes: ['activity:write'], automatic: true } })
    const c = server.client()
    const queue = new Uploads(c, {}, () => {}, file)
    const auto = queue.run(rows, 'auto')
    const reply = await gate.reached
    const single = queue.run([rows[0]], 'single')
    const batch = queue.run(rows, 'batch')
    reply.writeHead(429).end()
    await Promise.all([auto, single, batch])
    expect(calls).toEqual(['/oauth/token'])
    expect(queue.status(rows).one.error).toContain('频繁')
    await queue.run(rows, 'batch')
    expect(queue.status(rows).one.activity).toBe('3')
    expect(queue.status(rows).two.activity).toBe('4')
    expect(calls).toHaveLength(4)
  } finally { server.close() }
})

it('joins an in-flight POST even when it is already recorded as sending', async () => {
  const gate = hold()
  let posts = 0
  const server = await stub((req, res) => {
    if (req.url === '/oauth/token') return res.end(grant())
    if (++posts === 1) return gate.pause(res)
    res.end('{"activity_id":44}')
  })
  try {
    const c = server.client()
    c.configure(config)
    await c.authorize(false)
    c.automatic(true)
    const queue = new Uploads(c, {}, () => {}, file)
    const auto = queue.run([rows[0]], 'auto')
    const first = await gate.reached
    const batch = queue.run(rows, 'batch')
    const single = queue.run([rows[0]], 'single')
    first.writeHead(429).end()
    await Promise.all([batch, single, auto])
    expect(posts).toBe(1)
  } finally { server.close() }
})

it('stops a waiting batch when another ride hits the rate limit', async () => {
  const gate = hold()
  let posts = 0
  const server = await stub((req, res) => {
    if (req.url === '/oauth/token') return res.end(grant())
    if (++posts === 1) return gate.pause(res)
    res.writeHead(429).end()
  })
  try {
    const c = server.client()
    c.configure(config)
    await c.authorize(false)
    const queue = new Uploads(c, {}, () => {}, file)
    const batch = queue.run(rows, 'batch')
    const first = await gate.reached
    await queue.run([{ ...rows[0], fileSha256: 'other' }], 'single')
    first.end('{"activity_id":61}')
    await batch
    expect(posts).toBe(2)
    expect(queue.status(rows).one.activity).toBe('61')
  } finally { server.close() }
})

it('clears the sending flag for both racing requests that received a 429', async () => {
  const gate = hold()
  let posts = 0
  const server = await stub((req, res) => {
    if (req.url === '/oauth/token') return res.end(grant())
    if (++posts === 1) return gate.pause(res)
    res.writeHead(429).end()
  })
  try {
    const c = server.client()
    c.configure(config)
    await c.authorize(false)
    const queue = new Uploads(c, {}, () => {}, file)
    const first = queue.run([rows[0]], 'single')
    const reply = await gate.reached
    await queue.run([rows[1]], 'batch')
    reply.writeHead(429).end()
    await first
    expect(queue.status(rows).one.error).toContain('频繁')
    expect(queue.status(rows).two.error).toContain('频繁')
  } finally { server.close() }
})
