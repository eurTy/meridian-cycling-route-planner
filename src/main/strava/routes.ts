import { randomUUID } from 'node:crypto'
import { DOMParser } from '@xmldom/xmldom'
import { computeElevationGain, computeGeodesicLengthMeters } from '../../shared/geo'
import type { Coord } from '../../shared/types'
import type { StravaPlan, StravaRoute } from '../../shared/strava'
import { checkHttp, decode, StravaError, validId, type StravaClient } from './client'

export const pageSize = 25
function owner(client: StravaClient) {
  const athlete = client.account
  if (!athlete || !client.status().canRead) throw new StravaError('请授权读取路线')
  return athlete
}

export async function listRoutes(client: StravaClient, page: number): Promise<StravaRoute[]> {
  const athlete = owner(client)
  if (!Number.isSafeInteger(page) || page < 1) throw new StravaError('无效的路线页码')
  const res = await client.api(athlete, '/athletes/' + athlete + '/routes?page=' + page + '&per_page=' + pageSize)
  checkHttp(res.status)
  const list = decode(await res.text())
  if (!Array.isArray(list)) throw new StravaError('无法读取路线列表')
  return list.map(item => {
    const id = validId(item.id_str) || validId(item.id)
    if (!id) throw new StravaError('无法识别路线编号')
    return {
      id, name: String(item.name || '未命名路线'), starred: item.starred === true,
      distance: Number(item.distance), elevation: Number(item.elevation_gain),
      type: item.type === 1 ? '骑行' : item.type === 2 ? '跑步' : '其他'
    }
  })
}

export async function importRoute(client: StravaClient, id: string, name: string) {
  const athlete = owner(client)
  if (!validId(id)) throw new StravaError('无效的路线编号')
  const res = await client.api(athlete, '/routes/' + id + '/export_gpx')
  checkHttp(res.status)
  return parsePlan(await res.text(), name)
}

export function parsePlan(xml: string, name: string): StravaPlan {
  const plan: StravaPlan = { name, waypoints: [], legs: [] }
  const { waypoints, legs } = plan
  const invalid = new StravaError('路线轨迹不完整，已保留当前规划')
  try {
    const doc = new DOMParser({ onError: () => { throw invalid } }).parseFromString(xml, 'application/xml')
    if (doc.documentElement?.localName !== 'gpx') throw invalid
    const segments = Array.from(doc.getElementsByTagNameNS('*', 'trkseg'))
    const groups = segments.length ? segments : Array.from(doc.getElementsByTagNameNS('*', 'rte'))
    if (!groups.length) throw invalid
    for (const group of groups) {
      const coordinates = Array.from(group.getElementsByTagNameNS('*', segments.length ? 'trkpt' : 'rtept')).map((p): Coord => {
        const lon = Number(p.getAttribute('lon')?.trim() || NaN)
        const lat = Number(p.getAttribute('lat')?.trim() || NaN)
        if (!(Math.abs(lon) <= 180 && Math.abs(lat) <= 90)) throw invalid
        const ele = Number(p.getElementsByTagNameNS('*', 'ele')[0]?.textContent?.trim() || NaN)
        return Number.isFinite(ele) ? [lon, lat, ele] : [lon, lat]
      })
      if (coordinates.length < 2 || !computeGeodesicLengthMeters(coordinates)) throw invalid
      // Keep each original segment intact. A transfer is a non-navigable break.
      const [first, last] = [coordinates[0], coordinates[coordinates.length - 1]]
      const previous = waypoints.at(-1)
      const start = { id: randomUUID(), lon: first[0], lat: first[1] }
      const end = { id: randomUUID(), lon: last[0], lat: last[1] }
      if (previous) legs.push({
        id: randomUUID(), mode: 'transfer', fromIndex: waypoints.length - 1, toIndex: waypoints.length,
        fromWaypointId: previous.id, toWaypointId: start.id, coordinates: [], distanceM: 0, ascentM: 0, descentM: 0
      })
      const { ascentM, descentM } = computeElevationGain(coordinates)
      legs.push({
        id: randomUUID(), mode: 'freehand', fromIndex: waypoints.length, toIndex: waypoints.length + 1,
        fromWaypointId: start.id, toWaypointId: end.id, coordinates,
        distanceM: Math.round(computeGeodesicLengthMeters(coordinates)), ascentM, descentM
      })
      waypoints.push(start, end)
    }
    return plan
  } catch { throw invalid }
}
