/**
 * @file src/main/io/lan-transfer.ts
 * @description 局域网无服务器 `.meridian` 路书扫码互传服务。
 * - 默认关闭，仅在用户主动点击「手机互传」时临时启动；
 * - 绑定选定的私网 IPv4 网卡与随机端口，使用 128 位一次性随机令牌路径；
 * - 仅允许同子网客户端访问，拒绝 CORS，超时（默认 180s）自动关闭；
 * - 手机扫码可下载当前路书，也可通过同一页面上传手机导出的 `.meridian` 回传电脑。
 */
import crypto from 'node:crypto'
import http from 'node:http'
import os from 'node:os'
import QRCode from 'qrcode'
import {
  MERIDIAN_BOOK_MIME,
  MERIDIAN_LIMITS,
  type LanInterfaceInfo,
  type LanTransferStartResult,
  type MeridianBookOpenResult,
  type MeridianBookSummary
} from '../../shared/meridian-book'
import { readMeridianBook } from './meridian-book'

const VIRTUAL_NAME_PATTERN = /vmware|vmnet|meta|vethernet|wsl|virtualbox|vbox|tailscale|zerotier|clash|mihomo|tunnel|tap-|tun|loopback|hyper-v|docker/i
const DEFAULT_TTL_MS = 180_000

export function ipv4ToInt(ip: string): number | null {
  const clean = ip.startsWith('::ffff:') ? ip.slice(7) : ip
  const parts = clean.split('.')
  if (parts.length !== 4) return null
  let value = 0
  for (const part of parts) {
    if (!/^\d{1,3}$/.test(part)) return null
    const n = Number(part)
    if (n < 0 || n > 255) return null
    value = ((value << 8) | n) >>> 0
  }
  return value
}

export function isSameSubnet(remoteIp: string | undefined, bindIp: string, netmask: string): boolean {
  if (!remoteIp) return false
  const remote = ipv4ToInt(remoteIp)
  const bind = ipv4ToInt(bindIp)
  const mask = ipv4ToInt(netmask)
  if (remote === null || bind === null || mask === null) return false
  if (bindIp === '127.0.0.1' && remoteIp.replace(/^::ffff:/, '') === '127.0.0.1') return true
  return (remote & mask) === (bind & mask)
}

export function listLanInterfaces(): LanInterfaceInfo[] {
  const ifaces = os.networkInterfaces()
  const out: LanInterfaceInfo[] = []
  for (const [name, list] of Object.entries(ifaces)) {
    for (const info of list ?? []) {
      if (info.family !== 'IPv4' || info.internal) continue
      if (info.address.startsWith('127.') || info.address.startsWith('169.254.')) continue
      const virtual = VIRTUAL_NAME_PATTERN.test(name) || info.address.startsWith('198.18.')
      out.push({
        name,
        address: info.address,
        netmask: info.netmask,
        cidr: info.cidr,
        virtual
      })
    }
  }
  // Prefer physical LAN interfaces first
  out.sort((a, b) => Number(a.virtual) - Number(b.virtual) || a.name.localeCompare(b.name))
  return out
}

function escapeHtml(text: string): string {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

function renderMobilePage(token: string, summary: MeridianBookSummary, boundsText: string, expiresAt: number): string {
  const km = (summary.distanceM / 1000).toFixed(2)
  const safeName = escapeHtml(summary.name || '未命名路书')
  const safeBounds = escapeHtml(boundsText)
  const strategies = summary.isMixedStrategy ? '混合策略' : strategyTitle(summary.legModes[0])
  const remainSec = Math.max(0, Math.round((expiresAt - Date.now()) / 1000))
  return `<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Meridian · 手机互传</title>
<style>
  :root { color-scheme: light dark; }
  body { font-family: system-ui, -apple-system, sans-serif; max-width: 520px; margin: 28px auto; padding: 0 18px; line-height: 1.55; }
  .card { border: 1px solid #cbd5e1; border-radius: 14px; padding: 18px; margin-bottom: 16px; }
  @media (prefers-color-scheme: dark) { .card { border-color: #334155; background: #1e293b; } body { background: #0f172a; color: #f1f5f9; } }
  h1 { font-size: 20px; margin: 0 0 6px; }
  .meta { font-size: 14px; opacity: .82; margin: 4px 0; }
  .warn { font-size: 13px; color: #b45309; margin-top: 8px; }
  @media (prefers-color-scheme: dark) { .warn { color: #fbbf24; } }
  .btn { display: block; text-align: center; background: #0f766e; color: #fff; text-decoration: none; font-weight: 600; padding: 13px 16px; border-radius: 10px; border: 0; width: 100%; font-size: 15px; cursor: pointer; box-sizing: border-box; }
  .btn-alt { background: #334155; margin-top: 10px; }
  input[type=file] { width: 100%; margin: 10px 0; font-size: 14px; }
  #msg { margin-top: 10px; font-size: 14px; font-weight: 500; }
</style>
</head>
<body>
  <div class="card">
    <h1>${safeName}</h1>
    <p class="meta">${km} km · ${summary.waypointCount} 个路点 · ${summary.legCount} 段 · ${escapeHtml(strategies)}</p>
    <p class="meta">${safeBounds}</p>
    <p class="warn">提示：路书包含真实路线坐标，仅限同一局域网设备间临时传输。链接约 ${remainSec} 秒后失效。</p>
    <a class="btn" href="/t/${token}/book.meridian">下载到手机并在 Meridian 打开</a>
  </div>
  <div class="card">
    <h1 style="font-size:16px">从手机传回电脑</h1>
    <p class="meta">在手机 Meridian 导出 .meridian 文件后，在此选择并上传，电脑端确认后即可导入。</p>
    <form id="f">
      <input id="file" type="file" accept=".meridian,application/vnd.meridian.route+zip,application/zip" required>
      <button class="btn btn-alt" type="submit">发送到电脑</button>
    </form>
    <div id="msg"></div>
  </div>
<script>
document.getElementById('f').addEventListener('submit', async (e) => {
  e.preventDefault();
  const input = document.getElementById('file');
  const msg = document.getElementById('msg');
  if (!input.files || !input.files[0]) return;
  const file = input.files[0];
  if (file.size > ${MERIDIAN_LIMITS.zipBytes}) { msg.textContent = '文件超过 16 MiB 上限'; return; }
  msg.textContent = '正在校验并发送到电脑…';
  try {
    const buf = await file.arrayBuffer();
    const res = await fetch('/t/${token}/upload', {
      method: 'POST',
      headers: { 'Content-Type': '${MERIDIAN_BOOK_MIME}' },
      body: buf
    });
    const data = await res.json();
    msg.textContent = res.ok ? '已发送至电脑，请在电脑窗口确认打开。' : (data.error || '发送失败');
  } catch (err) {
    msg.textContent = '网络错误或链接已过期。';
  }
});
</script>
</body>
</html>`
}

function strategyTitle(mode: string | undefined): string {
  if (mode === 'cycle-low-climb') return '最小爬坡'
  if (mode === 'cycle-shortest') return '最近距离'
  return '大路优先'
}

function readRawBody(req: http.IncomingMessage, maxBytes: number): Promise<Buffer> {
  return new Promise((resolve, reject) => {
    const chunks: Buffer[] = []
    let total = 0
    let done = false
    req.on('data', (chunk: Buffer) => {
      if (done) return
      total += chunk.byteLength
      if (total > maxBytes) {
        done = true
        req.destroy()
        reject(new Error('PAYLOAD_TOO_LARGE'))
        return
      }
      chunks.push(chunk)
    })
    req.on('end', () => {
      if (done) return
      done = true
      resolve(Buffer.concat(chunks))
    })
    req.on('error', (err) => {
      if (done) return
      done = true
      reject(err)
    })
  })
}

function extractUploadBytes(body: Buffer, contentType: string | undefined): Buffer {
  const ct = contentType ?? ''
  const match = /boundary=(?:"([^"]+)"|([^;\s]+))/i.exec(ct)
  if (!match) return body
  const boundary = `--${match[1] ?? match[2]}`
  const boundaryBuf = Buffer.from(boundary, 'ascii')
  const start = body.indexOf(boundaryBuf)
  if (start < 0) return body
  const headerStart = start + boundaryBuf.length
  const sep = Buffer.from('\r\n\r\n', 'ascii')
  const headerEnd = body.indexOf(sep, headerStart)
  if (headerEnd < 0) return body
  const dataStart = headerEnd + 4
  const endMarker = Buffer.from(`\r\n${boundary}`, 'ascii')
  const dataEnd = body.indexOf(endMarker, dataStart)
  if (dataEnd < 0) return body
  return body.subarray(dataStart, dataEnd)
}

export interface LanSessionOptions {
  bookBytes: Uint8Array
  summary: MeridianBookSummary
  boundsText: string
  preferredAddress?: string
  netmaskOverride?: string
  ttlMs?: number
  onReceived: (book: MeridianBookOpenResult) => void
  onExpired?: () => void
}

export class LanTransferManager {
  private server: http.Server | null = null
  private timer: ReturnType<typeof setTimeout> | null = null
  private activeToken: string | null = null

  get isRunning(): boolean {
    return this.server !== null
  }

  async start(opts: LanSessionOptions): Promise<LanTransferStartResult> {
    await this.stop()
    const interfaces = listLanInterfaces()
    let chosen: LanInterfaceInfo
    if (opts.preferredAddress === '127.0.0.1') {
      chosen = { name: 'Loopback', address: '127.0.0.1', netmask: opts.netmaskOverride ?? '255.0.0.0', cidr: '127.0.0.1/8', virtual: false }
    } else if (opts.preferredAddress) {
      const matched = interfaces.find((i) => i.address === opts.preferredAddress)
      if (!matched) throw new Error(`未找到网卡地址 ${opts.preferredAddress}`)
      chosen = matched
    } else if (interfaces.length > 0) {
      chosen = interfaces[0]
    } else {
      throw new Error('未检测到可用的局域网 IPv4 地址，请先连接 Wi-Fi')
    }

    const token = crypto.randomBytes(16).toString('hex')
    this.activeToken = token
    const ttlMs = opts.ttlMs ?? DEFAULT_TTL_MS
    const expiresAt = Date.now() + ttlMs
    const prefix = `/t/${token}`
    const bookBuffer = Buffer.from(opts.bookBytes)
    const netmask = opts.netmaskOverride ?? chosen.netmask
    const asciiName = 'meridian-route.meridian'
    const encodedName = encodeURIComponent(`${(opts.summary.name || 'meridian-route').slice(0, 40)}.meridian`)

    const server = http.createServer(async (req, res) => {
      if (this.activeToken !== token) {
        res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' })
        res.end('Not Found')
        return
      }
      if (!isSameSubnet(req.socket.remoteAddress, chosen.address, netmask)) {
        res.writeHead(403, { 'Content-Type': 'text/plain; charset=utf-8' })
        res.end('Forbidden')
        return
      }
      const reqPath = (req.url ?? '/').split('?')[0]
      if (!reqPath.startsWith(prefix)) {
        res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' })
        res.end('Not Found')
        return
      }
      const subPath = reqPath.slice(prefix.length) || '/'
      if ((req.method === 'GET' || req.method === 'HEAD') && (subPath === '/' || subPath === '')) {
        const html = renderMobilePage(token, opts.summary, opts.boundsText, expiresAt)
        res.writeHead(200, {
          'Content-Type': 'text/html; charset=utf-8',
          'Cache-Control': 'no-store'
        })
        if (req.method === 'HEAD') res.end()
        else res.end(html)
        return
      }
      if ((req.method === 'GET' || req.method === 'HEAD') && subPath === '/book.meridian') {
        res.writeHead(200, {
          'Content-Type': MERIDIAN_BOOK_MIME,
          'Content-Length': bookBuffer.byteLength,
          'Content-Disposition': `attachment; filename="${asciiName}"; filename*=UTF-8''${encodedName}`,
          'Cache-Control': 'no-store'
        })
        if (req.method === 'HEAD') res.end()
        else res.end(bookBuffer)
        return
      }
      if (req.method === 'POST' && subPath === '/upload') {
        try {
          const raw = await readRawBody(req, MERIDIAN_LIMITS.zipBytes + 64 * 1024)
          const payload = extractUploadBytes(raw, req.headers['content-type'])
          if (payload.byteLength === 0) throw new Error('未收到文件内容')
          if (payload.byteLength > MERIDIAN_LIMITS.zipBytes) throw new Error('PAYLOAD_TOO_LARGE')
          const parsed = await readMeridianBook(new Uint8Array(payload.buffer, payload.byteOffset, payload.byteLength))
          opts.onReceived(parsed)
          res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' })
          res.end(JSON.stringify({ ok: true, name: parsed.name, distanceM: parsed.summary.distanceM }))
          // Close session shortly after upload succeeds so single-use token is retired
          setTimeout(() => { if (this.activeToken === token) void this.stop() }, 800)
        } catch (err) {
          const tooLarge = (err as Error).message === 'PAYLOAD_TOO_LARGE'
          res.writeHead(tooLarge ? 413 : 400, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' })
          res.end(JSON.stringify({ ok: false, error: tooLarge ? '文件超过 16 MiB 上限' : (err as Error).message || '路书校验失败' }))
        }
        return
      }
      res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' })
      res.end('Not Found')
    })

    await new Promise<void>((resolve, reject) => {
      server.once('error', reject)
      server.listen(0, chosen.address, () => {
        server.off('error', reject)
        resolve()
      })
    })
    const addr = server.address()
    if (!addr || typeof addr === 'string') {
      server.close()
      throw new Error('局域网服务启动失败')
    }
    this.server = server
    this.timer = setTimeout(() => {
      if (this.activeToken === token) {
        void this.stop()
        opts.onExpired?.()
      }
    }, ttlMs)

    const url = `http://${chosen.address}:${addr.port}${prefix}/`
    const qrDataUrl = await QRCode.toDataURL(url, { width: 240, margin: 2, errorCorrectionLevel: 'M' })
    return {
      url,
      qrDataUrl,
      address: chosen.address,
      port: addr.port,
      expiresAt,
      interfaces,
      boundsText: opts.boundsText,
      summary: opts.summary
    }
  }

  async stop(): Promise<void> {
    this.activeToken = null
    if (this.timer) {
      clearTimeout(this.timer)
      this.timer = null
    }
    const server = this.server
    this.server = null
    if (!server) return
    await new Promise<void>((resolve) => {
      server.close(() => resolve())
      server.closeAllConnections?.()
    })
  }
}

const singleton = new LanTransferManager()

export function getLanTransferManager(): LanTransferManager {
  return singleton
}

export async function stopLanTransfer(): Promise<void> {
  await singleton.stop()
}
