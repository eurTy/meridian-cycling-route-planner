import { useEffect, useMemo } from 'react'
import { Check, ChevronRight, Compass, FileDown, FileText, HardDrive, Map, Monitor, Scan, Smartphone, TriangleAlert } from 'lucide-react'
import { BASEMAPS } from '@shared/opacity'
import { canPrepareRoutingCoverage } from '@shared/route-choices'
import { measureCompletedRoutes } from '@shared/route-measurements'
import { useAppStore } from '../store/useAppStore'
import { ridingGrid } from './workspace-layout'
import { showFullPlan } from './map-viewport'

export function FitRouteButton() {
  const hasPoints = useAppStore(s => s.waypoints.length > 0)
  if (!hasPoints) return null
  return <button type="button" className="ui-tool fit-plan" aria-label="查看全线" title="将整条路线放入可见区域"
    data-testid="fit-plan" onClick={() => {
      const map = (window as Window & { __roadplanMap?: import('maplibre-gl').Map }).__roadplanMap
      const s = useAppStore.getState()
      if (map) showFullPlan(map, s.getActiveBasemap().crs, s.waypoints, s.legs)
    }}>
    <Scan size={15} aria-hidden="true" /><span>全线</span>
  </button>
}

/** Preserve the full route editor off canvas, and expose just enough to bring it back. */
export function MapSummary() {
  const planning = useAppStore(s => s.mode === 'planner')
  const count = useAppStore(s => s.waypoints.length)
  const legs = useAppStore(s => s.legs)
  const active = useAppStore(s => s.routeName)
  const { distanceM, legs: measured } = measureCompletedRoutes(legs)
  const distance = (distanceM / 1000).toFixed(2) + ' km'
  const missing = measured.filter(leg => !leg.complete).length
  const details = !planning ? '历史足迹' : !count ? '双击地图设起点' :
    missing ? (distanceM ? '已算 ' + distance + ' · ' : '') + missing + ' 段待确认' :
    count + ' 个路点' + (distanceM > 0 ? ' · ' + distance : '')
  return <>
    <span className="map-emblem"><Compass size={19} aria-hidden="true" /></span>
    <span className="min-w-0">
      <strong className="block truncate">{planning && count && active.trim() ? active : 'Meridian'}</strong>
      <small className="truncate">{details}</small>
    </span>
  </>
}

export function ExpeditionStatus() {
  const status = useAppStore(s => s.localRoutingStatus)
  const busy = useAppStore(s => s.isRouting || s.activeModal === 'local-routing')
  // A leg can fetch tiles after startup. Recheck the local file list once
  // routing stops, never on each progress tick or map movement.
  useEffect(() => {
    if (busy) return
    let current = true
    void window.roadplan.getLocalRoutingStatus().then(next => {
      const s = useAppStore.getState()
      if (current && (s.localRoutingStatus?.revision !== next.revision || s.localRoutingStatus?.state !== next.state)) {
        s.setLocalRoutingStatus(next)
      }
    }).catch(() => undefined)
    return () => { current = false }
  }, [busy])
  const priority = useAppStore(s => s.routingPriority)
  const basemap = useAppStore(s => s.basemapId)
  const legs = useAppStore(s => s.legs)
  const missing = legs.find(canPrepareRoutingCoverage)
  const grid = useMemo(() => ridingGrid(legs), [legs])
  const open = useAppStore(s => s.setActiveModal)
  const label = status ? {
    ready: '本地引擎就绪', missing: '本机缺少路网', unavailable: '本地引擎不可用', invalid: '引擎资源不完整'
  }[status.state] : '本地状态待确认'
  const { segments, cache } = status ?? {}
  const cacheCount = cache?.entries.length ?? segments?.cached.length
  const files = segments && new Set([...segments.bundled, ...segments.cached])
  const absent = files && grid.names.filter(file => !files.has(file))
  const needsReview = missing || (status && status.state !== 'ready') || !!absent?.length
  const alert = missing ? '需要检查沿线路网' :
    status?.state === 'ready' && absent?.length ? '沿线缺 ' + absent.length + ' 块路网' : ''
  const check = !grid.names.length ? grid.partial ? '暂无可核对的骑行段' : '规划后核对沿线区块' :
    absent ? '本机已有 ' + (grid.names.length - absent.length) + ' / ' + grid.names.length + ' 块' : '文件状态待确认'
  return <button type="button" data-testid="expedition-status" className="expedition-status"
    onClick={() => open('local-routing', missing?.id)} title={[
      '查看本机路网、缓存与通行偏好。仅核对沿线区块文件，底图另行加载。',
      absent?.length ? '本机未找到 ' + absent.join('、') : ''
    ].filter(Boolean).join('\n')}>
    <span className="expedition-head">
      {needsReview ? <TriangleAlert size={17} /> : <HardDrive size={17} />}
      <strong>{alert || label}</strong>
      <span className="expedition-info">
        <span>{alert ? label : { smart: '智能优先', local: '本地优先', online: '在线优先' }[priority]}</span>
        {segments && <span>内置 {segments.bundled.length} 块</span>}
        {cacheCount !== undefined && <span>缓存 {cacheCount} 块</span>}
      </span>
    </span>
    <span className="expedition-files">
      <span>{grid.partial ? '已算段路网' : '沿线路网'} · {check}</span>
      {!!grid.names.length && <span className="grid-files">
        {grid.names.slice(0, 3).map(file =>
          <span key={file} data-missing={files && !files.has(file)}>
            {files?.has(file) && <Check size={12} aria-label="已有" />}
            {files && !files.has(file) && <span className="sr-only">未找到</span>}
            {file.replace('.rd5', '')}
          </span>)}
        {grid.names.length > 3 && <span>+{grid.names.length - 3}</span>}
      </span>}
    </span>
    <span className="expedition-map">
      <span><Map size={14} aria-hidden="true" />{basemap === 'custom' ? '自定义底图' : '在线底图'}</span>
      <span className="truncate">{BASEMAPS[basemap].name.split(' (')[0]}</span>
    </span>
    <span className="expedition-action">管理缓存<ChevronRight size={14} /></span>
  </button>
}

/** Both entry points use the same export operation and version history. */
export async function exportCurrentBook() {
  const s = useAppStore.getState()
  try {
    const res = await window.roadplan.exportMeridianBookDialog(s.buildMeridianBookInput(), s.bookOrigin)
    if (!res) return
    s.setBookOrigin(res.origin)
    s.pushToast(`已导出 .meridian 路线（r${res.origin.revision}）`, 'success')
  } catch (err) { s.pushToast(`导出路线失败: ${(err as Error).message}`, 'error') }
}

export function RelayDetails() {
  const name = useAppStore(s => s.routeName)
  const origin = useAppStore(s => s.bookOrigin)
  const count = useAppStore(s => s.legs.length)
  const cues = useAppStore(s => s.cuePoints.length)
  const device = origin?.sourceDevice
  const Icon = device === 'android' ? Smartphone : device === 'desktop' ? Monitor : FileText
  const source = device === 'android' ? '来自手机' : device === 'desktop' ? '来自电脑' : '路线文件'
  return <div className="relay-summary">
    <Icon size={24} aria-hidden="true" />
    <div className="min-w-0">
      <strong className="block truncate" title={name}>{name.trim() || '未命名路线'}</strong>
      <span className="block truncate">{origin ? source + ' · 修订 r' + origin.revision : '当前规划'} · {count} 段{cues > 0 && ' · ' + cues + ' 个提示'}</span>
    </div>
  </div>
}

export function RelayDock() {
  const hasLegs = useAppStore(s => s.legs.length > 0)
  const open = useAppStore(s => s.setActiveModal)
  return <section className="relay-dock" data-map-toolbar="" aria-label="跨设备发送路线" data-testid="relay-dock">
    <RelayDetails />
    <button type="button" className="ui-key" disabled={!hasLegs} title="保存可在手机和电脑继续编辑的 .meridian 路线文件"
      onClick={() => void exportCurrentBook()}>
      <FileDown size={16} aria-hidden="true" />导出路线
    </button>
    {hasLegs && <button type="button" className="phone-send ui-primary" onClick={() => open('phone-send')}>发送至手机</button>}
    <button type="button" className="ui-key" onClick={() => open('phone-transfer')}>
      <Smartphone size={17} aria-hidden="true" />连接手机
    </button>
  </section>
}
