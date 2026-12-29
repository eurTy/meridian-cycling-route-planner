import { useEffect, useState } from 'react'
import type { ActivityRecord } from '@shared/types'
import type { StravaCommand, StravaStatus } from '@shared/strava'
import { useAppStore } from '../store/useAppStore'
import { stravaError } from './StravaPanel'

export function StravaRides({ records }: { records: ActivityRecord[] }) {
  const [state, setState] = useState<StravaStatus>()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const manage = useAppStore(s => s.setActiveModal)
  const rows = records.filter(r => r.fileFormat !== 'manual' && r.startedAt && r.endedAt)

  async function run(command: StravaCommand) {
    if (command.action !== 'status') {
      setBusy(true)
      setError('')
    }
    try { setState(await window.roadplan.strava(command)) }
    catch (e) { setError(stravaError(e)) }
    finally { if (command.action !== 'status') setBusy(false) }
  }
  useEffect(() => {
    void run({ action: 'status' })
    return window.roadplan.onStravaChanged(problem => {
      setError(problem ?? '')
      void run({ action: 'status' })
    })
  }, [records.length])

  return <section className="space-y-2 rounded-lg border border-line bg-panel p-2">
    <div className="flex items-center justify-between">
      <strong className="text-[#d3470b]">Strava</strong>
      <button className="ui-tool" onClick={() => manage('strava')}>{state?.connected ? '管理授权' : '连接 Strava'}</button>
    </div>
    {error && <p role="alert" className="text-[#bd480e]">{error}</p>}
    {state?.canUpload && <>
      <label className="flex items-center gap-2">
        <input type="checkbox" checked={state.automatic} disabled={busy}
          onChange={e => void run({ action: 'auto', enabled: e.target.checked })} />自动同步新骑行
      </label>
      <p className="text-[11px] text-muted">上传原始骑行记录，包含起终点与时间。自动同步仅适用于新入库记录。</p>
      <button className="ui-key w-full rounded-md py-2 hover:bg-hover" disabled={busy || !rows.length}
        onClick={() => void run({ action: 'upload' })}>{busy ? '正在同步…' : '同步未上传记录'}</button>
      <div className="max-h-60 overflow-y-auto">
        {rows.map(r => {
          const item = state.rides[r.recordId]
          return <div key={r.recordId} className="border-t border-line py-1.5">
            <div className="flex items-center gap-2">
              <div className="min-w-0 flex-1 tabular-nums">
                <p className="truncate font-medium" title={r.fileName}>{r.fileName}</p>
                <p className="text-[11px] text-muted">{r.startedAt?.slice(0, 10)} · {(r.rawDistanceM / 1000).toFixed(2)} km</p>
              </div>
              {item?.activity ? <span className="font-semibold text-[#fc4c02]">✓ 已同步</span>
                : <button className="ui-tool" disabled={busy}
                  onClick={() => void run({ action: 'upload', recordId: r.recordId })}>
                  {item?.pending ? '查询同步状态' : '同步至 Strava'}
                </button>}
            </div>
            {item?.error && <p role="status" className="text-[#bd480e]">{item.error}</p>}
          </div>
        })}
      </div>
    </>}
    {state?.connected && !state.canUpload && <p>请重新授权以同步骑行记录。</p>}
  </section>
}
