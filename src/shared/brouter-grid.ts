/** Shared WGS-84 file grid. No storage or network access. */
const tileDegrees = 5
type Coordinate = readonly [number, number, number?]

function wrapLongitude(lon: number): number {
  if (lon >= -180 && lon < 180) return lon
  return ((lon + 180) % 360 + 360) % 360 - 180
}

export function brouterTileName(lon: number, lat: number): string {
  if (!Number.isFinite(lon) || Math.abs(lon) > 180 || !Number.isFinite(lat) || Math.abs(lat) > 90) {
    throw new RangeError('路线坐标超出 WGS-84 经纬度范围')
  }
  const west = Math.floor(wrapLongitude(lon) / tileDegrees) * tileDegrees
  const south = Math.min(85, Math.floor(lat / tileDegrees) * tileDegrees)
  return `${west < 0 ? 'W' : 'E'}${Math.abs(west)}_${south < 0 ? 'S' : 'N'}${Math.abs(south)}.rd5`
}

function addBoundaryCrossings(crossings: number[], start: number, end: number): void {
  const min = Math.min(start, end)
  const max = Math.max(start, end)
  for (let edge = (Math.floor(min / tileDegrees) + 1) * tileDegrees; edge < max; edge += tileDegrees) {
    crossings.push((edge - start) / (end - start))
  }
}

/** Includes endpoint tiles, then tiles intersected by the intervening line segments. */
export function brouterTileNames(points: readonly Coordinate[]): string[] {
  const tiles = new Set(points.map(([lon, lat]) => brouterTileName(lon, lat)))
  for (let index = 1; index < points.length; index++) {
    const [startLon, startLat] = points[index - 1]
    const [endLon, endLat] = points[index]
    const deltaLon = wrapLongitude(endLon - startLon)
    const deltaLat = endLat - startLat
    const crossings = [0, 1]
    addBoundaryCrossings(crossings, startLon, startLon + deltaLon)
    addBoundaryCrossings(crossings, startLat, endLat)
    crossings.sort((a, b) => a - b)
    for (let edge = 1; edge < crossings.length; edge++) {
      if (crossings[edge] - crossings[edge - 1] <= Number.EPSILON) continue
      const sample = (crossings[edge] + crossings[edge - 1]) / 2
      const lon = wrapLongitude(startLon + sample * deltaLon)
      const lat = startLat + sample * deltaLat
      tiles.add(brouterTileName(lon, lat))
    }
  }
  return [...tiles]
}
