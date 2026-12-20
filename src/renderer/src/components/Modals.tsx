/**
 * @file src/renderer/src/components/Modals.tsx
 * @description 全局模态弹窗集合：隐私禁区（圆形/多边形）管理、版本快照与回滚、
 * 本地 BRouter 瓦片状态，以及脱敏审计交付报告弹窗。
 */
import React, { useEffect, useState } from 'react'
import { CheckCircle2, Cpu, Download, History, Shield, Trash2, X } from 'lucide-react'
import { canPrepareRoutingCoverage } from '@shared/route-choices'
import type { LocalRoutingStatus, PrivacyZone, RoutingCacheLimitMiB } from '@shared/types'
import { OnlineProbe, PassageSettings, RoutingLogs, RoutingPreference } from './RoutingDetails'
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
    if (activeModal !== 'phone-transfer') {
      if (lanInfo) {
        setLanInfo(null)
        void window.roadplan.stopLanTransfer().catch(() => undefined)
      }
      setLanError(null)
      return
    }
    void startLan(lanAddr)
    return () => {
      void window.roadplan.stopLanTransfer().catch(() => undefined)
    }
  }, [activeModal])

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
          {activeModal === 'phone-transfer' && (
            <>
              <Download className="w-4 h-4 text-ink" /> 手机扫码互传 (.meridian)
            </>
          )}
          {activeModal === 'incoming-book' && (
            <>
              <Download className="w-4 h-4 text-ink" /> 确认打开路书 (.meridian)
            </>
          )}
          {activeModal === 'book-copies' && (
            <>
              <History className="w-4 h-4 text-ink" /> 本机路书副本 (.meridian)
            </>
          )}
        </h2>
        <button type="button" aria-label="关闭弹窗" onClick={closeModal} className="ui-icon-btn">
          <X className="w-4 h-4" />
        </button>
      </div>

      <div className="p-4 max-h-[74vh] overflow-y-auto overscroll-contain space-y-3">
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
                一键清理非内置缓存
              </button>
            </div>}
            <p className="text-muted">切换到本地算路时，缺少的 5° × 5° 路网瓦片会按需下载。</p>
            {downloading && <p role="status" className="text-ink">正在下载瓦片。可在规划侧栏查看进度或取消。</p>}
            {tileStatusError && localRouting && <p role="alert" className="text-ink"><span className="ui-dot is-danger mr-2" />未能刷新瓦片状态，请重新打开算路与缓存。</p>}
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

        {activeModal === 'phone-transfer' && (
          <div className="space-y-3 text-[12px]">
            {lanError && (
              <div role="alert" className="rounded-md border border-line bg-panel p-3 text-ink">
                无法启动局域网传输：{lanError}
              </div>
            )}
            {!lanInfo && !lanError && <p className="text-muted">正在生成二维码与临时链接…</p>}
            {lanInfo && (
              <>
                <div className="flex flex-col items-center gap-2 rounded-lg border border-line bg-panel p-3">
                  <img src={lanInfo.qrDataUrl} alt="手机扫码传输二维码" className="h-52 w-52 rounded bg-white p-1" />
                  <div className="text-center font-medium text-ink">
                    {lanInfo.summary.name} · {(lanInfo.summary.distanceM / 1000).toFixed(2)} km · {lanInfo.summary.legCount} 段
                    {lanInfo.summary.isMixedStrategy ? ' · 混合策略' : ''}
                  </div>
                  <div className="text-center text-[11px] text-muted">{lanInfo.boundsText}</div>
                  <div className="flex w-full items-center gap-1.5">
                    <input readOnly value={lanInfo.url} aria-label="局域网传输链接"
                      className="min-w-0 flex-1 rounded border border-line bg-workspace px-2 py-1 text-[11px] tabular-nums" />
                    <button type="button" className="ui-key shrink-0 rounded bg-workspace px-2.5 py-1 text-[11px] hover:bg-hover"
                      onClick={() => void navigator.clipboard.writeText(lanInfo.url).then(() => pushToast('已复制局域网链接', 'success')).catch(() => undefined)}>
                      复制
                    </button>
                  </div>
                </div>
                {lanInfo.interfaces.length > 1 && (
                  <label className="flex items-center gap-2 text-[11px] text-muted">
                    <span>局域网网卡：</span>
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
                  <span>{lanRemainSec > 0 ? `一次性链接，${lanRemainSec} 秒后自动关闭` : '链接已过期，请重新打开'}</span>
                  <button type="button" className="ui-key rounded bg-panel px-2.5 py-1 text-ink hover:bg-hover"
                    onClick={() => void startLan(lanAddr)}>
                    刷新令牌
                  </button>
                </div>
                <p className="text-[11px] text-muted">
                  用手机相机扫码下载 .meridian 并在 Meridian 打开；编辑导出后，可在同一页面选择文件传回电脑。文件包含真实路线坐标，不含高德 Key 或隐私区配置。
                </p>
              </>
            )}
          </div>
        )}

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
                <div className="font-medium">检测到同一份路书的并行修订分支</div>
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
            <p className="text-[11px] text-muted">打开路书不会触发重算或外部网络请求，原规划将自动存为本机副本并留入撤销栈。</p>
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
                {isBranchConflict ? '采用传入版本' : '打开路书'}
              </button>
            </div>
          </div>
          )
        })()}

        {activeModal === 'book-copies' && (
          <div className="space-y-2.5 text-[12px]">
            <p className="text-[11px] text-muted">打开外来路书或保留并行分支时，完整 `.meridian` 副本会自动保存于此（最多保留 30 份）。</p>
            {copiesLoading && <p className="text-muted">正在加载副本…</p>}
            {!copiesLoading && bookCopies.length === 0 && (
              <p className="rounded-md border border-line bg-panel p-3 text-muted">暂无已保存的本机路书副本。</p>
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
