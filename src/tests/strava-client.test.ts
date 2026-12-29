import { expect, it, vi } from 'vitest'
import { browserGrant, callbackPath } from '../main/strava/client'
import { importRoute, listRoutes, parsePlan } from '../main/strava/routes'
import { AppHandoffs } from '../main/strava/handoff'
import { grant, stub } from './strava-stub'

const config = { clientId: '77', secret: 'fixture' }
const segment = '<trkseg><trkpt lon="1" lat="2"/><trkpt lon="2" lat="3"/></trkseg>'
const gpx = '<gpx xmlns="http://www.topografix.com/GPX/1/1"><trk>' + segment + segment + '</trk></gpx>'

it('checks the exact path and one-use state, accepts partial scope, then closes', async () => {
  const statuses: number[] = []
  let uri = ''
  const reply = await browserGrant('7', true, async url => {
    const p = new URL(url).searchParams
    uri = p.get('redirect_uri')!
    statuses.push((await fetch(uri.replace(callbackPath, '/bad'))).status)
    statuses.push((await fetch(uri + '?state=bad')).status)
    await fetch(uri + '?code=ok&scope=read&state=' + p.get('state'))
  }, new AbortController().signal)
  expect(statuses).toEqual([404, 400])
  expect(reply.scopes).toEqual(['read'])
  await expect(fetch(uri)).rejects.toThrow()
})

it('handles refusal, timeout and cancellation', async () => {
  const controller = new AbortController()
  await expect(browserGrant('7', false, async url => {
    const p = new URL(url).searchParams
    await fetch(p.get('redirect_uri') + '?error=access_denied&state=' + p.get('state'))
  }, controller.signal)).rejects.toThrow('未获得')
  await expect(browserGrant('7', false, async () => {}, controller.signal, 30)).rejects.toThrow('超时')
  await expect(browserGrant('7', false, async () => controller.abort(), controller.signal)).rejects.toThrow('取消')
})

it('exchanges and rotates once across concurrent requests, preserves large ids, revokes just this grant', async () => {
  const forms: string[] = []
  const requests: string[] = []
  const id = '9744199254740993222'
  const server = await stub((req, res, body) => {
    requests.push(req.url!)
    if (req.url === '/oauth/token') {
      forms.push(body)
      return res.end(forms.length === 1 ? grant('initial', Date.now() / 1000 + 5) : grant('fresh'))
    }
    if (req.url === '/oauth/revoke') {
      forms.push((req.headers.authorization ?? '') + ' ' + body)
      return res.end()
    }
    if (req.headers.authorization !== 'Bearer fresh') return res.writeHead(401).end()
    if (req.url?.endsWith('export_gpx')) return res.end(gpx)
    res.end('[{"id":' + id + ',"type":1},{"id":42,"id_str":"' + id + '","starred":true}]')
  })
  try {
    const client = server.client()
    client.configure(config)
    await client.authorize(false)
    expect(client.status()).toMatchObject({ canRead: true, canUpload: true, privateRoutes: false, automatic: false })
    expect(JSON.stringify(client.status())).not.toContain('initial')
    const [list] = await Promise.all([listRoutes(client, 2), listRoutes(client, 3)])
    expect(list.map(r => [r.id, r.starred])).toEqual([[id, false], [id, true]])
    expect(forms).toHaveLength(2)
    expect(forms[1]).toContain('refresh_token=initial-rotated')
    expect(requests).toContain('/api/v3/athletes/7/routes?page=2&per_page=25')
    const plan = await importRoute(client, id, 'test')
    expect(requests).toContain('/api/v3/routes/' + id + '/export_gpx')
    expect(plan.legs.map(l => l.mode)).toEqual(['freehand', 'transfer', 'freehand'])
    expect(plan.legs[1].coordinates).toEqual([])
    await client.disconnect()
    expect(forms[2]).toBe('Basic ' + Buffer.from('77:fixture').toString('base64') + ' token=fresh-rotated')
    expect(server.vault.read()).toBeUndefined()
  } finally { server.close() }
})

it('rejects missing or malformed segments atomically', () => {
  expect(() => parsePlan('<gpx/>', 'test')).toThrow('保留')
  expect(() => parsePlan(gpx.replace('lon="1"', 'lon="bad"'), 'test')).toThrow('保留')
  expect(() => parsePlan(gpx.replace(segment, '<trkseg/>'), 'test')).toThrow('保留')
})

it('only lets the chosen device consume a short-lived app config once', () => {
  const offers = new AppHandoffs()
  const privateData = { ...config, grant: { refresh: 'never' } }
  const key = offers.offer('A', privateData)
  expect(offers.claim('B', key)).toBeUndefined()
  expect(offers.claim('A', 'wrong')).toBeUndefined()
  expect(offers.claim('A', key)).toEqual(config)
  expect(offers.claim('A', key)).toBeUndefined()
  const stale = offers.offer('A', config)
  const now = vi.spyOn(Date, 'now').mockReturnValue(Date.now() + 91_000)
  try { expect(offers.claim('A', stale)).toBeUndefined() } finally { now.mockRestore() }
})
