/**
 * @file src/renderer/src/components/Modals.tsx
 * @description 全局模态弹窗集合：隐私禁区（圆形/多边形）管理、版本快照与回滚、
 * 本地 BRouter 瓦片状态，以及脱敏审计交付报告弹窗。
 */
import React, { useEffect, useState } from 'react'
import { StravaPanel } from './StravaPanel'
import { CheckCircle2, Cpu, Download, History, Shield, Smartphone, Trash2, X } from 'lucide-react'
import { canPrepareRoutingCoverage } from '@shared/route-choices'
import type { LocalRoutingStatus, PrivacyZone, RoutingCacheLimitMiB } from '@shared/types'
import { OnlineProbe, PassageSettings, RoutingLogs, RoutingPreference } from './RoutingDetails'
import { acknowledgeDelivery, deliveryStatus, phoneLabel, type PhoneDelivery } from '@shared/phone-delivery'
import { movablePanel } from './movable-panel'
import { useAppStore } from '../store/useAppStore'

export const Modals: React.FC = () => {
  const activeModal = useAppStore((s) => s.activeModal)
  const coverageLegId = useAppStore((s) => s.coverageLegId)
  const setActiveModal = useAppStore((s) => s.setActiveModal)
  const project = useAppStore((s) => s.project)
  const setProject = useAppStore((s) => s.setProject)
  const localRouting = useAppStore((s) => s.localRoutingStatus)
  const setLocalRoutingStatus = useAppStore((s) => s.setLocalRoutingStatus)
  const legs = useAppStore((s) => s.legs)
  const hasTransfer = legs.some(leg => leg.mode === 'transfer')
  const downloading = useAppStore((s) => Object.values(s.routeProgress).includes('preparing-coverage'))
  const routingActive = useAppStore((s) => s.isRouting)
  const lastAuditReport = useAppStore((s) => s.lastAuditReport)
  const setDrawingPrivacyPolygon = useAppStore((s) => s.setDrawingPrivacyPolygon)
  const pushToast = useAppStore((s) => s.pushToast)

  const [zoneName, setZoneName] = useState('家庭/起点隐私圈')
  const [zoneLon, setZoneLon] = useState('116.3970')
  const [zoneLat, setZoneLat] = useState('39.9080')
  const [zoneRadius, setZoneRadius] = useState('500')
  const [snapNote, setSnapNote] = useState('')
  const [busy, setBusy] = useState(false)
  const [tileStatusError, setTileStatusError] = useState(false)
  const [routingBusy, setRoutingBusy] = useState(false)
  const [backupDraft, setBackupDraft] = useState<string>()
  const dialog = React.useRef<HTMLDialogElement>(null)
  useEffect(() => {
    const element = dialog.current
    if (!element) return
    const origin = document.activeElement
    element.showModal()
    const release = movablePanel(element)
    return () => {
      release?.()
      element.close()
      if (origin instanceof HTMLElement && origin !== document.body && origin.isConnected) {
        origin.focus({ preventScroll: true })
      }
    }
  }, [activeModal])

  useEffect(() => {
    if (activeModal !== 'local-routing') {
      setBackupDraft(undefined)
      return
    }
    if (routingBusy) return
    let active = true
    setTileStatusError(false)
    void window.roadplan.getLocalRoutingStatus().then((status) => {
      if (active) setLocalRoutingStatus(status)
    }).catch(() => { if (active) setTileStatusError(true) })
    return () => { active = false }
  }, [activeModal, downloading, routingActive, routingBusy, setLocalRoutingStatus])

  const bookOrigin = useAppStore((s) => s.bookOrigin)
  const bookReadOnly = useAppStore((s) => s.bookReadOnly)
  const incomingBook = useAppStore((s) => s.incomingBook)
  const acceptIncomingBook = useAppStore((s) => s.acceptIncomingBook)
  const saveIncomingAsCopy = useAppStore((s) => s.saveIncomingAsCopy)
  const applyIncomingStrategiesOnly = useAppStore((s) => s.applyIncomingStrategiesOnly)
  const setIncomingBook = useAppStore((s) => s.setIncomingBook)
  const buildMeridianBookInput = useAppStore((s) => s.buildMeridianBookInput)
  const [bookCopies, setBookCopies] = useState<import('@shared/meridian-book').MeridianBookCopyMeta[]>([])
  const [copiesLoading, setCopiesLoading] = useState(false)
  const [lanInfo, setLanInfo] = useState<import('@shared/meridian-book').LanTransferStartResult | null>(null)
  const [lanError, setLanError] = useState<string | null>(null)
  const [lanAddr, setLanAddr] = useState<string | undefined>(undefined)
  const [lanRemainSec, setLanRemainSec] = useState(0)
  const [transferMode, setTransferMode] = useState<'connect' | 'share'>('connect')
  const [showAddDeviceQr, setShowAddDeviceQr] = useState(false)
  const [showManualLink, setShowManualLink] = useState(false)
  const [syncStatus, setSyncStatus] = useState<import('@shared/sync-protocol').SyncStatusSnapshot | null>(null)
  const [pairSession, setPairSession] = useState<import('@shared/sync-protocol').SyncPairingSession | null>(null)
  const [syncError, setSyncError] = useState<string | null>(null)
  const [syncBusy, setSyncBusy] = useState(false)
  const [firewallAllowed, setFirewallAllowed] = useState<boolean>(true)
  const [firewallBusy, setFirewallBusy] = useState(false)

  const formatSyncError = (err: unknown): string => {
    const msg = (err as Error)?.message ?? ''
    if (msg.includes('重启电脑端') || msg.includes('冲突软件')) return '同步服务启动失败，请重启电脑端或关闭冲突软件'
    return '连接失败，请确认电脑和手机已连接同一无线网络'
  }

  const refreshSyncStatus = async (autoPairIfEmpty = false) => {
    try {
      const status = await window.roadplan.getSyncStatus()
      setSyncStatus(status)
      if (autoPairIfEmpty && status.devices.length === 0) {
        const session = await window.roadplan.startSyncPairing()
        setPairSession(session)
      }
      return status
    } catch (err) {
      setSyncError(formatSyncError(err))
      return null
    }
  }

  const refreshFirewallStatus = async () => {
    try {
      const fw = await window.roadplan.getSyncFirewallStatus()
      setFirewallAllowed(fw.allowed)
    } catch {
      setFirewallAllowed(true)
    }
  }

  const handleFixFirewall = async () => {
    setFirewallBusy(true)
    try {
      const fw = await window.roadplan.fixSyncFirewall()
      setFirewallAllowed(fw.allowed)
      pushToast(fw.allowed ? '已允许手机连接这台电脑' : '未授权连接，请在系统提示中选择允许', fw.allowed ? 'success' : 'warning')
    } catch {
      pushToast('未授权连接，请在系统提示中选择允许', 'warning')
    } finally {
      setFirewallBusy(false)
    }
  }

  const startPairing = async () => {
    if (armed.current) target.current = 'awaiting-new-pair'
    setSyncError(null)
    setSyncBusy(true)
    try {
      const session = await window.roadplan.startSyncPairing()
      setPairSession(session)
      setShowAddDeviceQr(true)
      await refreshSyncStatus(false)
    } catch (err) {
      setSyncError(formatSyncError(err))
    } finally {
      setSyncBusy(false)
    }
  }

  const phoneOpen = activeModal === 'phone-transfer' || activeModal === 'phone-send'
  const sendEntry = activeModal === 'phone-send'
  const armed = React.useRef(false)
  const target = React.useRef<string | undefined>(undefined)
  const [delivery, setDelivery] = useState<PhoneDelivery>()
  const pushHandoff = async (deviceId: string) => {
    armed.current = false
    const id = crypto.randomUUID()
    setSyncError(null)
    setDelivery({ id, deviceId, phase: 'sending' })
    try {
      const input = buildMeridianBookInput()
      const map = (window as Window & { __roadplanMap?: { getCenter(): { lng: number; lat: number }; getZoom(): number } }).__roadplanMap
      const center = map?.getCenter()
      const res = await window.roadplan.pushSyncHandoff(input, bookOrigin, {
        targetDeviceId: deviceId, transferId: id, splitTransfers: hasTransfer, centerLon: center?.lng, centerLat: center?.lat, zoom: map?.getZoom()
      })
      setDelivery(d => d?.id === id && d.phase === 'sending' ?
        { ...d, phase: res.delivered ? 'waiting' : 'failed' } : d)
    } catch (error) {
      if (hasTransfer) setSyncError((error as Error).message)
      setDelivery(d => d?.id === id && d.phase === 'sending' ? { ...d, phase: 'failed' } : d)
    }
  }
  useEffect(() => {
    armed.current = sendEntry
    target.current = undefined
    setDelivery(undefined)
    setSyncStatus(null)
    if (!phoneOpen) return
    return window.roadplan.onSyncEvent(event => {
      if (event.type === 'devices-changed') {
        setSyncStatus(old => old && { ...old, devices: event.devices })
        if (event.pairedDeviceId) {
          target.current = event.pairedDeviceId
          setShowAddDeviceQr(false)
          setShowManualLink(false)
          setPairSession(null)
        }
      } else if (event.type === 'handoff-received') {
        setDelivery(d => acknowledgeDelivery(d, event))
      }
    })
  }, [phoneOpen, sendEntry])
  useEffect(() => {
    if (transferMode !== 'connect' || !phoneOpen || !sendEntry || !armed.current || !syncStatus || routingActive || !legs.length) return
    const devices = syncStatus.devices
    if (target.current === undefined && devices.length === 1) target.current = devices[0].deviceId
    const dev = devices.find(d => d.deviceId === target.current)
    if (dev?.connected) void pushHandoff(dev.deviceId)
  }, [phoneOpen, sendEntry, syncStatus, routingActive, legs, hasTransfer, transferMode])
  useEffect(() => {
    if (delivery?.phase !== 'waiting') return
    const timer = setTimeout(() => setDelivery(d => d?.id === delivery.id && d.phase === 'waiting' ?
      { ...d, phase: 'unconfirmed' } : d), 45_000)
    return () => clearTimeout(timer)
  }, [delivery])

  const startLan = async (preferredAddress?: string) => {
    setLanError(null)
    try {
      const input = buildMeridianBookInput()
      const res = await window.roadplan.startLanTransfer({ input, origin: bookOrigin, preferredAddress })
      setLanInfo(res)
      setLanAddr(res.address)
      setLanRemainSec(Math.max(0, Math.round((res.expiresAt - Date.now()) / 1000)))
    } catch (err) {
      setLanInfo(null)
      setLanError((err as Error).message)
    }
  }

  useEffect(() => {
    if (activeModal !== 'book-copies') return
    let active = true
    setCopiesLoading(true)
    void window.roadplan.listBookCopies().then((items) => {
      if (active) setBookCopies(items)
    }).catch(() => {
      if (active) pushToast('读取本机副本失败', 'error')
    }).finally(() => {
      if (active) setCopiesLoading(false)
    })
    return () => { active = false }
  }, [activeModal, pushToast])

  useEffect(() => {
    if (!phoneOpen) {
      if (lanInfo) {
        setLanInfo(null)
        void window.roadplan.stopLanTransfer().catch(() => undefined)
      }
      setLanError(null)
      setPairSession(null)
      setSyncError(null)
      setTransferMode('connect')
      setShowAddDeviceQr(false)
      setShowManualLink(false)
      return
    }
    if (transferMode === 'connect') {
      void window.roadplan.stopLanTransfer().catch(() => undefined)
      void refreshSyncStatus(true)
      void refreshFirewallStatus()
      return
    }
    if (hasTransfer) {
      setLanInfo(null)
      return
    }
    void startLan(lanAddr)
    return () => {
      void window.roadplan.stopLanTransfer().catch(() => undefined)
    }
  }, [activeModal, transferMode, hasTransfer])

  useEffect(() => {
    if (!lanInfo) return
    const tick = setInterval(() => {
      const left = Math.max(0, Math.round((lanInfo.expiresAt - Date.now()) / 1000))
      setLanRemainSec(left)
      if (left === 0) clearInterval(tick)
    }, 1000)
    return () => clearInterval(tick)
  }, [lanInfo])

  const closeModal = () => {
    if (activeModal === 'incoming-book') setIncomingBook(null)
    setActiveModal('none')
  }

  if (activeModal === 'none') return null
  const retryLegs = activeModal === 'local-routing'
    ? legs.filter((leg) => canPrepareRoutingCoverage(leg) && (!coverageLegId || leg.id === coverageLegId))
    : []
  const retryCoverage = () => {
    setActiveModal('none')
    const { retryLeg } = useAppStore.getState()
    for (const leg of retryLegs) void retryLeg(leg.id)
  }
  const runRoutingAction = async (action: () => Promise<LocalRoutingStatus>) => {
    setRoutingBusy(true)
    try {
      setLocalRoutingStatus(await action())
      return true
    } catch (error) {
      pushToast((error as Error).message, 'error')
      return false
    } finally {
      setRoutingBusy(false)
    }
  }
  const backupUrl = backupDraft ?? localRouting?.onlineBackupUrl ?? ''
  const cache = localRouting?.cache

  const handleSaveCircleZone = async () => {
    const lon = Number(zoneLon)
    const lat = Number(zoneLat)
    const rad = Number(zoneRadius)
    if (!Number.isFinite(lon) || !Number.isFinite(lat) || !Number.isFinite(rad)) {
      pushToast('请输入有效的经纬度与半径', 'warning')
      return
    }
    const zone: PrivacyZone = {
      zoneId: `pz_${Date.now()}`,
      name: zoneName.trim() || '隐私保护区',
      shapeType: 'circle',
      coordinates: [[lon, lat]],
      radiusM: Math.max(50, rad),
      exitGates: [],
      enabled: true,
      createdAt: new Date().toISOString()
    }
    setProject(await window.roadplan.savePrivacyZone(zone))
    pushToast('已添加圆形隐私裁切区', 'success')
  }

  return (
    <dialog ref={dialog} aria-labelledby="studio-dialog-title" onCancel={closeModal}
      className={`ui-glass m-auto w-full max-w-xl overflow-hidden rounded-2xl text-xs${activeModal === 'local-routing' ? ' routing-dialog' : ''}`}>
      <div data-move-handle="" className="flex items-center justify-between px-4 py-2 border-b border-line">
        <h2 id="studio-dialog-title" className="font-semibold text-sm flex items-center gap-2">
          {activeModal === 'privacy' && (
            <>
              <Shield className="w-4 h-4 text-ink" /> 隐私区配置与整段几何裁切
            </>
          )}
          {activeModal === 'snapshots' && (
            <>
              <History className="w-4 h-4 text-ink" /> GeoPackage 版本快照与 SHA-256 回滚
            </>
          )}
          {activeModal === 'local-routing' && (
            <>
              <Cpu className="w-4 h-4 text-ink" /> 本地 BRouter 算路与缓存
            </>
          )}
          {activeModal === 'audit' && (
            <>
              <CheckCircle2 className="w-4 h-4 text-ink" /> 脱敏交付与校验报告
            </>
          )}
          {activeModal === 'strava' && 'Strava · 路线与授权'}
          {phoneOpen && (
            <>
              <Smartphone className="w-4 h-4 text-ink" /> {transferMode === 'share' ? '分享路线' : sendEntry ? '发送至手机' : '连接手机'}
            </>
          )}
          {activeModal === 'incoming-book' && (
            <>
              <Download className="w-4 h-4 text-ink" /> 确认打开路线 (.meridian)
            </>
          )}
          {activeModal === 'book-copies' && (
            <>
              <History className="w-4 h-4 text-ink" /> 路线库
            </>
          )}
        </h2>
        <button type="button" aria-label="关闭弹窗" onClick={closeModal} className="ui-icon-btn">
          <X className="w-4 h-4" />
        </button>
      </div>

      <div className="p-4 max-h-[74vh] overflow-y-auto overscroll-contain space-y-3">
        {activeModal === 'strava' && <StravaPanel />}
        {activeModal === 'privacy' && (
          <>
            <div className="p-2.5 rounded-md bg-panel border border-line space-y-2">
              <div className="font-medium text-ink">新增圆形隐私区（导出时整段裁切并留白）</div>
              <div className="grid grid-cols-2 gap-2">
                <input
                  aria-label="区域名称" value={zoneName}
                  onChange={(e) => setZoneName(e.target.value)}
                  placeholder="区域名称"
                  className="bg-workspace border border-line rounded-md px-2 py-1"
                />
                <input
                  aria-label="半径 (m)" value={zoneRadius}
                  onChange={(e) => setZoneRadius(e.target.value)}
                  placeholder="半径 (m)"
                  className="bg-workspace border border-line rounded-md px-2 py-1 tabular-nums"
                />
                <input
                  aria-label="经度 WGS-84" value={zoneLon}
                  onChange={(e) => setZoneLon(e.target.value)}
                  placeholder="经度 WGS-84"
                  className="bg-workspace border border-line rounded-md px-2 py-1 tabular-nums"
                />
                <input
                  aria-label="纬度 WGS-84" value={zoneLat}
                  onChange={(e) => setZoneLat(e.target.value)}
                  placeholder="纬度 WGS-84"
                  className="bg-workspace border border-line rounded-md px-2 py-1 tabular-nums"
                />
              </div>
              <div className="flex gap-2">
                <button
                  onClick={() => void handleSaveCircleZone()}
                  className="ui-key flex-1 py-1.5 rounded-md bg-panel hover:bg-hover text-ink font-medium"
                >
                  添加圆形隐私区
                </button>
                <button
                  onClick={() => {
                    setDrawingPrivacyPolygon(true)
                    setActiveModal('none')
                    pushToast('请在地图上点击绘制多边形隐私区（双击闭合）', 'info')
                  }}
                  className="ui-key flex-1 py-1.5 rounded-md bg-panel hover:bg-hover text-ink font-medium"
                >
                  在地图上手绘多边形隐私区
                </button>
              </div>
            </div>

            <div className="space-y-1.5">
              {(project?.privacyZones ?? []).map((z) => (
                <div
                  key={z.zoneId}
                  className="flex items-center justify-between p-2 rounded-md bg-workspace border border-line"
                >
                  <div>
                    <div className="font-medium text-ink">{z.name}</div>
                    <div className="text-[11px] text-muted">
                      {z.shapeType === 'circle' ? `圆形 · 半径 ${z.radiusM} m` : `多边形 · ${z.coordinates.length} 顶点`}
                    </div>
                  </div>
                  <button
                    onClick={async () => {
                      setProject(await window.roadplan.deletePrivacyZone(z.zoneId))
                    }}
                    aria-label={`删除隐私区 ${z.name}`} className="ui-icon-btn"
                  >
                    <Trash2 className="w-4 h-4" />
                  </button>
                </div>
              ))}
            </div>
          </>
        )}

        {activeModal === 'snapshots' && (
          <>
            <div className="flex gap-2">
              <input
                aria-label="快照备注" value={snapNote}
                onChange={(e) => setSnapNote(e.target.value)}
                placeholder="快照备注（如：完成朝阳段辅路核验）"
                className="flex-1 bg-panel border border-line rounded-md px-2.5 py-1.5"
              />
              <button
                onClick={async () => {
                  setBusy(true)
                  try {
                    setProject(await window.roadplan.createSnapshot(snapNote))
                    setSnapNote('')
                    pushToast('已创建 SHA-256 校验快照', 'success')
                  } finally {
                    setBusy(false)
                  }
                }}
                disabled={busy}
                className="ui-key px-3 py-1.5 rounded-md bg-panel hover:bg-hover text-ink font-medium"
              >
                创建快照
              </button>
            </div>
            <div className="space-y-1.5">
              {(project?.releases ?? []).map((r) => (
                <div
                  key={r.releaseId}
                  className="p-2.5 rounded-md bg-panel border border-line flex items-center justify-between gap-2"
                >
                  <div className="min-w-0">
                    <div className="font-medium text-ink [overflow-wrap:anywhere]">{r.note}</div>
                    <div className="text-[11px] text-muted tabular-nums">
                      {r.acceptedSegmentsCount} 段 · {(r.acceptedLengthM / 1000).toFixed(2)} km · SHA:{' '}
                      {r.fileSha256.slice(0, 12)}...
                    </div>
                  </div>
                  <button
                    onClick={async () => {
                      setBusy(true)
                      try {
                        setProject(await window.roadplan.rollbackSnapshot(r.releaseId))
                        pushToast('已校验 SHA-256 并回滚到该版本（已保留撤回锁）', 'success')
                      } catch (err) {
                        pushToast((err as Error).message, 'error')
                      } finally {
                        setBusy(false)
                      }
                    }}
                    disabled={busy}
                    className="ui-key px-2.5 py-1 rounded-md bg-panel hover:bg-hover hover:text-ink font-medium shrink-0"
                  >
                    回滚此版
                  </button>
                </div>
              ))}
            </div>
          </>
        )}

        {activeModal === 'local-routing' && (
          <div className="space-y-3">
            <RoutingPreference />
            <PassageSettings />
            <div className="space-y-1.5 rounded-md border border-line bg-panel p-3">
              <div data-testid="local-road-map-status" role="status"
                className="flex items-center gap-2 font-medium">
                <span aria-hidden="true" className={localRouting && localRouting.state !== 'ready' ? 'ui-dot is-warning' : 'ui-dot'} />
                {localRouting ? {
                  ready: localRouting.running ? '本地引擎正在运行' : '本地引擎就绪',
                  missing: '尚无本地瓦片',
                  invalid: '本地 BRouter 资源不完整',
                  unavailable: '内置 Java 运行时不可用'
                }[localRouting.state] : tileStatusError ? '无法读取本地状态' : '正在读取路网…'}
              </div>
              {localRouting?.segments && <div className="space-y-0.5">
                <p className="text-ink">内置 {localRouting.segments.bundled.length} 块</p>
                {localRouting.segments.bundled.length > 0 && <p className="break-words text-muted">
                  {localRouting.segments.bundled.join('、')}
                </p>}
                {!cache && <p className="text-ink">已缓存 {localRouting.segments.cached.length} 块</p>}
              </div>}
              <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener noreferrer"
                className="text-muted underline-offset-2 hover:underline">© OpenStreetMap contributors</a>
            </div>
            <form className="space-y-1.5 rounded-md border border-line bg-panel p-3" onSubmit={(event) => {
              event.preventDefault()
              void runRoutingAction(() => window.roadplan.setOnlineRoutingBackup(backupUrl.trim())).then((saved) => {
                if (saved) setBackupDraft(undefined)
              })
            }}>
              <label htmlFor="online-routing-backup" className="font-medium text-ink">备用 BRouter 地址</label>
              <div className="flex gap-2">
                <input id="online-routing-backup" type="url" value={backupUrl} disabled={routingBusy}
                  onChange={(event) => setBackupDraft(event.target.value)}
                  placeholder="https://routing.example.org/brouter" aria-describedby="online-routing-backup-help"
                  className="min-w-0 flex-1 rounded-md border border-line bg-workspace px-2 py-1.5" />
                <button type="submit" disabled={routingBusy || backupUrl.trim() === (localRouting?.onlineBackupUrl ?? '')}
                  className="ui-key shrink-0 rounded-md bg-panel px-2.5 py-1.5 text-ink hover:bg-hover disabled:opacity-50">
                  保存地址
                </button>
              </div>
              <p id="online-routing-backup-help" className="text-muted">支持社区 BRouter 服务，留空关闭备用服务。</p>
            </form>
            {localRouting?.online && <OnlineProbe key={localRouting.online.backupUrl ?? ''}
              online={localRouting.online} disabled={routingBusy} />}
            <RoutingLogs />
            {cache && <div className="space-y-2 rounded-md border border-line bg-panel p-3">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <p className="font-medium tabular-nums text-ink">非内置缓存 {formatCacheSize(cache.usageBytes)}</p>
                <label className="flex items-center gap-1.5 text-ink">
                  容量上限
                  <select value={cache.limitMiB} disabled={routingBusy}
                    onChange={(event) => {
                      const limit = Number(event.target.value) as RoutingCacheLimitMiB
                      void runRoutingAction(() => window.roadplan.setTileCacheLimit(limit))
                    }} className="rounded border border-line bg-workspace px-1.5 py-1">
                    <option value={512}>512 MiB</option>
                    <option value={1024}>1 GiB</option>
                    <option value={2048}>2 GiB</option>
                  </select>
                </label>
              </div>
              {cache.entries.length ? <ul className="max-h-36 divide-y divide-line overflow-y-auto">
                {cache.entries.map((entry) => <li key={entry.name} className="flex items-center justify-between gap-2 py-1.5">
                  <span className="min-w-0 break-words text-ink">{entry.name}</span>
                  <div className="flex shrink-0 items-center gap-2 text-muted">
                    <span className="tabular-nums">{formatCacheSize(entry.sizeBytes)}</span>
                    {entry.active ? <span>使用中</span> : <button type="button" disabled={routingBusy}
                      aria-label={`删除 ${entry.name}`} onClick={() => void runRoutingAction(() => window.roadplan.deleteCachedTile(entry.name))}
                      className="ui-icon-btn">
                      <Trash2 className="h-3.5 w-3.5" aria-hidden="true" />
                    </button>}
                  </div>
                </li>)}
              </ul> : <p className="text-muted">暂无已下载瓦片。</p>}
              <button type="button" disabled={routingBusy || !cache.entries.some((entry) => !entry.active)}
                onClick={() => void runRoutingAction(() => window.roadplan.clearCachedTiles())}
                className="ui-key rounded bg-panel px-2.5 py-1.5 text-ink hover:bg-hover disabled:opacity-50">
                清理非内置缓存
              </button>
            </div>}
            <p className="text-muted">使用本地路网规划时，将按需下载缺少的区域数据。</p>
            {downloading && <p role="status" className="text-ink">正在下载瓦片。可在规划侧栏查看进度或取消。</p>}
            {tileStatusError && localRouting && <p role="alert" className="text-ink"><span className="ui-dot is-danger mr-2" />无法更新路网状态，请重新打开算路与缓存。</p>}
            {retryLegs.length > 0 && (
              <button type="button" disabled={localRouting?.state === 'unavailable' || localRouting?.state === 'invalid'}
                data-testid="retry-local-coverage"
                className="ui-key flex items-center gap-1.5 rounded-md bg-panel px-3 py-1.5 text-ink hover:bg-hover disabled:opacity-50"
                onClick={retryCoverage}>
                <Download className="h-3.5 w-3.5" aria-hidden="true" />
                {coverageLegId ? '重试本段算路' : '重试未接通的分段'}
              </button>
            )}
          </div>
        )}

        {activeModal === 'audit' && lastAuditReport && (
          <div className="space-y-2 text-[11px]">
            <div className="p-2.5 rounded-md bg-panel border border-line text-ink">
              已严格按白名单导出脱敏足迹（仅含 2D 坐标与 kind / passes 属性）及完整校验报告。
            </div>
            <div className="space-y-1 bg-panel p-2.5 rounded-md border border-line tabular-nums">
              <div>正式线段：{lastAuditReport.acceptedSegmentsCount} 段</div>
              <div>核验里程：{(lastAuditReport.verifiedLengthM / 1000).toFixed(2)} km</div>
              <div>隐私裁切影响：{lastAuditReport.clippedSegmentsCount} 段</div>
              <div className="break-all text-muted">GeoJSON: {lastAuditReport.geojsonPath}</div>
              <div className="break-all text-muted">SHA-256: {lastAuditReport.geojsonSha256}</div>
              <div className="break-all text-muted">校验报告: {lastAuditReport.reportPath}</div>
            </div>
          </div>
        )}

        {phoneOpen && (() => {
          const pairedDevices = syncStatus?.devices ?? []
          const formatLastSeen = (ms: number) => {
            if (!ms) return '暂无连接记录'
            const d = new Date(ms)
            const pad = (n: number) => String(n).padStart(2, '0')
            return `${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
          }
          return (
          <div className="space-y-3 text-[12px]">
            {hasTransfer && <p role="alert" className="rounded-md border border-line bg-panel p-3 text-ink">路线将在换乘处分段。手机收齐骑行段后，可按顺序发送至码表。单个 .meridian 文件和临时分享不支持换乘。</p>}
            {transferMode === 'connect' && (
              <div className="space-y-3">
                {!firewallAllowed && (
                  <div role="status" className="flex items-center justify-between gap-2 rounded-md border border-line bg-panel px-3 py-2 text-ink">
                    <span>系统防火墙可能阻止手机连接</span>
                    <button type="button" disabled={firewallBusy} onClick={() => void handleFixFirewall()}
                      className="ui-key shrink-0 rounded bg-workspace px-2.5 py-1 text-[11px] font-medium text-ink hover:bg-hover disabled:opacity-45">
                      {firewallBusy ? '处理中…' : '允许连接'}
                    </button>
                  </div>
                )}

                {syncError && (
                  <div role="alert" className="rounded-md border border-line bg-panel p-2.5 text-ink">
                    {syncError}
                  </div>
                )}

                {pairedDevices.length === 0 ? (
                  <div className="flex flex-col items-center gap-2.5 rounded-lg border border-line bg-panel p-4">
                    {pairSession ? (
                      <img src={pairSession.qrDataUrl} alt="连接手机二维码" className="h-52 w-52 rounded bg-white p-1.5" />
                    ) : (
                      <div className="flex h-52 w-52 items-center justify-center rounded bg-workspace text-muted">
                        {syncError ? '暂时无法生成二维码' : '正在生成二维码…'}
                      </div>
                    )}
                    <p className="text-[12.5px] font-medium text-ink">使用 Meridian 手机版扫描二维码</p>
                    {pairSession && (
                      <div className="w-full space-y-2 pt-1">
                        <div className="text-center">
                          <button type="button" onClick={() => setShowManualLink((v) => !v)}
                            className="text-[11px] text-muted underline-offset-2 hover:text-ink hover:underline">
                            无法扫码？
                          </button>
                        </div>
                        {showManualLink && (
                          <div className="flex w-full items-center gap-1.5">
                            <input readOnly value={pairSession.pairingUri} aria-label="连接链接"
                              className="min-w-0 flex-1 rounded border border-line bg-workspace px-2 py-1 text-[10px] tabular-nums" />
                            <button type="button" className="ui-key shrink-0 rounded bg-workspace px-2.5 py-1 text-[11px] hover:bg-hover"
                              onClick={() => void navigator.clipboard.writeText(pairSession.pairingUri).then(() => pushToast('已复制连接链接', 'success')).catch(() => undefined)}>
                              复制连接链接
                            </button>
                          </div>
                        )}
                      </div>
                    )}
                  </div>
                ) : (
                  <div className="space-y-2.5">
                    {sendEntry && !delivery && <p className="text-muted">{pairedDevices.length === 1
                      ? '连接后将自动发送当前路线' : '请选择接收路线的手机'}</p>}
                    {pairedDevices.map((dev) => (
                      <div key={dev.deviceId} className="space-y-2.5 rounded-lg border border-line bg-panel p-3">
                        <div className="flex items-center justify-between gap-2">
                          <div className="flex min-w-0 items-center gap-2">
                            <span className={`ui-dot shrink-0 ${dev.connected ? 'is-ok' : ''}`} />
                            <span className="truncate font-medium text-ink" title={phoneLabel(dev.name)}>
                              {dev.connected ? '已连接 ' : '未连接 '}{phoneLabel(dev.name)}
                            </span>
                          </div>
                          <span className="shrink-0 text-[11px] text-muted tabular-nums">
                            {formatLastSeen(dev.lastSeenMs)}
                          </span>
                        </div>
                        <div className="flex flex-wrap items-center gap-2">
                          {delivery?.deviceId === dev.deviceId && <p role="status" className="w-full break-all text-ink">
                            {deliveryStatus(delivery.phase, dev.name)}
                          </p>}
                          <button type="button" disabled={!dev.connected || syncBusy || routingActive || legs.length === 0 ||
                            delivery?.phase === 'sending' || delivery?.phase === 'waiting'}
                            onClick={() => void pushHandoff(dev.deviceId)}
                            className={`${dev.connected ? 'ui-primary' : 'ui-key bg-workspace text-muted hover:bg-hover'} rounded-md px-3 py-1.5 text-[12px] font-medium disabled:opacity-45`}>
                            {!dev.connected ? '等待连接' : delivery?.deviceId === dev.deviceId && (delivery.phase === 'failed' || delivery.phase === 'unconfirmed') ? '重新发送' : '发送路线'}
                          </button>
                          <button type="button" disabled={syncBusy}
                            onClick={() => void startPairing()}
                            className="ui-key rounded-md bg-workspace px-3 py-1.5 text-[12px] text-ink hover:bg-hover disabled:opacity-45">
                            连接其他手机
                          </button>
                          <button type="button"
                            className="ml-auto text-[11.5px] text-muted hover:text-ink"
                            onClick={() => void window.roadplan.unpairSyncDevice(dev.deviceId).then(() => refreshSyncStatus(false))}>
                            解除连接
                          </button>
                        </div>
                      </div>
                    ))}

                    {showAddDeviceQr && pairSession && (
                      <div className="flex flex-col items-center gap-2 rounded-lg border border-line bg-panel p-3">
                        <img src={pairSession.qrDataUrl} alt="连接新手机二维码" className="h-44 w-44 rounded bg-white p-1" />
                        <p className="text-[11.5px] text-muted">使用另一部手机扫描二维码</p>
                        <button type="button" onClick={() => setShowManualLink((v) => !v)}
                          className="text-[11px] text-muted underline-offset-2 hover:text-ink hover:underline">
                          无法扫码？
                        </button>
                        {showManualLink && (
                          <div className="flex w-full items-center gap-1.5">
                            <input readOnly value={pairSession.pairingUri} aria-label="连接链接"
                              className="min-w-0 flex-1 rounded border border-line bg-workspace px-2 py-1 text-[10px] tabular-nums" />
                            <button type="button" className="ui-key shrink-0 rounded bg-workspace px-2.5 py-1 text-[11px] hover:bg-hover"
                              onClick={() => void navigator.clipboard.writeText(pairSession.pairingUri).then(() => pushToast('已复制连接链接', 'success')).catch(() => undefined)}>
                              复制连接链接
                            </button>
                          </div>
                        )}
                      </div>
                    )}
                  </div>
                )}

                <div className="flex justify-center pt-1">
                  <button type="button" disabled={hasTransfer} onClick={() => setTransferMode('share')}
                    className="text-[11.5px] text-muted underline-offset-2 hover:text-ink hover:underline disabled:opacity-45">
                    分享路线
                  </button>
                </div>
              </div>
            )}

            {transferMode === 'share' && (
              <>
                {hasTransfer ? null : legs.length === 0 ? (
                  <p className="rounded-md border border-line bg-panel p-3 text-muted">请先规划一条路线后再分享给其他人。</p>
                ) : (
                  <>
                    {lanError && (
                      <div role="alert" className="rounded-md border border-line bg-panel p-3 text-ink">
                        暂时无法生成分享二维码，请稍后重试
                      </div>
                    )}
                    {!lanInfo && !lanError && <p className="text-muted">正在生成临时分享二维码…</p>}
                    {lanInfo && (
                      <>
                        <div className="flex flex-col items-center gap-2 rounded-lg border border-line bg-panel p-3">
                          <img src={lanInfo.qrDataUrl} alt="临时分享二维码" className="h-52 w-52 rounded bg-white p-1" />
                          <div className="text-center font-medium text-ink">
                            {lanInfo.summary.name} · {(lanInfo.summary.distanceM / 1000).toFixed(2)} km · {lanInfo.summary.legCount} 段
                            {lanInfo.summary.isMixedStrategy ? ' · 混合策略' : ''}
                          </div>
                          <div className="text-center text-[11px] text-muted">{lanInfo.boundsText}</div>
                          <div className="flex w-full items-center gap-1.5">
                            <input readOnly value={lanInfo.url} aria-label="临时分享链接"
                              className="min-w-0 flex-1 rounded border border-line bg-workspace px-2 py-1 text-[11px] tabular-nums" />
                            <button type="button" className="ui-key shrink-0 rounded bg-workspace px-2.5 py-1 text-[11px] hover:bg-hover"
                              onClick={() => void navigator.clipboard.writeText(lanInfo.url).then(() => pushToast('已复制分享链接', 'success')).catch(() => undefined)}>
                              复制
                            </button>
                          </div>
                        </div>
                        {lanInfo.interfaces.length > 1 && (
                          <label className="flex items-center gap-2 text-[11px] text-muted">
                            <span>网络选择：</span>
                            <select value={lanAddr ?? lanInfo.address}
                              onChange={(e) => void startLan(e.target.value)}
                              className="flex-1 rounded border border-line bg-panel px-2 py-1 text-ink">
                              {lanInfo.interfaces.map((nic) => (
                                <option key={nic.address} value={nic.address}>
                                  {nic.name} ({nic.address}){nic.virtual ? ' · 虚拟' : ''}
                                </option>
                              ))}
                            </select>
                          </label>
                        )}
                        <div className="flex items-center justify-between text-[11px] text-muted">
                          <span>{lanRemainSec > 0 ? `一次性链接，${lanRemainSec} 秒后自动关闭` : '链接已过期，请重新生成'}</span>
                          <button type="button" className="ui-key rounded bg-panel px-2.5 py-1 text-ink hover:bg-hover"
                            onClick={() => void startLan(lanAddr)}>
                            刷新
                          </button>
                        </div>
                        <p className="text-[11px] text-muted">
                          使用手机扫码接收路线。可在同一页面上传修改后的文件。分享内容不含隐私区和密钥。
                        </p>
                      </>
                    )}
                  </>
                )}
                <div className="flex justify-center pt-1">
                  <button type="button" onClick={() => setTransferMode('connect')}
                    className="text-[11.5px] text-muted underline-offset-2 hover:text-ink hover:underline">
                    返回连接手机
                  </button>
                </div>
              </>
            )}
          </div>
          )
        })()}

        {activeModal === 'incoming-book' && incomingBook && (() => {
          const currentDistM = legs.reduce((sum, l) => sum + l.distanceM, 0)
          const currentWpCount = useAppStore.getState().waypoints.length
          const isBranchConflict = Boolean(
            bookOrigin &&
            bookOrigin.documentId === incomingBook.book.origin.documentId &&
            bookOrigin.manifestHash !== incomingBook.book.origin.parentManifestSha256 &&
            bookOrigin.manifestHash !== incomingBook.book.origin.manifestHash
          )
          const deviceLabel = incomingBook.book.origin.sourceDevice === 'android'
            ? '来自手机'
            : incomingBook.book.origin.sourceDevice === 'desktop'
              ? '来自电脑'
              : '来源未知'
          const canSyncStrategies = legs.length > 0 &&
            legs.length === incomingBook.book.legs.length &&
            incomingBook.book.legs.some((l, i) => l.mode !== legs[i].mode)
          const modeName = (m: string) => m === 'cycle-low-climb' ? '最小爬坡' : m === 'cycle-shortest' ? '最近距离' : '大路优先'
          return (
          <div className="space-y-3 text-[12px]">
            <div className="rounded-lg border border-line bg-panel p-3 space-y-1">
              <div className="flex items-center justify-between gap-2">
                <div className="font-semibold text-sm text-ink">{incomingBook.book.name}</div>
                <span className="shrink-0 rounded bg-workspace px-2 py-0.5 text-[10px] text-muted tabular-nums">
                  {deviceLabel} · r{incomingBook.book.origin.revision}
                </span>
              </div>
              <div className="text-muted tabular-nums">
                通道：{incomingBook.source === 'lan' ? '局域网扫码' : '本地文件'} ·{' '}
                {(incomingBook.book.summary.distanceM / 1000).toFixed(2)} km ·{' '}
                {incomingBook.book.summary.waypointCount} 个路点 · {incomingBook.book.summary.legCount} 段
              </div>
              <div className="text-[11px] text-muted">
                策略：{incomingBook.book.summary.isMixedStrategy
                  ? incomingBook.book.summary.legModes.map((m, idx) => `第${idx + 1}段${modeName(m)}`).join(' / ')
                  : modeName(incomingBook.book.summary.legModes[0])}
              </div>
              <div className="text-[11px] text-muted">{incomingBook.book.boundsText}</div>
              <div className="text-[11px] text-muted tabular-nums">
                改道点 {incomingBook.book.summary.bendCount} · 备选 {incomingBook.book.summary.alternativeCount}
                {incomingBook.book.summary.hasMissingElevation ? ' · 含缺测高程' : ''}
              </div>
            </div>
            {incomingBook.book.readOnly && (
              <div role="alert" className="rounded-md border border-line bg-panel p-2.5 text-[11px] text-ink">
                仅供查看：{incomingBook.book.readOnly}
              </div>
            )}
            {isBranchConflict && (
              <div role="alert" className="rounded-md border border-line bg-panel p-2.5 text-[11px] text-ink space-y-1">
                <div className="font-medium">同一路线存在不同的修改版本</div>
                <div className="text-muted tabular-nums">
                  里程变化：{((incomingBook.book.summary.distanceM - currentDistM) / 1000 >= 0 ? '+' : '')}
                  {((incomingBook.book.summary.distanceM - currentDistM) / 1000).toFixed(2)} km ·{' '}
                  路点：{currentWpCount} → {incomingBook.book.summary.waypointCount}
                </div>
                {canSyncStrategies && (
                  <div className="text-muted">
                    策略差异：{incomingBook.book.legs.flatMap((l, i) =>
                      l.mode !== legs[i].mode ? [`第${i + 1}段 ${modeName(legs[i].mode)}→${modeName(l.mode)}`] : []
                    ).join('，')}
                  </div>
                )}
              </div>
            )}
            {bookReadOnly && <p className="text-[11px] text-muted">当前路线处于只读模式：{bookReadOnly}</p>}
            {hasTransfer ? (
              <p role="alert" className="text-[11px] text-ink">当前规划含换乘，无法自动保存为路线副本。打开后可立即撤销以恢复原规划。如需保留当前规划，请选择「仅存为副本」。</p>
            ) : (
              <p className="text-[11px] text-muted">打开路线时无需重新规划或联网。可撤销以恢复原规划，支持的路线将自动保存本机副本。</p>
            )}
            <div className="flex flex-wrap justify-end gap-2">
              <button type="button" className="ui-key rounded-md bg-panel px-3 py-1.5 text-ink hover:bg-hover" onClick={closeModal}>
                取消
              </button>
              {canSyncStrategies && (
                <button type="button" className="ui-key rounded-md bg-panel px-3 py-1.5 text-ink hover:bg-hover"
                  onClick={() => void applyIncomingStrategiesOnly()}>
                  仅同步分段策略
                </button>
              )}
              <button type="button" className="ui-key rounded-md bg-panel px-3 py-1.5 text-ink hover:bg-hover"
                onClick={() => void saveIncomingAsCopy()}>
                仅存为副本
              </button>
              <button type="button" className="ui-key ui-primary rounded-md px-3 py-1.5 font-medium" onClick={acceptIncomingBook}>
                {isBranchConflict ? '采用传入版本' : '打开路线'}
              </button>
            </div>
          </div>
          )
        })()}

        {activeModal === 'book-copies' && (
          <div className="space-y-2.5 text-[12px]">
            <div className="flex items-center justify-between gap-2">
              <p className="text-[11px] text-muted">管理本机与手机同步的路线，最多保留 30 份。</p>
              <button
                type="button"
                className="ui-key shrink-0 rounded-md bg-panel px-2.5 py-1.5 text-[11.5px] font-medium text-ink hover:bg-hover"
                onClick={() => {
                  void window.roadplan.openMeridianBookDialog().then((res) => {
                    if (res) setIncomingBook({ source: 'file', book: res.book, filePath: res.filePath })
                  }).catch((err) => pushToast(`打开路线失败: ${(err as Error).message}`, 'error'))
                }}
              >
                打开文件
              </button>
            </div>
            {copiesLoading && <p className="text-muted">正在加载副本…</p>}
            {!copiesLoading && bookCopies.length === 0 && (
              <p className="rounded-md border border-line bg-panel p-3 text-muted">暂无已保存的本机路线副本。</p>
            )}
            {!copiesLoading && bookCopies.length > 0 && (
              <ul className="space-y-1.5">
                {bookCopies.map((item) => {
                  const src = item.sourceDevice === 'android' ? '来自手机' : item.sourceDevice === 'desktop' ? '来自电脑' : '来源未知'
                  return (
                    <li key={item.id} className="flex items-center gap-2 rounded-md border border-line bg-panel p-2.5">
                      <div className="min-w-0 flex-1">
                        <div className="flex items-center gap-1.5">
                          <span className="truncate font-medium text-ink">{item.name}</span>
                          <span className="shrink-0 rounded bg-workspace px-1.5 py-0.5 text-[10px] text-muted tabular-nums">
                            {src} · r{item.revision}
                          </span>
                        </div>
                        <div className="text-[11px] text-muted tabular-nums">
                          {(item.distanceM / 1000).toFixed(2)} km · {item.waypointCount} 点 · {item.legCount} 段 ·{' '}
                          {new Date(item.savedAt).toLocaleString('zh-CN')}
                        </div>
                      </div>
                      <button type="button" className="ui-key shrink-0 rounded bg-workspace px-2.5 py-1 text-[11px] text-ink hover:bg-hover"
                        onClick={() => {
                          void window.roadplan.openBookCopy(item.id).then((book) => {
                            setIncomingBook({ source: 'file', book })
                          }).catch((err) => pushToast(`打开副本失败: ${(err as Error).message}`, 'error'))
                        }}>
                        打开
                      </button>
                      <button type="button" aria-label="删除副本" className="ui-icon-btn shrink-0"
                        onClick={() => {
                          void window.roadplan.deleteBookCopy(item.id).then(() => {
                            setBookCopies((prev) => prev.filter((c) => c.id !== item.id))
                          }).catch((err) => pushToast(`删除副本失败: ${(err as Error).message}`, 'error'))
                        }}>
                        <Trash2 className="h-3.5 w-3.5" aria-hidden="true" />
                      </button>
                    </li>
                  )
                })}
              </ul>
            )}
          </div>
        )}
      </div>
    </dialog>
  )
}

function formatCacheSize(bytes: number): string {
  const mib = bytes / (1024 * 1024)
  return mib >= 1024 ? `${(mib / 1024).toFixed(2)} GiB` : `${mib.toFixed(mib > 0 && mib < 1 ? 2 : 1)} MiB`
}
