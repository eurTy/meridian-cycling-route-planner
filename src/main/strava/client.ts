import { randomBytes } from 'node:crypto'
import { createServer } from 'node:http'
import type { StravaStatus } from '../../shared/strava'

export interface AppConfig { clientId: string; secret: string }
interface Grant {
  athlete: string
  access: string
  refresh: string
  expires: number
  scopes: string[]
  automatic: boolean
}
export interface Connection extends AppConfig { grant?: Grant }
export interface Vault {
  read(): Connection | undefined
  write(value?: Connection): void
}

export class StravaError extends Error {}
export class StravaRateLimit extends StravaError {}
export const message = (e: unknown) => e instanceof StravaError ? e.message : '无法连接 Strava，请稍后重试'
export const endpoint = 'https://www.strava.com'
export const callbackPath = '/oauth/strava/callback'
const normalScopes = ['read', 'activity:read_all', 'activity:write']

export function validId(value: unknown): string {
  if (typeof value === 'number' && !Number.isSafeInteger(value)) return ''
  return /^[1-9]\d{0,19}$/.test(String(value)) ? String(value) : ''
}

// V8 exposes the source lexeme before the numeric conversion loses precision.
export function decode(text: string) {
  try {
    return JSON.parse(text, (_key: string, value: unknown, context?: { source?: string }) =>
      typeof value === 'number' && !Number.isSafeInteger(value) && context?.source && /^\d+$/.test(context.source)
        ? context.source : value)
  } catch { throw new StravaError('Strava 返回的数据无法识别') }
}

export function checkHttp(status: number) {
  if (status === 429) throw new StravaRateLimit('Strava 请求过于频繁，请稍后重试')
  if ([401, 403].includes(status)) throw new StravaError('Strava 授权不足或已失效，请重新授权')
  if (status < 200 || status >= 300) throw new StravaError('Strava 请求失败（' + status + '），请稍后重试')
}

type Browser = (url: string) => Promise<void>
type Callback = { code: string; scopes: string[] }

export function browserGrant(clientId: string, extended: boolean, open: Browser, signal: AbortSignal, timeout = 180_000) {
  return new Promise<Callback>((resolve, reject) => {
    const state = randomBytes(32).toString('hex')
    let done = false
    const server = createServer((req, res) => {
      res.setHeader('Cache-Control', 'no-store')
      res.setHeader('Connection', 'close')
      res.setHeader('Content-Type', 'text/plain; charset=utf-8')
      if (done || req.method !== 'GET' || req.url?.split('?')[0] !== callbackPath) {
        res.writeHead(404).end()
        return
      }
      const params = new URLSearchParams(req.url.split('?')[1])
      if (params.getAll('state').length !== 1 || params.get('state') !== state) {
        res.writeHead(400).end('无效的授权请求')
        return
      }
      const code = params.get('code')
      const scopes = (params.get('scope') ?? '').split(/[ ,]+/).filter(Boolean)
      const accepted = code && !params.has('error') && normalScopes.some(scope => scopes.includes(scope))
      res.end(accepted ? '已收到授权，请返回 Meridian。' : '授权未完成，请返回 Meridian。')
      if (accepted && code) finish({ code, scopes })
      else finish(undefined, '未获得 Strava 授权')
    })
    server.setTimeout(5000, socket => socket.destroy())
    const timer = setTimeout(() => finish(undefined, 'Strava 授权超时，请重试'), timeout)
    const cancel = () => finish(undefined, '已取消授权')
    function finish(value?: Callback, reason?: string) {
      if (done) return
      done = true
      clearTimeout(timer)
      signal.removeEventListener('abort', cancel)
      server.close()
      setTimeout(() => server.closeAllConnections(), 250).unref()
      if (value) resolve(value)
      else reject(new StravaError(reason ?? '无法启动浏览器授权'))
    }
    signal.addEventListener('abort', cancel, { once: true })
    server.once('error', () => finish())
    server.listen(0, '127.0.0.1', () => {
      const addr = server.address()
      if (done || !addr || typeof addr === 'string') return finish()
      const query = new URLSearchParams({
        client_id: clientId, response_type: 'code', approval_prompt: 'force', state,
        redirect_uri: 'http://127.0.0.1:' + addr.port + callbackPath,
        scope: [...normalScopes, ...(extended ? ['read_all'] : [])].join(',')
      })
      void open(endpoint + '/oauth/authorize?' + query).catch(() => finish())
    })
  })
}

export class StravaClient {
  private auth?: AbortController
  private refreshing?: Promise<Grant>
  private epoch = 0
  private disconnecting = false

  constructor(private vault: Vault, private open: Browser, private base = endpoint) {}

  status(): StravaStatus {
    const cfg = this.vault.read()
    const grant = cfg?.grant
    const scopes = grant?.scopes ?? []
    return {
      configured: !!cfg, connected: !!grant, privateRoutes: scopes.includes('read_all'),
      canRead: scopes.includes('read') || scopes.includes('read_all'),
      canUpload: scopes.includes('activity:write'), automatic: !!grant?.automatic, rides: {}
    }
  }
  get account() { return this.vault.read()?.grant?.athlete }
  get session() { return this.disconnecting ? undefined : this.epoch }
  config(): AppConfig {
    const cfg = this.vault.read()
    if (!cfg) throw new StravaError('请先设置 Strava 应用')
    return { clientId: cfg.clientId, secret: cfg.secret }
  }
  configure(input: AppConfig) {
    const clientId = validId(input.clientId.trim())
    const secret = input.secret.trim()
    if (!clientId || !secret || /\s/.test(secret)) throw new StravaError('请检查应用编号与应用密钥')
    if (this.account || this.auth || this.disconnecting) throw new StravaError('请先解除当前授权')
    this.vault.write({ clientId, secret })
  }
  automatic(enabled: boolean) {
    const cfg = this.vault.read()
    if (!cfg?.grant || !this.status().canUpload) throw new StravaError('请先授权上传骑行记录')
    this.vault.write({ ...cfg, grant: { ...cfg.grant, automatic: enabled } })
  }
  cancel() { this.auth?.abort() }
  async authorize(extended: boolean) {
    if (this.auth || this.disconnecting) throw new StravaError('请先完成当前授权操作')
    const cfg = this.config()
    const task = this.auth = new AbortController()
    try {
      const { code, scopes } = await browserGrant(cfg.clientId, extended, this.open, task.signal)
      await this.refreshing
      const reply = await this.exchange(cfg, { grant_type: 'authorization_code', code }, task.signal)
      const athlete = validId(reply.athlete?.id)
      if (!athlete || task.signal.aborted) throw new StravaError('未获得有效授权')
      const previous = this.vault.read()?.grant
      const automatic = athlete === previous?.athlete && previous.automatic && scopes.includes('activity:write')
      this.epoch++
      this.saveGrant(cfg, reply, { athlete, scopes, automatic })
    } finally { this.auth = undefined }
  }
  private async exchange(cfg: AppConfig, fields: Record<string, string>, signal?: AbortSignal) {
    const res = await fetch(this.base + '/oauth/token', {
      method: 'POST', redirect: 'error',
      signal: AbortSignal.any([AbortSignal.timeout(25_000), ...(signal ? [signal] : [])]),
      body: new URLSearchParams({ client_id: cfg.clientId, client_secret: cfg.secret, ...fields })
    })
    checkHttp(res.status)
    return decode(await res.text())
  }
  private saveGrant(cfg: AppConfig, data: Record<string, unknown>, info: Pick<Grant, 'athlete' | 'scopes' | 'automatic'>) {
    const { access_token: access, refresh_token: refresh, expires_at: expires } = data
    if (typeof access !== 'string' || !access || typeof refresh !== 'string' || !refresh ||
        typeof expires !== 'number' || expires <= Date.now() / 1000) throw new StravaError('授权已失效，请重新授权')
    const grant = { ...info, access, refresh, expires }
    this.vault.write({ ...cfg, grant })
    return grant
  }
  private async access(athlete: string, stale?: string): Promise<Grant> {
    const cfg = this.config()
    const g = this.vault.read()?.grant
    if (this.disconnecting || !g || g.athlete !== athlete) throw new StravaError('当前账号已更改，请重试')
    if (g.expires > Date.now() / 1000 + 120 && g.access !== stale) return g
    if (this.refreshing) return this.refreshing
    const epoch = this.epoch
    this.refreshing = this.exchange(cfg, { grant_type: 'refresh_token', refresh_token: g.refresh }).then(reply => {
      if (epoch !== this.epoch) throw new StravaError('授权已变更')
      return this.saveGrant(cfg, reply, this.vault.read()!.grant!)
    }).finally(() => { this.refreshing = undefined })
    return this.refreshing
  }
  async api(athlete: string, path: string, body?: FormData, posting?: (sending: boolean) => void) {
    const session = this.session
    const checkSession = () => {
      if (session === undefined || session !== this.session) throw new StravaError('授权已变更')
    }
    const request = (g: Grant) => {
      // A refresh may finish during unlink. Its rotated token is only for revocation.
      checkSession()
      posting?.(true)
      return fetch(this.base + '/api/v3' + path, {
        method: body ? 'POST' : 'GET', body, redirect: 'error',
        headers: { Authorization: 'Bearer ' + g.access }, signal: AbortSignal.timeout(60_000)
      })
    }
    const g = await this.access(athlete)
    const res = await request(g)
    if (res.status !== 401) return res
    posting?.(false)
    checkSession()
    return request(await this.access(athlete, g.access))
  }
  async disconnect() {
    if (this.auth || this.disconnecting) throw new StravaError('请先完成当前授权操作')
    this.disconnecting = true
    try {
      await this.refreshing?.catch(() => undefined)
      const cfg = this.vault.read()
      if (cfg?.grant) {
        const res = await fetch(this.base + '/oauth/revoke', {
          method: 'POST', redirect: 'error', signal: AbortSignal.timeout(20_000),
          headers: { Authorization: 'Basic ' + Buffer.from(cfg.clientId + ':' + cfg.secret).toString('base64') },
          body: new URLSearchParams({ token: cfg.grant.refresh })
        })
        checkHttp(res.status)
      }
      this.epoch++
      this.vault.write()
    } finally { this.disconnecting = false }
  }
}
