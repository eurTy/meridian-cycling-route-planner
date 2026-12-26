/**
 * @file src/main/io/sync/discovery.ts
 * @description 可信局域网/Tailscale 判定、UDP 48450 主动探测应答器与 mDNS 广播应答器。
 * 发现结果仅用于提供候选地址，手机端仍须通过证书指纹固定的 TLS 握手与设备校验。
 */
import dgram from 'node:dgram'
import type { LanInterfaceInfo } from '../../../shared/meridian-book'
import { SYNC_SERVICE_TYPE } from '../../../shared/sync-protocol'
import { ipv4ToInt, isSameSubnet, listLanInterfaces } from '../lan-transfer'
import { SYNC_UDP_PORT } from './state'

export const UDP_PROBE_QUERY = 'MRDN?v1'

export interface UdpDiscoveryReply {
  v: 1
  deviceId: string
  port: number
  name: string
}

export function isTailscaleIp(ip: string): boolean {
  const n = ipv4ToInt(ip)
  if (n === null) return false
  return (n & 0xffc00000) === 0x64400000
}

export function isTrustedSyncRemote(
  remoteIp: string | undefined,
  interfaces: LanInterfaceInfo[] = listLanInterfaces(),
  allowLoopback = true
): boolean {
  if (!remoteIp) return false
  const clean = remoteIp.startsWith('::ffff:') ? remoteIp.slice(7) : remoteIp
  if (allowLoopback && (clean === '127.0.0.1' || clean === '::1')) return true
  if (isTailscaleIp(clean)) return true
  return interfaces.some((iface) => isSameSubnet(clean, iface.address, iface.netmask))
}

export function listSyncHosts(): string[] {
  const all = listLanInterfaces()
  const preferred = all.filter((i) => !i.virtual || isTailscaleIp(i.address))
  const source = preferred.length > 0 ? preferred : all
  return [...new Set(source.map((i) => i.address))]
}

export function buildUdpDiscoveryResponse(opts: {
  message: Buffer
  remoteIp: string
  deviceId: string
  deviceName: string
  port: number | null
  interfaces?: LanInterfaceInfo[]
  allowLoopback?: boolean
}): Buffer | null {
  if (!opts.port || opts.port <= 0) return null
  if (opts.message.toString('ascii').trim() !== UDP_PROBE_QUERY) return null
  if (!isTrustedSyncRemote(opts.remoteIp, opts.interfaces, opts.allowLoopback ?? true)) return null
  const reply: UdpDiscoveryReply = {
    v: 1,
    deviceId: opts.deviceId,
    port: opts.port,
    name: opts.deviceName
  }
  return Buffer.from(JSON.stringify(reply), 'utf8')
}

export interface DiscoveryHandle {
  stop: () => void
}

export function createUdpDiscoveryResponder(opts: {
  deviceId: string
  deviceName: string
  getPort: () => number | null
  udpPort?: number
  allowLoopback?: boolean
  getInterfaces?: () => LanInterfaceInfo[]
}): DiscoveryHandle {
  let socket: dgram.Socket | null = null
  try {
    const sock = dgram.createSocket({ type: 'udp4', reuseAddr: true })
    sock.on('error', () => {
      try { sock.close() } catch { /* ignore */ }
      if (socket === sock) socket = null
    })
    sock.on('message', (msg, rinfo) => {
      const payload = buildUdpDiscoveryResponse({
        message: msg,
        remoteIp: rinfo.address,
        deviceId: opts.deviceId,
        deviceName: opts.deviceName,
        port: opts.getPort(),
        interfaces: opts.getInterfaces?.(),
        allowLoopback: opts.allowLoopback
      })
      if (!payload) return
      sock.send(payload, rinfo.port, rinfo.address, () => undefined)
    })
    sock.bind(opts.udpPort ?? SYNC_UDP_PORT, '0.0.0.0')
    socket = sock
  } catch {
    socket = null
  }
  return {
    stop() {
      if (!socket) return
      try { socket.close() } catch { /* ignore */ }
      socket = null
    }
  }
}

export function createMdnsResponder(opts: {
  deviceId: string
  deviceName: string
  port: number
}): DiscoveryHandle {
  let socket: dgram.Socket | null = null
  try {
    const sock = dgram.createSocket({ type: 'udp4', reuseAddr: true })
    sock.on('error', () => {
      try { sock.close() } catch { /* ignore */ }
      if (socket === sock) socket = null
    })
    sock.on('message', (msg, rinfo) => {
      if (msg.length < 12) return
      if (!msg.toString('ascii').includes('meridian-sync')) return
      const ip = listSyncHosts()[0]
      if (!ip) return
      const parts = ip.split('.').map(Number)
      if (parts.length !== 4) return
      const encName = (name: string) =>
        Buffer.concat([
          ...name.split('.').filter(Boolean).map((l) => Buffer.concat([Buffer.from([l.length]), Buffer.from(l, 'ascii')])),
          Buffer.from([0])
        ])
      const svcType = encName(`${SYNC_SERVICE_TYPE}.local`)
      const instance = encName(`${opts.deviceId}.${SYNC_SERVICE_TYPE}.local`)
      const host = encName(`${opts.deviceId}.local`)
      const ptr = Buffer.concat([
        svcType,
        Buffer.from([0, 12, 0x80, 1, 0, 0, 0, 120]),
        Buffer.from([instance.length >> 8, instance.length & 0xff]),
        instance
      ])
      const srvBody = Buffer.concat([Buffer.from([0, 0, 0, 0, opts.port >> 8, opts.port & 0xff]), host])
      const srv = Buffer.concat([
        instance,
        Buffer.from([0, 33, 0x80, 1, 0, 0, 0, 120, srvBody.length >> 8, srvBody.length & 0xff]),
        srvBody
      ])
      const txtData = Buffer.concat([
        Buffer.from([`id=${opts.deviceId}`.length]),
        Buffer.from(`id=${opts.deviceId}`, 'ascii'),
        Buffer.from([`name=${opts.deviceName.slice(0, 24)}`.length]),
        Buffer.from(`name=${opts.deviceName.slice(0, 24)}`, 'utf8')
      ])
      const txt = Buffer.concat([
        instance,
        Buffer.from([0, 16, 0x80, 1, 0, 0, 0, 120, txtData.length >> 8, txtData.length & 0xff]),
        txtData
      ])
      const aRec = Buffer.concat([host, Buffer.from([0, 1, 0x80, 1, 0, 0, 0, 120, 0, 4, ...parts])])
      const hdr = Buffer.from([0, 0, 0x84, 0, 0, 0, 0, 4, 0, 0, 0, 0])
      sock.send(Buffer.concat([hdr, ptr, srv, txt, aRec]), rinfo.port, rinfo.address, () => undefined)
    })
    sock.bind(5353, '0.0.0.0', () => {
      try { sock.addMembership('224.0.0.251') } catch { /* ignore */ }
    })
    socket = sock
  } catch {
    socket = null
  }
  return {
    stop() {
      if (!socket) return
      try { socket.close() } catch { /* ignore */ }
      socket = null
    }
  }
}
