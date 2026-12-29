import { randomBytes } from 'node:crypto'
import type { AppConfig } from './client'

export class AppHandoffs {
  private offers = new Map<string, { key: string; app: AppConfig; expires: number }>()

  offer(device: string, { clientId, secret }: AppConfig) {
    const key = randomBytes(24).toString('hex')
    const entry = { key, app: { clientId, secret }, expires: Date.now() + 90_000 }
    this.offers.set(device, entry)
    setTimeout(() => {
      if (this.offers.get(device) === entry) this.revoke(device)
    }, 90_000).unref()
    return key
  }

  claim(device: string, key: unknown) {
    const entry = this.offers.get(device)
    if (!entry || key !== entry.key || entry.expires <= Date.now()) return
    this.revoke(device)
    return entry.app
  }

  revoke(device: string) { this.offers.delete(device) }
  clear() { this.offers.clear() }
}
