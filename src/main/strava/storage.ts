import { app, safeStorage } from 'electron'
import { existsSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { StravaError, type Connection, type Vault } from './client'

export function atomicWrite(file: string, bytes: Buffer | string) {
  try {
    writeFileSync(file + '.tmp', bytes, { mode: 0o600 })
    renameSync(file + '.tmp', file)
  } catch { throw new StravaError('无法保存 Strava 状态，请检查本机存储') }
}

export function localVault(): Vault {
  const file = join(app.getPath('userData'), 'strava.bin')
  function requireStorage() {
    if (!safeStorage.isEncryptionAvailable() ||
        (process.platform === 'linux' && safeStorage.getSelectedStorageBackend() === 'basic_text')) {
      throw new StravaError('系统安全存储不可用，无法保存授权')
    }
  }
  return {
    read(): Connection | undefined {
      if (!existsSync(file)) return
      requireStorage()
      try { return JSON.parse(safeStorage.decryptString(readFileSync(file))) }
      catch { throw new StravaError('无法读取本机授权，请检查系统安全存储') }
    },
    write(value) {
      if (!value) return rmSync(file, { force: true })
      requireStorage()
      atomicWrite(file, safeStorage.encryptString(JSON.stringify(value)))
    }
  }
}

// Read only on explicit user action, at runtime. Never bake a secret into the app.
export function localConfig() {
  const file = join(app.isPackaged ? dirname(process.execPath) : process.cwd(), '.env.meridian.local')
  if (!existsSync(file)) throw new StravaError('未找到本机配置文件')
  const source = readFileSync(file, 'utf8')
  return {
    clientId: source.match(/^(?:MERIDIAN_)?STRAVA_CLIENT_ID=(\d+)\s*$/m)?.[1] ?? '',
    secret: source.match(/^(?:MERIDIAN_)?STRAVA_CLIENT_SECRET=(\S+)\s*$/m)?.[1] ?? ''
  }
}
