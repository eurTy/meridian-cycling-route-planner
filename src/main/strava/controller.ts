import { app, BrowserWindow, shell } from 'electron'
import { existsSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { IPC } from '../../shared/ipc'
import type { GeoPackageStore } from '../db/geopackage'
import type { ActivityRecord } from '../../shared/types'
import { originalRide } from './rides'
import { Uploads } from './uploads'
import { atomicWrite } from './storage'
import type { StravaCommand, StravaResult } from '../../shared/strava'
import type { DeviceSyncManager } from '../io/device-sync'
import { message, StravaClient, StravaError } from './client'
import { localConfig, localVault } from './storage'
import { importRoute, listRoutes } from './routes'

export function stravaController(sync: DeviceSyncManager, store: GeoPackageStore) {
  const client = new StravaClient(localVault(), url => shell.openExternal(url))
  const file = join(app.getPath('userData'), 'strava-uploads.json')
  let queue: Uploads | undefined
  function uploads() {
    if (!queue) {
      try {
        const ledger = existsSync(file) ? JSON.parse(readFileSync(file, 'utf8')) : {}
        queue = new Uploads(client, ledger, state => atomicWrite(file, JSON.stringify(state)),
          row => originalRide(row, store.rideSource(row)))
      } catch { throw new StravaError('无法读取上传记录，已暂停同步') }
    }
    return queue
  }
  function notify(error?: string) {
    for (const win of BrowserWindow.getAllWindows()) {
      if (!win.isDestroyed()) win.webContents.send(IPC.STRAVA_CHANGED, error)
    }
  }
  async function background(mode: 'auto' | 'resume', added?: ActivityRecord[]) {
    try {
      if (!client.account || (mode === 'auto' && !client.status().automatic)) return
      await uploads().run(added ?? store.listRecords(), mode)
      notify()
    } catch (e) { notify(message(e)) }
  }
  async function request(command: StravaCommand): Promise<StravaResult> {
    try {
      const extra: Partial<StravaResult> = {}
      switch (command.action) {
        case 'configure':
        case 'fromFile':
          client.configure(command.action === 'configure' ? command : localConfig())
          sync.clearStravaOffers()
          break
        case 'authorize':
          await client.authorize(command.privateRoutes)
          break
        case 'cancel': client.cancel(); break
        case 'disconnect':
          sync.clearStravaOffers()
          await client.disconnect()
          break
        case 'send':
          if (!sync.offerStravaApp(command.deviceId, client.config())) throw new StravaError('请选择已连接的手机')
          extra.notice = '请在所选手机上于 90 秒内确认接收，并在手机浏览器中授权。'
          break
        case 'list': extra.routes = await listRoutes(client, command.page); break
        case 'import': extra.plan = await importRoute(client, command.id, command.name); break
        case 'auto': client.automatic(command.enabled === true); break
        case 'upload': {
          const rows = store.listRecords()
          if (command.recordId === undefined) await uploads().run(rows, 'batch')
          else await uploads().run(rows.filter(r => r.recordId === command.recordId), 'single')
          break
        }
      }
      const status = client.status()
      if (status.connected && ['status', 'upload', 'auto'].includes(command.action)) {
        status.rides = uploads().status(store.listRecords())
      }
      if (command.action === 'authorize' || command.action === 'disconnect') notify()
      return { ...status, ...extra }
    } catch (error) { throw new Error(message(error)) }
  }
  return { request, background }
}
