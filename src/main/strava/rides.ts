import { createHash } from 'node:crypto'
import { readFile } from 'node:fs/promises'
import { DOMParser } from '@xmldom/xmldom'
import JSZip from 'jszip'
import type { ActivityRecord } from '../../shared/types'
import { parseFitBuffer } from '../io/track-importer'
import { StravaError } from './client'

export interface RideFile { format: 'fit' | 'gpx'; bytes: Buffer }
const invalid = () => new StravaError('仅支持含真实时间的骑行记录')
export function isRide(r: ActivityRecord) {
  return /^(fit|gpx|tcx)$/.test(r.fileFormat) && /^(cycling|biking|ride|eBiking)$/i.test(r.sport) &&
    !!r.startedAt && !!r.endedAt && Date.parse(r.startedAt) < Date.parse(r.endedAt)
}

export function toGpx(xml: string, tcx: boolean) {
  const doc = new DOMParser({ onError: () => { throw invalid() } }).parseFromString(xml, 'application/xml')
  const root = doc.documentElement
  if (!root || (tcx ? root.localName !== 'TrainingCenterDatabase' : root.localName !== 'gpx')) throw invalid()
  const tracks = Array.from(doc.getElementsByTagNameNS('*', tcx ? 'Activity' : 'trk'))
  const segments: string[] = []
  let start = 0
  let end = 0
  for (const track of tracks) {
    const sport = tcx ? track.getAttribute('Sport') : track.getElementsByTagNameNS('*', 'type')[0]?.textContent
    if (sport && !/^(1|ride|cycling|biking|bike|bicycle|mountainbike|roadbike|virtualride|ebikeride|骑行)$/i.test(sport.trim())) throw invalid()
    for (const part of Array.from(track.getElementsByTagNameNS('*', tcx ? 'Track' : 'trkseg'))) {
      let points = ''
      for (const p of Array.from(part.getElementsByTagNameNS('*', tcx ? 'Trackpoint' : 'trkpt'))) {
        const value = (key: string) => p.getElementsByTagNameNS('*', key)[0]?.textContent?.trim()
        const time = Date.parse(value(tcx ? 'Time' : 'time') ?? '')
        const lat = Number((tcx ? value('LatitudeDegrees') : p.getAttribute('lat')) || NaN)
        const lon = Number((tcx ? value('LongitudeDegrees') : p.getAttribute('lon')) || NaN)
        if (!(Math.abs(lat) <= 90 && Math.abs(lon) <= 180 && Number.isFinite(time))) continue
        if (time <= 0 || time < end) throw invalid()
        if (!start) start = time
        end = time
        const ele = Number(value(tcx ? 'AltitudeMeters' : 'ele') || NaN)
        points += '<trkpt lat="' + lat + '" lon="' + lon + '">' +
          (Number.isFinite(ele) ? '<ele>' + ele + '</ele>' : '') +
          '<time>' + new Date(time).toISOString() + '</time></trkpt>'
      }
      if (points) segments.push('<trkseg>' + points + '</trkseg>')
    }
  }
  if (!start || end <= start) throw invalid()
  return Buffer.from('<?xml version="1.0" encoding="UTF-8"?><gpx version="1.1" creator="Meridian" xmlns="http://www.topografix.com/GPX/1/1"><trk><type>cycling</type>' +
    segments.join('') + '</trk></gpx>')
}

export async function originalRide(record: ActivityRecord, ref?: string): Promise<RideFile> {
  if (!isRide(record)) throw invalid()
  const missing = new StravaError('骑行原文件已移动或更改，请恢复后重试')
  if (!ref) throw missing
  const [source, member] = ref.split('::')
  let bytes: Buffer
  try {
    const raw = await readFile(source)
    bytes = member ? await (await JSZip.loadAsync(raw)).file(member)!.async('nodebuffer') : raw
  } catch { throw missing }
  if (createHash('sha256').update(bytes).digest('hex') !== record.fileSha256) throw missing
  if (record.fileFormat === 'fit') {
    let parsed
    try { parsed = parseFitBuffer(bytes, 'ride.fit', record.fileSha256, true) } catch { throw invalid() }
    if (!parsed.startedAt || !parsed.endedAt || parsed.startedAt >= parsed.endedAt) throw invalid()
    return { format: 'fit', bytes }
  }
  return { format: 'gpx', bytes: toGpx(bytes.toString('utf8'), record.fileFormat === 'tcx') }
}
