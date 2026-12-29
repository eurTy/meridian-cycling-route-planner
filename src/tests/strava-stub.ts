import { createServer, type IncomingMessage, type ServerResponse } from 'node:http'
import { once } from 'node:events'
import { StravaClient, type Connection } from '../main/strava/client'

export async function stub(serve: (req: IncomingMessage, res: ServerResponse, body: string) => void) {
  const http = createServer(async (req, res) => {
    const chunks = []
    for await (const part of req) chunks.push(part)
    serve(req, res, Buffer.concat(chunks).toString())
  })
  http.listen(0, '127.0.0.1')
  await once(http, 'listening')
  const address = http.address()
  if (!address || typeof address === 'string') throw Error()
  const base = 'http://127.0.0.1:' + address.port
  let data: Connection | undefined
  const vault = { read: () => data, write: (value?: Connection) => { data = value } }
  const browser = async (url: string) => {
    const query = new URL(url).searchParams
    const cb = new URL(query.get('redirect_uri')!)
    cb.search = new URLSearchParams({
      code: 'test-code', scope: query.get('scope')!, state: query.get('state')!
    }).toString()
    await fetch(cb)
  }
  const client = () => new StravaClient(vault, browser, base)
  return { client, vault, base, close() { http.close(); http.closeAllConnections() } }
}

export const grant = (access = 'access', expires = Date.now() / 1000 + 3600, id = 7) =>
  JSON.stringify({ access_token: access, refresh_token: access + '-rotated', expires_at: expires, athlete: { id } })
