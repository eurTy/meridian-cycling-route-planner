import { readFileSync } from 'node:fs'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { afterAll, afterEach, beforeAll, beforeEach, expect, it, vi } from 'vitest'
import { registerIpcHandlers } from '../main/ipc-handlers'
import { readMeridianBook, writeMeridianBook } from '../main/io/meridian-book'
import { useAppStore } from '../renderer/src/store/useAppStore'
import { navigationExportIssue } from '../shared/geo'
import type { RoadPlanAPI } from '../shared/ipc'
import type { MeridianBookOpenResult } from '../shared/meridian-book'
import type { RouteLeg } from '../shared/types'

// Keep the actual preload, IPC handlers, dialog export and codec. Stub only Electron,
// persistence and transport so even a broken writer cannot send anything or overwrite a file.
const io = vi.hoisted(() => ({
  handlers: new Map<string, (...args: unknown[]) => Promise<unknown>>(),
  dialog: vi.fn(async () => ({ canceled: true })),
  save: vi.fn((_bytes: Uint8Array, book: MeridianBookOpenResult) => ({ ...book.origin, name: book.name })),
  lan: vi.fn(async ({ summary }: { summary: unknown }) => ({ summary })),
  start: vi.fn(), push: vi.fn(() => 1)
}))
vi.mock('electron', () => ({
  app: { getPath: () => 'synthetic', once: vi.fn() },
  dialog: { showSaveDialog: io.dialog },
  ipcMain: { handle: io.handlers.set.bind(io.handlers), on: vi.fn() },
  ipcRenderer: {
    on: vi.fn(),
    // This is an in-process double. Renderer code can only rely on the error message.
    invoke: (channel: string, ...args: unknown[]) => io.handlers.get(channel)!({}, ...structuredClone(args))
      .catch((error: Error) => { throw new Error(error.message) })
  },
  contextBridge: { exposeInMainWorld: (_key: string, value: RoadPlanAPI) => { api = value } }
}))
vi.mock('../main/io/book-copies', () => ({ BookCopiesStore: class { save = io.save } }))
vi.mock('../main/io/lan-transfer', () => ({ getLanTransferManager: () => ({ start: io.lan }) }))
vi.mock('../main/io/device-sync', () => ({
  createGeoPackageRideSyncProvider: vi.fn(),
  getDeviceSyncManager: () => ({ getStatus: () => ({ devices: [] }), start: io.start, pushHandoff: io.push })
}))

let api: RoadPlanAPI
let legacy: MeridianBookOpenResult
let continuous: MeridianBookOpenResult
const state = useAppStore.getState
const initial = state()
const refusalMessage = /不支持无损导出含换乘.*按骑行段分别导出 FIT/
beforeAll(async () => {
  vi.stubGlobal('window', { addEventListener: vi.fn() })
  await import('../preload/index')
  vi.stubGlobal('window', { roadplan: api })
  registerIpcHandlers({} as Parameters<typeof registerIpcHandlers>[0], {} as Parameters<typeof registerIpcHandlers>[1])
  const open = (id: string) => readMeridianBook(readFileSync(new URL(
    '../../docs/interop/fixtures/' + id + '-desktop.meridian', import.meta.url)))
  legacy = await open('transfer-water')
  continuous = await open('continuous-water')
})
beforeEach(async () => {
  vi.clearAllMocks()
  // Only an explicit editor action changes the gap into a transfer. Never infer one from G03.
  const legs = structuredClone(legacy.legs)
  legs[1] = { ...legs[1], mode: 'cycle-main', coordinates: [], distanceM: 0, parts: undefined,
    isDirectFallback: true, routingIssue: { code: 'no-route' } }
  useAppStore.setState({ legs, waypoints: legacy.waypoints, cuePoints: legacy.cuePoints,
    routeName: legacy.name, bookOrigin: legacy.origin, pushToast: vi.fn() })
  await state().setTransfer(1)
  expect(state().getRoutePlan().totalDistanceM).toBeCloseTo(2000, 5)
  expect(state().buildMeridianBookInput().legs[1].leg).toMatchObject({ mode: 'transfer', coordinates: [], distanceM: 0 })
})
afterEach(() => useAppStore.setState(initial, true))
afterAll(() => vi.unstubAllGlobals())

function noDelivery() {
  for (const operation of [io.dialog, io.save, io.lan, io.start, io.push]) expect(operation).not.toHaveBeenCalled()
}

it.each(['save as', 'copy', 'LAN', 'sync'])('refuses a transfer before any %s side effect', async action => {
  const input = state().buildMeridianBookInput()
  const before = structuredClone(input)
  const origin = state().bookOrigin
  const result = action === 'save as' ? api.exportMeridianBookDialog(input, origin)
    : action === 'copy' ? api.saveBookCopy(input, origin)
      : action === 'LAN' ? api.startLanTransfer({ input, origin })
        : api.pushSyncHandoff(input, origin)
  await expect(result).rejects.toThrow(refusalMessage)
  noDelivery()
  expect(state().buildMeridianBookInput()).toEqual(before)
  expect(state().bookOrigin).toBe(origin)
})

it('keeps the active revision and reports an actionable export failure in the editor', async () => {
  const module = '../renderer/src/components/WorkspaceDetails.tsx'
  const { exportCurrentBook } = await import(module)
  await exportCurrentBook()
  expect(state().pushToast).toHaveBeenCalledExactlyOnceWith(expect.stringMatching(refusalMessage), 'error')
  expect(state().bookOrigin).toBe(legacy.origin)
  noDelivery()
})

it('cannot turn a transfer into a direct track via a selected alternative or stale cached geometry', async () => {
  const legs = state().legs.slice()
  const path = legacy.legs[0]
  legs[0] = { ...legs[0], review: { reason: 'strategy', label: 'review', amapUrl: '', options: [],
    alternatives: [{ id: 'selected', section: 0, source: 'amap', reviewOnly: true, anchor: [0, 0], path }] } }
  legs[1] = { ...legs[1], coordinates: legacy.legs[1].coordinates, parts: legacy.legs[1].parts,
    originalPath: legacy.legs[1], selectedAlternativeId: 'cached', isDirectFallback: true, requestedMode: 'cycle-main' }
  useAppStore.setState({ legs })
  state().selectRouteAlternative(legs[0].id, 'selected')
  const input = state().buildMeridianBookInput()
  expect(input.legs[0].leg.selectedAlternativeId).toBe('selected')
  expect(input.legs[1].leg.mode).toBe('transfer')
  await expect(writeMeridianBook(input, legacy.origin)).rejects.toMatchObject({ code: 'MERIDIAN_V1_TRANSFER_UNSUPPORTED' })
  await expect(api.pushSyncHandoff(input)).rejects.toThrow(refusalMessage)
  noDelivery()
})

it('explains the sharing restriction and the undo-only fallback before replacing a transfer', async () => {
  // Server rendering normally uses Zustand's empty initial state. Select from the live store here.
  vi.doMock('../renderer/src/store/useAppStore', () => ({
    useAppStore: Object.assign((select: (s: typeof initial) => unknown) => select(state()), useAppStore)
  }))
  try {
    const component = '../renderer/src/components/Modals.tsx'
    const { Modals } = await import(component)
    const render = () => renderToStaticMarkup(createElement(Modals))
    state().setActiveModal('phone-transfer')
    expect(render()).toContain('路线将在换乘处分段。手机收齐骑行段后，可按顺序发送至码表。')
    state().setIncomingBook({ source: 'file', book: continuous })
    expect(render()).toMatch(/无法自动保存为路线副本.*撤销.*仅存为副本/)
    useAppStore.setState({ legs: continuous.legs, activeModal: 'phone-transfer' })
    expect(render()).not.toContain('不支持无损导出含换乘')
  } finally {
    vi.doUnmock('../renderer/src/store/useAppStore')
  }
})

it('keeps an incoming transfer available when saving a copy fails', async () => {
  const book = { ...legacy, legs: state().legs }
  state().setIncomingBook({ source: 'lan', book })
  await state().saveIncomingAsCopy()
  expect(state().incomingBook?.book).toBe(book)
  expect(state().pushToast).toHaveBeenCalledExactlyOnceWith(expect.stringMatching(refusalMessage), 'error')
  noDelivery()
})

it('retains a transfer in undo history without claiming a branch copy was saved', () => {
  const book = { ...continuous, readOnly: 'Read-only control',
    origin: { ...continuous.origin, documentId: legacy.origin.documentId } }
  state().setIncomingBook({ source: 'file', book })
  state().acceptIncomingBook()
  expect(state().routeName).toBe(continuous.name)
  expect(state().pushToast).toHaveBeenCalledExactlyOnceWith(expect.stringMatching(/未存.*副本.*撤销/), 'warning')
  noDelivery()
  state().undoPlanner()
  const restored = state().getRoutePlan()
  expect(restored.legs[1]).toMatchObject({ mode: 'transfer', coordinates: [], distanceM: 0 })
  expect(restored.totalDistanceM).toBeCloseTo(2000, 5)
  expect(restored.cuePoints).toMatchObject([{ name: 'Water', distanceM: 500 }])
  expect(state().bookOrigin).toEqual(legacy.origin)
  expect(state().bookReadOnly).toBeNull()
  state().redoPlanner()
  expect(state().bookOrigin).toEqual(book.origin)
  expect(state().bookReadOnly).toBe(book.readOnly)
})

it.each(['read-only book', 'unsaved plan', 'empty planner'])('restores the original %s on undo and the incoming book on redo', async previous => {
  const empty = previous === 'empty planner'
  const saved = previous === 'read-only book'
  const before = {
    routeName: empty ? initial.routeName : continuous.name,
    waypoints: empty ? [] : continuous.waypoints,
    bookOrigin: saved ? continuous.origin : null,
    bookReadOnly: saved ? 'Original read-only reason' : null
  }
  useAppStore.setState({ ...before, legs: empty ? [] : continuous.legs, cuePoints: empty ? [] : continuous.cuePoints,
    undoStack: [], redoStack: [] })
  const book = { ...legacy, readOnly: 'Incoming read-only reason' }
  state().setIncomingBook({ source: 'file', book })
  state().acceptIncomingBook()
  if (!empty) await vi.waitFor(() => expect(io.save).toHaveBeenCalledOnce())
  state().undoPlanner()
  expect(state()).toMatchObject(before)
  state().redoPlanner()
  expect(state()).toMatchObject({ routeName: book.name, waypoints: book.waypoints,
    bookOrigin: book.origin, bookReadOnly: book.readOnly })
})

it('keeps the latest exported revision when undoing an ordinary cue edit', () => {
  state().updateCuePoint(state().cuePoints[0].id, { name: 'Water stop' })
  const latest = { ...legacy.origin, revision: legacy.origin.revision + 1 }
  state().setBookOrigin(latest)
  state().undoPlanner()
  expect(state().cuePoints[0].name).toBe('Water')
  expect(state().bookOrigin).toEqual(latest)
})

it('still reaches the save dialog, copies and both transports for a continuous book', async () => {
  useAppStore.setState({ legs: continuous.legs, waypoints: continuous.waypoints, cuePoints: continuous.cuePoints })
  const input = state().buildMeridianBookInput()
  await expect(api.exportMeridianBookDialog(input)).resolves.toBeNull() // user cancelled
  expect(io.dialog).toHaveBeenCalledOnce()
  await api.saveBookCopy(input)
  expect((await api.startLanTransfer({ input })).summary.distanceM).toBe(2000)
  await expect(api.pushSyncHandoff(input, continuous.origin)).resolves.toMatchObject({ delivered: 1, revision: 2 })
  expect(io.save).toHaveBeenCalledTimes(2)
  expect(io.start).toHaveBeenCalledOnce()
  expect(io.push).toHaveBeenCalledOnce()
  for (const [, saved] of io.save.mock.calls) {
    expect(saved.summary.distanceM).toBe(2000)
    expect(saved.cuePoints).toMatchObject([{ name: 'Water', distanceM: 500 }])
  }
})

it('reads historical direct as freehand and still blocks unverified cycling direct parts', () => {
  expect(legacy.legs[1]).toMatchObject({ mode: 'freehand', parts: [{ source: 'direct' }] })
  const unverified: RouteLeg = { ...legacy.legs[1], mode: 'cycle-main' }
  expect(navigationExportIssue([unverified])).toContain('未经算路确认的骑行直连')
})

it('sends an explicit transfer as ordered independent books without saving children or rewriting the parent', async () => {
  const input = state().buildMeridianBookInput()
  const result = await api.pushSyncHandoff(input, legacy.origin,
    { targetDeviceId: 'phone', transferId: 'attempt', splitTransfers: true })
  expect(result.documentId).toMatch(/^relay_/)
  expect(io.save).not.toHaveBeenCalled()
  const [event, files] = io.push.mock.calls[0] as unknown as [import('../shared/sync-protocol').SyncHandoffEvent, Uint8Array[]]
  expect(event.sections).toHaveLength(2)
  const books = await Promise.all(files.map(file => readMeridianBook(file)))
  expect(books.map(book => book.origin.manifestHash)).toEqual(event.sections?.map(s => s.manifestSha256))
  expect(new Set(books.map(book => book.origin.documentId)).size).toBe(2)
  expect(books.every(book => !book.origin.parentManifestSha256 && book.origin.documentId !== legacy.origin.documentId)).toBe(true)
  expect(books.map(book => book.legs.length)).toEqual([1, 1])
  expect(books[0].cuePoints).toMatchObject([{ name: 'Water', distanceM: 500 }])
  expect(books[1].cuePoints).toHaveLength(0)
})
