import { EventEmitter } from 'node:events'
import { afterEach, expect, test, vi } from 'vitest'
import { IPC, type RoadPlanAPI } from '../shared/ipc'

afterEach(() => {
  vi.doUnmock('electron')
  vi.unstubAllGlobals()
  vi.resetModules()
})

test('a .meridian opened on cold start reaches the confirmation UI once, even across remounts', async () => {
  const events = new EventEmitter()
  let api!: RoadPlanAPI
  vi.stubGlobal('window', { addEventListener: vi.fn() })
  vi.doMock('electron', () => ({
    ipcRenderer: events, webUtils: {},
    contextBridge: { exposeInMainWorld: (_: string, value: RoadPlanAPI) => { api = value } }
  }))
  await import('../preload/index')
  const open = (filePath: string) => events.emit(IPC.BOOK_INCOMING, {}, { source: 'file', filePath })
  open('early.meridian')
  const first = vi.fn()
  const detach = api.onMeridianBookIncoming(first)
  expect(first).toHaveBeenCalledExactlyOnceWith({ source: 'file', filePath: 'early.meridian' })
  detach()
  const live = vi.fn()
  const stop = api.onMeridianBookIncoming(live)
  expect(live).not.toHaveBeenCalled()
  open('second.meridian')
  expect(live).toHaveBeenCalledExactlyOnceWith({ source: 'file', filePath: 'second.meridian' })
  expect(first).toHaveBeenCalledTimes(1)
  stop()
  open('replaced.meridian')
  open('latest.meridian')
  const resumed = vi.fn()
  api.onMeridianBookIncoming(resumed)()
  expect(resumed).toHaveBeenCalledExactlyOnceWith({ source: 'file', filePath: 'latest.meridian' })
})

test('only accepting an incoming route frames it and returns the viewer to the planner', async () => {
  const { useAppStore } = await import('../renderer/src/store/useAppStore')
  const { readMeridianBook, writeMeridianBook } = await import('../main/io/meridian-book')
  const waypoints = [{ id: 'a', lon: 1, lat: 2 }, { id: 'b', lon: 1.01, lat: 2 }]
  const encoded = await writeMeridianBook({
    name: '两站', waypoints, cuePoints: [],
    legs: [{ leg: { id: 'a-b', fromIndex: 0, toIndex: 1, mode: 'cycle-main',
      coordinates: [[1, 2, 10], [1.01, 2, 20]], distanceM: 1111, ascentM: 10, descentM: 0 } }]
  })
  const book = await readMeridianBook(encoded.bytes)
  const state = useAppStore.getState
  useAppStore.setState({ pushToast: vi.fn(), mode: 'footprint' })
  state().setIncomingBook({ source: 'file', book })
  expect(state().openedBookSeq).toBe(0)
  expect(state().mode).toBe('footprint')
  state().acceptIncomingBook()
  expect(state().openedBookSeq).toBe(1)
  expect(state().mode).toBe('planner')
  expect(state().waypoints).toEqual(book.waypoints)
  state().setBookOrigin(book.origin)
  state().setIncomingBook({ source: 'lan', book })
  state().setIncomingBook(null)
  state().acceptIncomingBook()
  expect(state().openedBookSeq).toBe(1)
})
