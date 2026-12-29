import type { Map as RoadMap } from 'maplibre-gl'
import { transformLineCoordsForDisplay, wgs84ToGcj02Coord } from '@shared/coords'
import type { RouteLeg } from '@shared/types'

type Point = { lon: number; lat: number }
export const matchDetailsId = (stop: number, leg: number) => 'road-match-' + stop + '-' + leg
export const matchLevel = (m: number) => m >= 1000 ? 'far' : m >= 250 ? 'warning' : 'near'

function viewport(map: RoadMap, frame = false) {
  const rect = map.getContainer().getBoundingClientRect()
  const side = document.querySelector('#workbench:not([inert])')
  const chart = document.querySelector(frame ? '.elevation-island' : '.elevation-island[data-open=true]')
  const toolbar = frame ? document.querySelector('.map-bar') : null
  const visible = (el: Element | null) => el && getComputedStyle(el).visibility !== 'hidden' && el.getClientRects().length
  const left = visible(side) ? Math.max(0, side!.getBoundingClientRect().right - rect.left) : 0
  const bottom = visible(chart) ? Math.max(0, rect.bottom - chart!.getBoundingClientRect().top) : 0
  const top = visible(toolbar) ? Math.max(0, toolbar!.getBoundingClientRect().bottom - rect.top) : 0
  return { width: rect.width, height: rect.height, left: Math.min(left, rect.width * .55),
    top: Math.min(top, rect.height * .29), bottom: Math.min(bottom, rect.height * (frame ? .53 : .4)) }
}

/** Frame on an explicit open or fit request. Trying a different layout preserves the camera. */
export function showFullPlan(map: RoadMap, crs: 'GCJ02' | 'WGS84', stops: readonly Point[], legs: readonly Pick<RouteLeg, 'coordinates'>[], duration = 380) {
  if (!stops.length) return
  let west = Infinity, east = -Infinity, north = -Infinity, south = Infinity
  const origin = stops[0].lon
  const include = (x: number, y: number) => {
    const [lon, lat] = crs === 'GCJ02' ? wgs84ToGcj02Coord([x, y]) : [x, y]
    const unwrapped = lon + 360 * Math.round((origin - lon) / 360)
    west = Math.min(west, unwrapped)
    east = Math.max(east, unwrapped)
    north = Math.max(north, lat)
    south = Math.min(south, lat)
  }
  for (const stop of stops) include(stop.lon, stop.lat)
  for (const leg of legs) for (const [lon, lat] of leg.coordinates) include(lon, lat)
  const { left, bottom, top, width, height } = viewport(map, true)
  const right = Math.min(width * .15, 58)
  const margin = Math.min(42, (width - left - right) / 6, (height - top - bottom) / 6)
  map.fitBounds([[west, south], [east, north]], {
    duration, maxZoom: 15,
    padding: { left: left + margin, right: right + margin, top: top + margin, bottom: bottom + margin }
  })
}

export function showRoadMatch(map: RoadMap, crs: 'GCJ02' | 'WGS84', requested: Point, road: Point) {
  const [a, b] = transformLineCoordsForDisplay([[requested.lon, requested.lat], [road.lon, road.lat]], crs)
  const lon = b[0] + 360 * Math.round((a[0] - b[0]) / 360)
  const { left, bottom, width, height } = viewport(map)
  const margin = Math.min(70, (width - left) / 5, (height - bottom) / 5)
  map.fitBounds([[Math.min(a[0], lon), Math.min(a[1], b[1])], [Math.max(a[0], lon), Math.max(a[1], b[1])]],
    { maxZoom: 18, duration: 400, padding: { left: left + margin, right: margin, top: margin, bottom: bottom + margin } })
}

export function inProfileView(map: RoadMap, lon: number, lat: number) {
  const { width, height, left, bottom } = viewport(map)
  const { x, y } = map.project([lon, lat])
  const dx = .15 * (width - left), dy = .15 * (height - bottom)
  return x >= left + dx && x <= width - dx && y >= dy && y <= height - bottom - dy
}
