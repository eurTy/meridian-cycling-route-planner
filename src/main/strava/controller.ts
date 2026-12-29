import { shell } from 'electron'
import type { StravaCommand, StravaResult } from '../../shared/strava'
import type { DeviceSyncManager } from '../io/device-sync'
import { message, StravaClient, StravaError } from './client'
import { localConfig, localVault } from './storage'
import { importRoute, listRoutes } from './routes'

export function stravaController(sync: DeviceSyncManager) {
  const client = new StravaClient(localVault(), url => shell.openExternal(url))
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
        case 'auto': client.automatic(command.enabled); break
      }
      return { ...client.status(), ...extra }
    } catch (error) { throw new Error(message(error)) }
  }
  return { request }
}
