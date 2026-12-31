import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cumulativeStops, readLayout, ridingGrid, workspaceEntryEnabled, workspaceKey, workspaces } from '../renderer/src/components/workspace-layout'
import { showFullPlan } from '../renderer/src/components/map-viewport'
import { elevationDomain } from '../renderer/src/components/elevation-profile'
import type { RouteLeg } from '../shared/types'

const state = vi.hoisted(() => ({ legs: [] as RouteLeg[] }))
vi.mock('../renderer/src/store/useAppStore', async (original) => {
  const { useAppStore, ...actions } = await original<typeof import('../renderer/src/store/useAppStore')>()
  const initial = {
    ...useAppStore.getInitialState(),
    localRoutingStatus: { state: 'ready', segments: { bundled: ['A', 'B'], cached: ['C'] } },
    project: { privacyZones: [] },
    routeName: '松林至海岸',
    bookOrigin: { revision: 5, sourceDevice: 'android' }
  }
  const current = () => ({ ...initial, ...state })
  return { ...actions, useAppStore: Object.assign((select: (s: unknown) => unknown) => select(current()), { getState: current }) }
})

afterEach(() => { vi.unstubAllGlobals(); state.legs = [] })

describe('desktop workspace preferences', () => {
  it('locks the classic layout and never rewrites or clears the stored preference', () => {
    const getItem = vi.fn()
    const setItem = vi.fn()
    const removeItem = vi.fn()
    vi.stubGlobal('localStorage', { getItem, setItem, removeItem })
    expect(workspaceEntryEnabled).toBe(false)
    // No preference at all.
    getItem.mockReturnValue(null)
    expect(readLayout()).toBe('classic')
    // Every saved experimental preference, and the old classic preference.
    for (const { id } of workspaces) {
      getItem.mockReturnValue(id)
      expect(readLayout()).toBe('classic')
    }
    getItem.mockReturnValue('cycle-low-climb')
    expect(readLayout()).toBe('classic')
    expect(setItem).not.toHaveBeenCalledWith(workspaceKey, expect.anything())
    expect(removeItem).not.toHaveBeenCalled()
  })

  it('keeps the original workspace when preferences are unavailable', () => {
    vi.stubGlobal('localStorage', { getItem: () => { throw new Error('read denied') } })
    expect(readLayout()).toBe('classic')
  })

  it('retains exact cumulative distance until the first unconnected segment', () => {
    const s = { hasPath: true, complete: true, distanceM: 1054.5 }
    expect(cumulativeStops([s, s, { ...s, complete: false }, s])).toEqual([1054.5, 2109, undefined, undefined])
    expect(cumulativeStops([s, { ...s, hasPath: false }, s])).toEqual([1054.5, undefined, undefined])
  })

  it('uses the actual elevation extrema, not the padded axis or a missing segment', () => {
    const p = (ele: number) => ({ ele, distanceM: 1, lon: 0, lat: 0, gradePct: 0 })
    expect(elevationDomain([[p(-45), p(NaN)], [p(351)]])).toMatchObject({ low: -45, high: 351 })
  })

  it('uses every crossed grid file including 3D samples without bridging gaps or transfers', () => {
    const leg: RouteLeg = { id: 'a', fromIndex: 0, toIndex: 1, mode: 'cycle-main', distanceM: 1000, ascentM: 0,
      descentM: 0, coordinates: [[-5.1, 1, 15], [1, 1, 12]] }
    const pending: RouteLeg = { ...leg, id: 'b', coordinates: [[3, 3], [48, 8]], isPending: true }
    const resumed: RouteLeg = { ...leg, id: 'c', coordinates: [[179.9, 10], [-179.9, 10]] }
    const expected = ['W10_N0.rd5', 'E0_N0.rd5', 'W5_N0.rd5', 'E175_N10.rd5', 'W180_N10.rd5']
    expect(ridingGrid([leg, pending, resumed])).toEqual({ names: expected, partial: true })
    expect(ridingGrid([leg, { ...pending, mode: 'transfer', isPending: false }, resumed]))
      .toEqual({ names: expected, partial: false })
    expect(ridingGrid([{ ...leg, parts: [{ startIndex: 0, endIndex: 1, source: 'local-brouter', ferry: { bicycle: 'allowed' } }] }]))
      .toEqual({ names: [], partial: false })
    expect(ridingGrid([{ ...leg, coordinates: [[-200, 2], [-198, 4]] }])).toEqual({ names: [], partial: true })
  })

  it('frames the real path between the active toolbar, sidebar and elevated chart', () => {
    const fitBounds = vi.fn()
    const map = { fitBounds, getContainer: () => ({ getBoundingClientRect: () =>
      ({ width: 1024, height: 700, top: 0, left: 0, bottom: 700 }) }) } as unknown as Parameters<typeof showFullPlan>[0]
    vi.stubGlobal('getComputedStyle', () => ({ visibility: 'visible' }))
    vi.stubGlobal('document', { querySelector: (key: string) => ({
      getBoundingClientRect: () => key === '.map-bar' ? { bottom: 146 } :
        key === '.elevation-island' ? { top: 504 } : { right: 340 },
      getClientRects: () => [{}]
    }) })
    showFullPlan(map, 'WGS84', [{ lon: 179.9, lat: 1 }, { lon: -179.9, lat: 2 }], [{ coordinates: [[179.85, 4]] }])
    const [bounds, { padding }] = fitBounds.mock.calls[0]
    expect(bounds).toEqual([[179.85, 1], [180.1, 4]])
    expect(padding.left).toBeGreaterThan(340)
    expect(padding.bottom).toBeGreaterThan(196)
    expect(padding.top).toBeGreaterThan(146)
    expect(padding.top + padding.bottom).toBeLessThan(700)
  })

  it('never reports offline coverage just because the routing engine is ready', async () => {
    const module = '../renderer/src/components/WorkspaceDetails.tsx'
    const { ExpeditionStatus } = await import(module)
    const text = () => renderToStaticMarkup(createElement(ExpeditionStatus))
    expect(text()).toContain('本地引擎就绪')
    expect(text()).toContain('内置 2 块')
    expect(text()).toContain('缓存 1 块')
    state.legs = [{ id: 'gap', mode: 'cycle-main', fromIndex: 0, toIndex: 1, coordinates: [],
      distanceM: 0, ascentM: 0, descentM: 0, isDirectFallback: true, routingIssue: { code: 'missing-map' } }]
    expect(text()).toContain('需要检查沿线路网')
    expect(text()).not.toContain('已离线')
    state.legs = [{ ...state.legs[0], coordinates: [[120.1, 30], [120.2, 30]], isDirectFallback: false, routingIssue: undefined }]
    expect(text()).toContain('沿线缺 1 块路网')
    expect(text()).toContain('本机已有 0 / 1 块')
    expect(text()).toContain('本地引擎就绪')
    expect(text()).toContain('E120_N30')
  })

  it('keeps the handoff and export actions in every layout and uses real book metadata', async () => {
    const module = '../renderer/src/components/PlannerSidebar.tsx'
    const { PlannerSidebar } = await import(module)
    const details = '../renderer/src/components/WorkspaceDetails.tsx'
    const { exportCurrentBook } = await import(details)
    expect(typeof exportCurrentBook).toBe('function')
    for (const { id: layout } of workspaces) {
      const html = renderToStaticMarkup(createElement(PlannerSidebar, { layout }))
      expect(html).toContain('更多导出格式')
      expect(html).toContain('发送至手机')
      expect(html).toContain('连接或管理手机')
      expect(html.match(/data-cycling-strategy=/g)).toHaveLength(3)
      if (layout === 'relay') {
        expect(html).toContain('来自手机 · 修订 r5')
        expect(html).toContain('松林至海岸')
        expect(html).not.toContain('已连接')
      }
    }
  })

  it('moves the .meridian and phone handoff actions to one dock on a wide screen', async () => {
    const module = '../renderer/src/components/WorkspaceDetails.tsx'
    const editor = '../renderer/src/components/PlannerSidebar.tsx'
    const { RelayDock } = await import(module)
    const { PlannerSidebar } = await import(editor)
    const html = renderToStaticMarkup(createElement(PlannerSidebar, { layout: 'relay', docked: true }))
    const dock = renderToStaticMarkup(createElement(RelayDock))
    expect(html).not.toContain('连接手机')
    expect(html).toContain('路线库')
    expect(dock).toContain('来自手机 · 修订 r5')
    expect(dock).toContain('连接手机')
    expect(dock).toContain('导出路线')
    expect(dock).toContain('disabled')
  })
})
