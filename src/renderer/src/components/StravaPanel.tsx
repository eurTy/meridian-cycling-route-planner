import { useEffect, useRef, useState } from 'react'
import type { StravaCommand, StravaRoute, StravaStatus } from '@shared/strava'
import type { PairedDeviceInfo } from '@shared/sync-protocol'
import { useAppStore } from '../store/useAppStore'

export const stravaError = (e: unknown) => e instanceof Error
  ? e.message.replace(/^Error invoking remote method .*?: Error: /, '') : 'Strava 请求失败'
const action = 'ui-key rounded-lg px-3 py-2 font-medium hover:bg-hover disabled:opacity-50'
const field = 'min-w-0 rounded-md border border-line bg-workspace p-2'
const orange = 'rounded-lg bg-[#c64008] px-3 py-2 font-semibold text-white disabled:opacity-50'

export function StravaPanel() {
  const [state, setState] = useState<StravaStatus>()
  const [devices, setDevices] = useState<PairedDeviceInfo[]>([])
  const [target, setTarget] = useState('')
  const [routes, setRoutes] = useState<StravaRoute[]>([])
  const [starred, setStarred] = useState(false)
  const [page, setPage] = useState(0)
  const [busy, setBusy] = useState('')
  const [notice, setNotice] = useState('')
  const live = useRef(false)
  const hasPlan = useAppStore(s => s.waypoints.length > 0)

  async function run(command: StravaCommand) {
    setBusy(command.action)
    setNotice('')
    try {
      const result = await window.roadplan.strava(command)
      if (!live.current) return
      setState(result)
      if (result.notice) setNotice(result.notice)
      if (result.plan) useAppStore.getState().startPlan(result.plan)
      if (command.action === 'list') {
        setPage(command.page)
        setRoutes(result.routes ?? [])
      }
      if (command.action === 'disconnect' || command.action === 'authorize') {
        setRoutes([])
        setPage(0)
        setTarget('')
      }
      if ((command.action === 'authorize' || command.action === 'status') && result.canRead) {
        await run({ action: 'list', page: 1 })
      }
    } catch (e) {
      setNotice(stravaError(e))
    } finally { setBusy('') }
  }

  useEffect(() => {
    live.current = true
    void run({ action: 'status' })
    void window.roadplan.getSyncStatus(true).then(status => setDevices(status.devices)).catch(() => setDevices([]))
    const stop = window.roadplan.onSyncEvent(e => {
      if (e.type === 'devices-changed') setDevices(e.devices)
    })
    return () => {
      live.current = false
      stop()
      void window.roadplan.strava({ action: 'cancel' }).catch(() => undefined)
    }
  }, [])

  const visible = starred ? routes.filter(r => r.starred) : routes
  return <>
    {busy && <p role="status" className="text-muted">{busy === 'authorize' ? '请在系统浏览器中确认授权…' : '正在处理…'}</p>}
    {notice && <p role="status" className="rounded-md bg-[#fff1eb] p-2 text-[#a53908]">{notice}</p>}
    <fieldset disabled={!!busy} className="space-y-3">
      {!state?.configured ? <form className="grid gap-2" autoComplete="off" onSubmit={event => {
        event.preventDefault()
        const data = new FormData(event.currentTarget)
        event.currentTarget.reset()
        void run({ action: 'configure', clientId: String(data.get('id')), secret: String(data.get('secret')) })
      }}>
        <p>填写个人 Strava 应用信息，授权回调域名设为 127.0.0.1。应用密钥仅加密保存在本机。</p>
        <input name="id" className={field} aria-label="应用编号" placeholder="应用编号（Client ID）" required />
        <input name="secret" type="password" autoComplete="new-password" className={field}
          aria-label="应用密钥" placeholder="应用密钥（Client Secret）" required />
        <div className="flex gap-2">
          <button type="submit" className={orange}>保存应用配置</button>
          <button type="button" className={action} onClick={() => void run({ action: 'fromFile' })}>读取本机配置文件</button>
        </div>
      </form> : <>
        <div className="flex flex-wrap items-center gap-2">
          <strong className="mr-auto">{state.connected ? 'Strava 已授权' : '应用已配置'}</strong>
          <button className={state.connected ? action : orange}
            onClick={() => void run({ action: 'authorize', privateRoutes: state.privateRoutes })}>
            {state.connected ? '重新授权' : '连接 Strava'}
          </button>
          <button className={action} onClick={() => void run({ action: 'disconnect' })}>
            {state.connected ? '解除本机授权' : '移除配置'}
          </button>
        </div>
        {state.connected && !state.canRead && <p>尚未获得路线读取权限，请重新授权以导入路线。</p>}
        {state.connected && !state.canUpload && <p>尚未获得上传权限，请重新授权后同步骑行记录。</p>}
        {!state.privateRoutes && <div className="flex flex-wrap items-center gap-2 text-muted">
          <span>读取私有路线需额外授予 read_all 权限。</span>
          <button className={action} onClick={() => void run({ action: 'authorize', privateRoutes: true })}>授权读取私有路线</button>
        </div>}
        <details className="rounded-lg border border-line p-2">
          <summary className="cursor-pointer">同步应用配置至个人手机</summary>
          <p className="my-2 text-muted">仅向所选手机传送应用编号和密钥。请在手机上独立授权。</p>
          <div className="flex items-center gap-2">
            <select aria-label="选择个人手机" className={field + ' flex-1'} value={target} onChange={e => setTarget(e.target.value)}>
              <option value="">选择已连接的手机</option>
              {devices.filter(d => d.connected).map(d => <option key={d.deviceId} value={d.deviceId}>{d.name}</option>)}
            </select>
            <button disabled={!devices.some(d => d.deviceId === target && d.connected)} className={action}
              onClick={() => void run({ action: 'send', deviceId: target })}>发送配置</button>
          </div>
        </details>
        {state.canRead && <>
          <div className="flex items-center gap-3 border-t border-line pt-3">
            <strong className="mr-auto">我的路线</strong>
            <label><input type="checkbox" checked={starred} onChange={e => setStarred(e.target.checked)} /> 仅显示本页星标</label>
            <button className={action} onClick={() => void run({ action: 'list', page: page || 1 })}>刷新</button>
          </div>
          {hasPlan && <p className="text-muted">导入后将替换当前规划，可通过撤销恢复。</p>}
          {!visible.length && !busy && <p className="text-muted">{starred ? '本页未返回星标路线' : '本页暂无路线'}</p>}
          {visible.map(r => <div key={r.id} className="flex items-center gap-3 border-b border-line pb-2">
            <div className="min-w-0 flex-1">
              <p className="truncate text-[13px] font-semibold" title={r.name}>{r.starred && '★ '}{r.name}</p>
              <p className="text-muted tabular-nums">{r.type} · {Number.isFinite(r.distance) ? (r.distance / 1000).toFixed(2) : '—'} km · ↑{Number.isFinite(r.elevation) ? Math.round(r.elevation) : '—'} m</p>
            </div>
            <button className={orange} onClick={() => void run({ action: 'import', id: r.id, name: r.name })}>导入规划</button>
          </div>)}
          <div className="flex items-center justify-between">
            <button className={action} disabled={page <= 1} onClick={() => void run({ action: 'list', page: page - 1 })}>上一页</button>
            <span>第 {page || 1} 页</span>
            <button className={action} disabled={routes.length < 25} onClick={() => void run({ action: 'list', page: page + 1 })}>下一页</button>
          </div>
        </>}
      </>}
    </fieldset>
  </>
}
