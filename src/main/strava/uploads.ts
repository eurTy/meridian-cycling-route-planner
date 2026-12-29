import { setTimeout as wait } from 'node:timers/promises'
import type { ActivityRecord } from '../../shared/types'
import type { StravaRideStatus } from '../../shared/strava'
import { checkHttp, decode, message, StravaClient, StravaError, StravaRateLimit, validId } from './client'
import { isRide, type RideFile } from './rides'

export interface UploadEntry {
  activity?: string
  upload?: string
  sending?: boolean
  error?: string
}
export type Ledger = Record<string, UploadEntry>
const unknownResult = '上次提交结果未知，请先在 Strava 核对后再单独重试'

export function duplicateId(error: string) {
  const duplicate = /\bduplicate of activity\b([\s\S]*)/i.exec(error)?.[1]
  if (!duplicate) return ''
  const link = duplicate.match(/\/activities\/(\d+)\b/i)
  const plain = duplicate.replace(/<[^>]+>|&nbsp;/gi, ' ').match(/^[\s:#]*(\d+)\b/)
  return validId(link?.[1] ?? plain?.[1])
}

async function result(response: Response) {
  if ([401, 403, 429].includes(response.status) || response.status >= 500) checkHttp(response.status)
  const raw = await response.text()
  let data
  try { data = decode(raw) } catch {
    checkHttp(response.status)
    throw new StravaError('上传结果无法识别')
  }
  const error = String(data.error || data.message || '')
  const duplicate = duplicateId(error)
  if (duplicate) return { activity: duplicate }
  checkHttp(response.status)
  if (error) throw new Rejected('Strava 未接受此记录，请检查文件或重复活动')
  const activity = validId(data.activity_id)
  if (activity) return { activity }
  const upload = validId(data.id_str) || validId(data.id)
  if (!upload) throw new StravaError('未取得有效上传编号')
  return { upload }
}
class Rejected extends StravaError {}

export class Uploads {
  private active = new Map<string, Promise<void>>()
  private rateLimitVersion = 0
  constructor(private client: StravaClient, private ledger: Ledger, private save: (ledger: Ledger) => void,
    private file: (ride: ActivityRecord) => Promise<RideFile>) {}

  status(rows: ActivityRecord[]) {
    const states: Record<string, StravaRideStatus> = {}
    const owner = this.client.account
    if (!owner) return states
    for (const row of rows) {
      const key = owner + '/' + row.fileSha256
      const item = this.ledger[key]
      const busy = this.active.has(key)
      if (item || busy) states[row.recordId] = {
        activity: item?.activity, pending: busy || !!item?.upload,
        error: busy ? undefined : item?.sending ? unknownResult : item?.error
      }
    }
    return states
  }

  async run(rows: ActivityRecord[], mode: 'auto' | 'batch' | 'single' | 'resume') {
    const owner = this.client.account
    const session = this.client.session
    const version = this.rateLimitVersion
    const current = () => session !== undefined && this.client.session === session && this.rateLimitVersion === version
    const state = this.client.status()
    if (mode === 'auto' && !state.automatic) return
    if (!owner || !state.canUpload) {
      if (mode === 'resume') return
      throw new StravaError('请先授权上传骑行记录')
    }
    for (const row of rows) {
      if (!current() || (mode === 'auto' && !this.client.status().automatic)) return
      const key = owner + '/' + row.fileSha256
      const item = this.ledger[key]
      if (item?.activity || (mode === 'resume' && !item?.upload)) continue
      if (!isRide(row) && mode !== 'single') continue
      let job = this.active.get(key)
      if (!job) {
        if (item?.sending && mode !== 'single') continue
        job = this.upload(row, key, owner, current).finally(() => this.active.delete(key))
        this.active.set(key, job)
      }
      await job
    }
  }

  private async upload(row: ActivityRecord, key: string, owner: string, current: () => boolean) {
    let upload = this.ledger[key]?.upload
    let sending = false
    const persist = (entry: UploadEntry) => {
      this.ledger[key] = entry
      this.save(this.ledger)
    }
    try {
      if (!upload) {
        const { format, bytes } = await this.file(row)
        if (!current()) return
        const body = new FormData()
        body.set('data_type', format)
        body.set('external_id', row.fileSha256)
        body.set('file', new Blob([new Uint8Array(bytes)], { type: format === 'fit' ? 'application/octet-stream' : 'application/gpx+xml' }), 'ride.' + format)
        const response = await this.client.api(owner, '/uploads', body, posting => {
          if (posting && !current()) throw new StravaError('授权已变更')
          persist({ sending: posting })
          sending = posting
        })
        if (response.status >= 400 && response.status < 500) sending = false
        const reply = await result(response)
        sending = false
        if (reply.activity) return persist(reply)
        upload = reply.upload
        persist({ upload })
      }
      for (let n = 0; n < 15; n++) {
        await wait(n < 4 ? 1200 : 3000)
        if (!current()) return
        const reply = await result(await this.client.api(owner, '/uploads/' + upload))
        if (reply.activity) return persist(reply)
      }
      persist({ upload, error: 'Strava 仍在处理，请稍后查询' })
    } catch (e) {
      // Stop all overlapping batches, but let a later explicit retry start afresh.
      if (!current() && !this.ledger[key]?.sending && !upload) return
      if (e instanceof StravaRateLimit && current()) this.rateLimitVersion++
      if (e instanceof Rejected) persist({ error: e.message })
      else persist({ upload, sending, error: message(e) })
    }
  }
}
