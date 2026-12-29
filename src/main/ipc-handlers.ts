/**
 * @file src/main/ipc-handlers.ts
 * @description 主进程 IPC 通道集中注册中心。
 * 桥接渲染进程调用与本地能力，涵盖：
 * - GeoPackage 足迹台账的打开、新建、保存与快照回滚
 * - FIT / GPX / TCX / ZIP 轨迹批量导入与待核草线生成
 * - 本地 BRouter 算路、瓦片下载进度、Overpass 辅路检索与多源地名搜索
 * - 路书导出（FIT / GPX / GeoJSON）与隐私裁切脱敏交付包导出
 */
import crypto from 'crypto'
import path from 'path'
import { stravaController } from './strava/controller'
import { app, BrowserWindow, dialog, ipcMain, shell } from 'electron'
import { computeGeodesicLengthMeters, navigationExportIssue } from '../shared/geo'
import { transferSections } from '../shared/transfer-sections'
import { IPC } from '../shared/ipc'
import { resolveAmapKey } from './routing/amap-key'
import { createStartupLocation } from './routing/startup-location'
import type {
  BRouterStatus,
  Coord,
  FootprintSegment,
  LocalRoutingStatus,
  NogoPoint,
  PassagePreferences,
  ParsedTrack,
  PrivacyZone,
  PreviewLegRequest,
  RouteComputeOptions,
  RouteProgressStage,
  RoutePlan,
  RoutingMode,
  SegmentKind
} from '../shared/types'
import { GeoPackageStore } from './db/geopackage'
import { exportSanitizedFootprints } from './io/footprint-exporter'
import { exportRouteToFile } from './io/route-exporter'
import { exportMeridianBookDialog, openMeridianBookDialog } from './io/meridian-exchange'
import { readMeridianBook, writeMeridianBook } from './io/meridian-book'
import { BookCopiesStore } from './io/book-copies'
import { getLanTransferManager } from './io/lan-transfer'
import { checkSyncFirewallStatus, createGeoPackageRideSyncProvider, fixSyncFirewall, getDeviceSyncManager } from './io/device-sync'
import type { LanTransferStartRequest, MeridianBookInput, MeridianProvenance } from '../shared/meridian-book'
import { ingestTracksIntoStore, parseTrackFileEntries } from './io/track-importer'
import type { BRouterService } from './routing/brouter-service'
import { generateDraftCandidates } from './routing/draft-generator'
import { searchPlaces } from './routing/geocoder-service'
import { ReverseGeocoder } from './routing/reverse-geocoder'
import { fetchParallelRoadCandidates } from './routing/overpass-service'

let stravaHeatmapWin: BrowserWindow | null = null

function localRoutingStatus(status: BRouterStatus): LocalRoutingStatus {
  const bundled = [...new Set(status.bundledSegments)].sort()
  const cached = [...new Set(status.installedSegments)].filter((segment) => !bundled.includes(segment)).sort()
  const state = !status.javaAvailable ? 'unavailable' : !status.jarInstalled ? 'invalid' :
    bundled.length || cached.length ? 'ready' : 'missing'
  const onlineBackupUrl = status.online?.backupUrl
  return {
    state,
    running: status.localRunning,
    segments: { bundled, cached },
    cache: status.cache,
    onlineBackupUrl,
    online: status.online,
    revision: JSON.stringify([bundled, cached, onlineBackupUrl])
  }
}

export function closeCompanionWindows(): void {
  if (stravaHeatmapWin && !stravaHeatmapWin.isDestroyed()) {
    stravaHeatmapWin.close()
    stravaHeatmapWin = null
  }
}

export function registerIpcHandlers(store: GeoPackageStore, routing: BRouterService, hiddenFixture = false): void {
  const getDefaultGpkgPath = () => path.join(app.getPath('userData'), 'workspace', 'footprints.gpkg')
  const cancelRouting = () => {
    geocoder.reset()
    routing.cancelPreview()
    routing.cancelRoute()
  }
  const routingPrivacyZones = (): PrivacyZone[] | null => {
    try {
      return store.listPrivacyZones().filter((zone) => zone.enabled)
    } catch {
      // Suppress provider requests until the privacy configuration can be read.
      return null
    }
  }

  const geocoder = new ReverseGeocoder(path.join(app.getPath('userData'), 'waypoint-places-v1.json'), routingPrivacyZones)
  const locate = createStartupLocation(() => !hiddenFixture && !app.commandLine.hasSwitch('no-geoip') &&
    store.getFilePath() === getDefaultGpkgPath() &&
    routingPrivacyZones()?.length === 0)
  ipcMain.handle(IPC.STARTUP_LOCATION, locate)
  ipcMain.on(IPC.ROUTING_RECONNECTED, ({ sender }) => {
    void routing.probeAfterReconnect(routingPrivacyZones()).then(() => {
      if (!sender.isDestroyed()) sender.send(IPC.ROUTING_STARTUP_CHECKED)
    }).catch(() => undefined)
  })
  let startupScheduled = false
  ipcMain.handle(IPC.PROJECT_OPEN_DEFAULT, async (event) => {
    await store.openOrCreate(getDefaultGpkgPath())
    if (!hiddenFixture) void strava.background('resume')
    if (!startupScheduled) {
      startupScheduled = true
      setImmediate(() => {
        void routing.probeOnStartup(routingPrivacyZones()).then(() => {
          if (!event.sender.isDestroyed()) event.sender.send(IPC.ROUTING_STARTUP_CHECKED)
        }).catch(() => undefined)
      })
    }
    return store.getStatePayload()
  })

  ipcMain.handle(IPC.PROJECT_OPEN_DIALOG, async () => {
    const res = await dialog.showOpenDialog({
      title: '打开 GeoPackage 足迹主档',
      filters: [{ name: 'GeoPackage (*.gpkg)', extensions: ['gpkg'] }],
      properties: ['openFile']
    })
    if (res.canceled || res.filePaths.length === 0) return null
    cancelRouting()
    await store.openOrCreate(res.filePaths[0])
    if (!hiddenFixture) void strava.background('resume')
    return store.getStatePayload()
  })

  ipcMain.handle(IPC.PROJECT_CREATE_DIALOG, async () => {
    const res = await dialog.showSaveDialog({
      title: '新建足迹主档',
      defaultPath: 'footprints.gpkg',
      filters: [{ name: 'GeoPackage (*.gpkg)', extensions: ['gpkg'] }]
    })
    if (res.canceled || !res.filePath) return null
    cancelRouting()
    await store.openOrCreate(res.filePath)
    return store.getStatePayload()
  })

  ipcMain.handle(IPC.PROJECT_SAVE, async () => {
    const fileSha256 = await store.save()
    return { fileSha256 }
  })

  ipcMain.handle(IPC.TRACK_IMPORT_DIALOG, async () => {
    const res = await dialog.showOpenDialog({
      title: '导入原始运动轨迹 (FIT / GPX / TCX / ZIP)',
      filters: [
        { name: '轨迹与归档文件', extensions: ['fit', 'gpx', 'tcx', 'zip'] },
        { name: 'All Files', extensions: ['*'] }
      ],
      properties: ['openFile', 'multiSelections']
    })
    if (res.canceled || res.filePaths.length === 0) return null

    const { parsedTracks, errors } = await parseTrackFileEntries(res.filePaths)
    const report = ingestTracksIntoStore(store, parsedTracks, res.filePaths, errors)
    await store.save()
    if (report.importedRecords.length) void strava.background('auto', report.importedRecords)
    return report
  })

  ipcMain.handle(IPC.TRACK_IMPORT_FILES, async (_ev, filePaths: string[]) => {
    const allowedExt = new Set(['.fit', '.gpx', '.tcx', '.zip'])
    const validPaths = (Array.isArray(filePaths) ? filePaths : [])
      .filter((p): p is string => typeof p === 'string' && p.length > 0 && allowedExt.has(path.extname(p).toLowerCase()))
    if (validPaths.length === 0) {
      return { importedRecords: [], duplicateFiles: [], parsedTracks: [], errors: ['未检测到有效的 FIT / GPX / TCX / ZIP 文件'] }
    }
    const { parsedTracks, errors } = await parseTrackFileEntries(validPaths)
    const report = ingestTracksIntoStore(store, parsedTracks, validPaths, errors)
    await store.save()
    if (report.importedRecords.length) void strava.background('auto', report.importedRecords)
    return report
  })

  ipcMain.handle(
    IPC.TRACK_GENERATE_DRAFTS,
    async (_ev, track: ParsedTrack) => {
      const privacyZones = routingPrivacyZones()
      const { createdDrafts, skippedWithdrawnCount } = await generateDraftCandidates(
        store,
        routing,
        track,
        privacyZones
      )
      await store.save()
      return {
        state: store.getStatePayload(),
        createdDrafts,
        skippedWithdrawnCount
      }
    }
  )

  ipcMain.handle(IPC.SEGMENT_ACCEPT, async (_ev, segmentIds: string[]) => {
    store.acceptSegments(segmentIds)
    await store.save()
    return store.getStatePayload()
  })

  ipcMain.handle(IPC.SEGMENT_HOLD, async (_ev, segmentId: string, reason: string) => {
    store.holdSegment(segmentId, reason)
    await store.save()
    return store.getStatePayload()
  })

  ipcMain.handle(IPC.SEGMENT_WITHDRAW, async (_ev, segmentId: string, reason: string) => {
    store.withdrawSegment(segmentId, reason)
    await store.save()
    return store.getStatePayload()
  })

  ipcMain.handle(IPC.SEGMENT_UPDATE_GEOM, async (_ev, segmentId: string, coordinates: Coord[]) => {
    if (typeof segmentId !== 'string' || !segmentId.trim()) {
      throw new Error('无效的 segmentId 参数')
    }
    if (!Array.isArray(coordinates) || coordinates.length < 2) {
      throw new Error('coordinates 必须包含至少 2 个坐标点')
    }
    store.updateSegmentGeometry(segmentId, coordinates)
    await store.save()
    return store.getStatePayload()
  })

  ipcMain.handle(
    IPC.SEGMENT_ADD_MANUAL,
    async (
      _ev,
      input: {
        coordinates: Coord[]
        kind: SegmentKind
        roadRole?: FootprintSegment['roadRole']
        notes?: string
      }
    ) => {
      if (!input || !Array.isArray(input.coordinates) || input.coordinates.length < 2) {
        throw new Error('手工线段至少需要 2 个有效坐标点')
      }
      for (const c of input.coordinates) {
        if (!Array.isArray(c) || c.length < 2 || !Number.isFinite(c[0]) || !Number.isFinite(c[1]) || Math.abs(c[0]) > 180 || Math.abs(c[1]) > 90) {
          throw new Error('手工线段包含越界或非法坐标')
        }
      }
      const now = new Date().toISOString()
      const seg: FootprintSegment = {
        segmentId: `seg_${crypto.randomUUID()}`,
        coordinates: input.coordinates,
        kind: input.kind,
        roadRole: input.roadRole ?? 'unknown',
        direction: 'forward',
        layerLevel: 0,
        status: 'draft',
        passes: 0,
        lengthM: Math.round(computeGeodesicLengthMeters(input.coordinates)),
        osmWayIds: [],
        journeyId: null,
        recordId: null,
        notes: input.notes ?? '手工绘制/路线转入草线',
        createdAt: now,
        updatedAt: now
      }
      store.upsertSegment(seg)
      await store.save()
      return store.getStatePayload()
    }
  )

  ipcMain.handle(IPC.SEGMENT_DELETE_DRAFT, async (_ev, segmentId: string) => {
    store.deleteDraftSegment(segmentId)
    await store.save()
    return store.getStatePayload()
  })

  ipcMain.handle(IPC.PRIVACY_SAVE_ZONE, async (_ev, zone: PrivacyZone) => {
    if (!zone || typeof zone.zoneId !== 'string') {
      throw new Error('无效的隐私区配置')
    }
    store.savePrivacyZone(zone)
    cancelRouting()
    await store.save()
    return store.getStatePayload()
  })

  ipcMain.handle(IPC.PRIVACY_DELETE_ZONE, async (_ev, zoneId: string) => {
    store.deletePrivacyZone(zoneId)
    cancelRouting()
    await store.save()
    return store.getStatePayload()
  })

  ipcMain.handle(IPC.SNAPSHOT_CREATE, async (_ev, note: string) => {
    await store.createSnapshot(note)
    return store.getStatePayload()
  })

  ipcMain.handle(IPC.SNAPSHOT_ROLLBACK, async (_ev, releaseId: string) => {
    cancelRouting()
    await store.rollbackToSnapshot(releaseId)
    return store.getStatePayload()
  })

  ipcMain.handle(IPC.EXPORT_FOOTPRINTS_SANITIZED, async () => {
    const res = await dialog.showOpenDialog({
      title: '选择脱敏足迹交付目录',
      properties: ['openDirectory', 'createDirectory']
    })
    if (res.canceled || res.filePaths.length === 0) return null
    return exportSanitizedFootprints(store, res.filePaths[0])
  })

  ipcMain.handle(IPC.EXPORT_ROUTE, async (_event, plan: RoutePlan, format: 'gpx' | 'fit' | 'geojson') => {
    // The same gate is enforced for direct IPC calls before any confirmation or file dialog.
    const issue = format === 'geojson' ? undefined : navigationExportIssue(plan.legs)
    if (issue) throw new Error(issue)
    const extMap = { gpx: 'gpx', fit: 'fit', geojson: 'geojson' }
    const split = format === 'fit' && plan.legs.some(leg => leg.mode === 'transfer')
    const res = await dialog.showSaveDialog({
      title: split ? '导出 FIT 路线（按非骑行接续分段保存）' : `导出路线 (${format.toUpperCase()})`,
      defaultPath: `${plan.name || 'roadplan-route'}.${extMap[format]}`,
      filters: [{ name: format.toUpperCase(), extensions: [extMap[format]] }]
    })
    if (res.canceled || !res.filePath) return null
    const savedPaths = exportRouteToFile(plan, format, res.filePath)
    return savedPaths.length > 1 ? { savedPath: savedPaths[0], savedPaths } : { savedPath: savedPaths[0] }
  })

  ipcMain.handle(IPC.BOOK_OPEN_DIALOG, async () => openMeridianBookDialog())

  ipcMain.handle(IPC.BOOK_EXPORT_DIALOG, async (_event, input: MeridianBookInput, origin?: MeridianProvenance | null) =>
    exportMeridianBookDialog(input, origin))

  const bookCopies = new BookCopiesStore(path.join(app.getPath('userData'), 'meridian-copies'))
  ipcMain.handle(IPC.BOOK_COPIES_LIST, async () => bookCopies.list())
  ipcMain.handle(IPC.BOOK_COPY_SAVE, async (_event, input: MeridianBookInput, origin?: MeridianProvenance | null) => {
    const built = await writeMeridianBook(input, origin)
    const parsed = await readMeridianBook(built.bytes)
    return bookCopies.save(built.bytes, parsed)
  })
  ipcMain.handle(IPC.BOOK_COPY_OPEN, async (_event, id: string) => bookCopies.open(id))
  ipcMain.handle(IPC.BOOK_COPY_DELETE, async (_event, id: string) => bookCopies.delete(id))

  ipcMain.handle(IPC.LAN_TRANSFER_START, async (event, request: LanTransferStartRequest) => {
    const built = await writeMeridianBook(request.input, request.origin)
    return getLanTransferManager().start({
      bookBytes: built.bytes,
      summary: built.summary,
      boundsText: built.boundsText,
      preferredAddress: request.preferredAddress,
      onReceived: (book) => {
        if (!event.sender.isDestroyed()) {
          event.sender.send(IPC.LAN_TRANSFER_RECEIVED, { source: 'lan', book })
        }
      }
    })
  })

  ipcMain.handle(IPC.LAN_TRANSFER_STOP, async () => {
    await getLanTransferManager().stop()
  })

  const deviceSync = getDeviceSyncManager({
    dataDir: path.join(app.getPath('userData'), 'meridian-sync'),
    bookCopies,
    tileRelay: {
      resolveTile: (name, signal) => routing.resolveTileForRelay(name, signal)
    },
    rideSync: createGeoPackageRideSyncProvider(store, path.join(app.getPath('userData'), 'meridian-sync', 'rides')),
    onEvent: (payload) => {
      if (payload.type === 'ride-received' && !payload.duplicate) {
        void strava.background('auto', store.listRecords().filter(r => r.recordId === payload.recordId))
      }
      for (const win of BrowserWindow.getAllWindows()) {
        if (!win.isDestroyed()) win.webContents.send(IPC.SYNC_EVENT, payload)
      }
    }
  })

  // Silently start HTTPS/WSS + mDNS on app launch whenever paired devices already exist.
  if (deviceSync.getStatus().devices.length > 0) {
    void deviceSync.start().catch(() => undefined)
  }

  const strava = stravaController(deviceSync, store)
  ipcMain.handle(IPC.STRAVA, (_event, command) => strava.request(command))

  ipcMain.handle(IPC.SYNC_GET_STATUS, async (_event, passive?: boolean) => {
    if (!passive && !deviceSync.isRunning) {
      await deviceSync.start().catch(() => undefined)
    }
    return deviceSync.getStatus()
  })

  ipcMain.handle(IPC.SYNC_START_PAIRING, async () => deviceSync.startPairingSession())

  ipcMain.handle(IPC.SYNC_UNPAIR_DEVICE, async (_event, deviceId: string) => deviceSync.unpairDevice(deviceId))

  ipcMain.handle(IPC.SYNC_FIREWALL_STATUS, async () => checkSyncFirewallStatus())

  ipcMain.handle(IPC.SYNC_FIX_FIREWALL, async () => fixSyncFirewall())

  ipcMain.handle(
    IPC.SYNC_PUSH_HANDOFF,
    async (
      _event,
      input: MeridianBookInput,
      origin?: MeridianProvenance | null,
      view?: { centerLon?: number; centerLat?: number; zoom?: number; targetDeviceId?: string; transferId?: string; splitTransfers?: boolean }
    ) => {
      if (view?.splitTransfers && view.transferId && view.targetDeviceId && input.legs.some(({ leg }) => leg.mode === 'transfer')) {
        const legs = input.legs.map(item => item.leg)
        const issue = navigationExportIssue(legs)
        if (issue) throw new Error(issue)
        const routes = transferSections({ ...input, legs, id: view.transferId,
          totalDistanceM: 0, totalAscentM: 0, totalDescentM: 0 })
        const original = new Map(input.legs.map(item => [item.leg.id, item]))
        const books = []
        for (const route of routes) {
          const part = await writeMeridianBook({ ...route,
            legs: route.legs.map(leg => ({ leg, mergedStops: original.get(leg.id)?.mergedStops })) })
          books.push(part)
        }
        const sections = books.map(({ origin }) => ({ documentId: origin.documentId,
          manifestSha256: origin.manifestHash, revision: origin.revision }))
        const manifestSha256 = crypto.createHash('sha256').update(sections.map(s => s.manifestSha256).join('\n')).digest('hex')
        const documentId = 'relay_' + manifestSha256
        if (!deviceSync.isRunning) await deviceSync.start()
        const delivered = deviceSync.pushHandoff({ documentId, manifestSha256, sections, title: input.name,
          targetDeviceId: view.targetDeviceId, transferId: view.transferId,
          revision: 1, updatedAtMs: Date.now(), sourceDeviceName: deviceSync.getStatus().deviceName
        }, books.map(b => b.bytes))
        return { delivered, documentId, revision: 1 }
      }
      const built = await writeMeridianBook(input, origin)
      const parsed = await readMeridianBook(built.bytes)
      const saved = bookCopies.save(built.bytes, parsed)
      if (!deviceSync.isRunning) await deviceSync.start()
      const delivered = deviceSync.pushHandoff({
        targetDeviceId: view?.targetDeviceId ?? '',
        transferId: view?.transferId ?? '',
        documentId: saved.documentId,
        title: saved.name,
        revision: saved.revision,
        manifestSha256: saved.manifestHash ?? saved.id,
        updatedAtMs: Date.parse(saved.savedAt) || Date.now(),
        centerLon: view?.centerLon,
        centerLat: view?.centerLat,
        zoom: view?.zoom,
        sourceDeviceName: deviceSync.getStatus().deviceName
      })
      return { delivered, documentId: saved.documentId, revision: saved.revision }
    }
  )

  app.once('before-quit', () => {
    void deviceSync.stop().catch(() => undefined)
  })

  ipcMain.handle(
    IPC.ROUTE_COMPUTE,
    async (
      _ev,
      waypoints: [number, number][],
      mode: RoutingMode,
      requestKeyOrOpts?: string | RouteComputeOptions
    ) => {
      if (!Array.isArray(waypoints) || waypoints.length < 2) {
        throw new Error('算路至少需要 2 个坐标点')
      }
      for (const w of waypoints) {
        if (!Array.isArray(w) || w.length < 2 || !Number.isFinite(w[0]) || !Number.isFinite(w[1]) || Math.abs(w[0]) > 180 || Math.abs(w[1]) > 90) {
          throw new Error('算路输入包含非法坐标')
        }
      }
      const privacyZones = routingPrivacyZones()
      const requestKey = typeof requestKeyOrOpts === 'string' ? requestKeyOrOpts : requestKeyOrOpts?.requestKey
      let current: RouteProgressStage = 'routing'
      return routing.route(waypoints, mode, requestKeyOrOpts, undefined, privacyZones, requestKey ? (stage, tile) => {
        current = stage
        if (!_ev.sender.isDestroyed()) _ev.sender.send(IPC.ROUTE_PROGRESS, { requestKey, stage, tile })
      } : undefined, (update) => {
        if (!_ev.sender.isDestroyed()) _ev.sender.send(IPC.ROUTE_REVIEW_UPDATE, update)
      }, requestKey ? (work) => {
        if (!_ev.sender.isDestroyed()) _ev.sender.send(IPC.ROUTE_PROGRESS, { requestKey, stage: current, work })
      } : undefined)
    }
  )

  ipcMain.handle(IPC.ROUTE_PASSENGER_ACCESS, (_ev, from, to, nogos) =>
    routing.suggestPassengerTransfer(from, to, routingPrivacyZones(), nogos))

  ipcMain.handle(IPC.ROUTE_RECONSTRUCT, (_ev, request) =>
    routing.reconstructCorridor(request, routingPrivacyZones()))

  ipcMain.handle(IPC.ROUTE_CANCEL, (_ev, requestKey?: string) => {
    routing.cancelRoute(typeof requestKey === 'string' ? requestKey : undefined)
  })

  ipcMain.handle(
    IPC.ROUTE_PREVIEW,
    async (
      _ev,
      legs: PreviewLegRequest[],
      options?: { nogos?: NogoPoint[]; passagePreferences?: PassagePreferences }
    ) => {
      if (!Array.isArray(legs)) return { aborted: true, segments: [] }
      return routing.previewLegs(legs, { ...options, privacyZones: routingPrivacyZones() })
    }
  )

  ipcMain.handle(IPC.ROUTE_CANCEL_PREVIEW, () => {
    routing.cancelPreview()
  })

  ipcMain.handle(IPC.ROUTE_ROAD_CANDIDATES, async (_ev, bbox: [number, number, number, number]) => {
    if (
      !Array.isArray(bbox) ||
      bbox.length !== 4 ||
      bbox.some((n) => !Number.isFinite(n)) ||
      bbox[0] < -180 || bbox[2] > 180 || bbox[1] < -90 || bbox[3] > 90 ||
      bbox[0] >= bbox[2] ||
      bbox[1] >= bbox[3] ||
      bbox[2] - bbox[0] > 1.5 ||
      bbox[3] - bbox[1] > 1.5
    ) {
      throw new Error('视野范围无效或跨度过大（单次查询限制 1.5° 以内，请适当放大地图）')
    }
    return fetchParallelRoadCandidates(bbox, routingPrivacyZones())
  })

  ipcMain.handle(IPC.AMAP_DEFAULT_AVAILABLE, () => !!resolveAmapKey())
  ipcMain.handle(IPC.PLACE_REVERSE, async (_ev, point: [number, number], projectPath: string, amapKey?: string) => {
    if (!projectPath || projectPath !== store.getFilePath()) return null
    return geocoder.resolve(point, resolveAmapKey(amapKey))
  })
  ipcMain.handle(IPC.PLACE_SEARCH, async (_ev, query: string, options) => {
    return searchPlaces(query, { ...options, amapKey: resolveAmapKey(options?.amapKey) })
  })

  ipcMain.handle(
    IPC.STRAVA_OPEN_HEATMAP,
    async (_ev, view: { lon: number; lat: number; zoom: number }) => {
      const z = Math.max(2, Math.min(16, Number.isFinite(view.zoom) ? view.zoom : 11)).toFixed(2)
      const lat = (Number.isFinite(view.lat) ? view.lat : 31.23).toFixed(5)
      const lon = (Number.isFinite(view.lon) ? view.lon : 121.47).toFixed(5)
      const targetUrl = `https://www.strava.com/maps/global-heatmap?sport=Ride&style=standard&terrain=false&labels=true&poi=true&gColor=blue#${z}/${lat}/${lon}`

      if (stravaHeatmapWin && !stravaHeatmapWin.isDestroyed()) {
        await stravaHeatmapWin.loadURL(targetUrl)
        if (!hiddenFixture) {
          if (stravaHeatmapWin.isMinimized()) stravaHeatmapWin.restore()
          stravaHeatmapWin.focus()
        }
        return
      }

      stravaHeatmapWin = new BrowserWindow({
        ...(hiddenFixture ? { show: false, focusable: false, skipTaskbar: true } : {}),
        width: 1200,
        height: 820,
        title: 'Strava 全球骑行热力图 · 官方登录视野联动',
        backgroundColor: '#f4f5f7',
        webPreferences: {
          partition: 'persist:strava',
          contextIsolation: true,
          nodeIntegration: false,
          sandbox: true
        }
      })

      stravaHeatmapWin.webContents.setWindowOpenHandler((details) => {
        if (/strava\.com|accounts\.google\.com|appleid\.apple\.com/i.test(details.url)) {
          return { action: 'allow' }
        }
        void shell.openExternal(details.url)
        return { action: 'deny' }
      })

      stravaHeatmapWin.on('closed', () => {
        stravaHeatmapWin = null
      })

      await stravaHeatmapWin.loadURL(targetUrl)
    }
  )

  ipcMain.handle(IPC.LOCAL_ROUTING_STATUS, async () => localRoutingStatus(await routing.getStatus()))
  ipcMain.handle(IPC.ROUTING_ONLINE_TEST, (_event, target: unknown) => {
    if (target !== 'public' && target !== 'backup') throw new Error('无效的测试服务')
    return routing.testOnline(target, routingPrivacyZones())
  })
  ipcMain.handle(IPC.ROUTING_ONLINE_BACKUP_SET, async (_event, value: unknown) =>
    localRoutingStatus(await routing.setOnlineBackup(value)))
  ipcMain.handle(IPC.ROUTING_TILE_CACHE_LIMIT_SET, async (_event, value: unknown) =>
    localRoutingStatus(await routing.setTileCacheLimit(value)))
  ipcMain.handle(IPC.ROUTING_CACHED_TILE_DELETE, async (_event, name: unknown) =>
    localRoutingStatus(await routing.deleteCachedTile(name)))
  ipcMain.handle(IPC.ROUTING_CACHED_TILES_CLEAR, async () => localRoutingStatus(await routing.clearCachedTiles()))
}
