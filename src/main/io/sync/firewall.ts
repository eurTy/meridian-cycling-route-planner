/**
 * @file src/main/io/sync/firewall.ts
 * @description Windows 防火墙同步端口规则检测与单次提权放行（覆盖 profile=any，来源安全由服务端 isTrustedSyncRemote 严格限制）。
 * 严格仅依据 `netsh` 进程退出码判定（exitCode === 0），绝不解析英文 stdout 文本以兼容中文 Windows。
 */
import { execFile } from 'node:child_process'
import { SYNC_PORTS, SYNC_UDP_PORT } from './state'

export const FIREWALL_RULE_TCP = 'Meridian Sync TCP Any'
export const FIREWALL_RULE_UDP = 'Meridian Sync UDP Any'
export const FIREWALL_RULE_PROFILE = 'any' as const
export const LEGACY_FIREWALL_RULES = ['Meridian Sync TCP', 'Meridian Sync UDP'] as const

export interface SyncFirewallStatus {
  supported: boolean
  allowed: boolean
}

function runCommand(file: string, args: string[], timeoutMs = 15_000): Promise<number> {
  return new Promise((resolve) => {
    const child = execFile(file, args, { windowsHide: true, timeout: timeoutMs }, (err) => {
      if (!err) {
        resolve(0)
        return
      }
      const code = (err as { code?: unknown }).code
      resolve(typeof code === 'number' ? code : 1)
    })
    child.on('error', () => resolve(1))
  })
}

export function buildFirewallFixCommand(
  tcpRange = `${SYNC_PORTS[0]}-${SYNC_PORTS[SYNC_PORTS.length - 1]}`,
  udpPort = SYNC_UDP_PORT
): string {
  const deletes = [...LEGACY_FIREWALL_RULES, FIREWALL_RULE_TCP, FIREWALL_RULE_UDP]
    .map((name) => `netsh advfirewall firewall delete rule name="${name}" >nul 2>&1`)
  const adds = [
    `netsh advfirewall firewall add rule name="${FIREWALL_RULE_TCP}" dir=in action=allow protocol=TCP localport=${tcpRange} profile=${FIREWALL_RULE_PROFILE}`,
    `netsh advfirewall firewall add rule name="${FIREWALL_RULE_UDP}" dir=in action=allow protocol=UDP localport=${udpPort} profile=${FIREWALL_RULE_PROFILE}`
  ]
  return [...deletes, ...adds].join(' & ')
}

export async function checkSyncFirewallStatus(): Promise<SyncFirewallStatus> {
  if (process.platform !== 'win32') {
    return { supported: false, allowed: true }
  }
  const code = await runCommand('netsh', [
    'advfirewall',
    'firewall',
    'show',
    'rule',
    `name=${FIREWALL_RULE_TCP}`
  ], 8_000)
  return { supported: true, allowed: code === 0 }
}

export async function fixSyncFirewall(): Promise<SyncFirewallStatus> {
  if (process.platform !== 'win32') {
    return { supported: false, allowed: true }
  }
  const cmdScript = buildFirewallFixCommand()
  const escaped = cmdScript.replace(/'/g, "''")
  const psCommand = `Start-Process -FilePath 'cmd.exe' -Verb RunAs -Wait -WindowStyle Hidden -ArgumentList '/c ${escaped}'`
  await runCommand('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', psCommand], 60_000)
  return checkSyncFirewallStatus()
}
