import { brouterTileNames } from '@shared/brouter-grid'
import { completedRouteParts } from '@shared/geo'
import { isCyclingMode } from '@shared/route-choices'
import type { RouteLeg } from '@shared/types'

/** Presentation only. Never put this preference into a shared book or a routing key. */
export const workspaceKey = 'meridian_workspace_layout'
export const workspaces = [
  { id: 'atlas', name: '山野地图', hint: '收起规划栏，专注地图' },
  { id: 'roadbook', name: '分段行程', hint: '按路点核对分段与累计里程' },
  { id: 'summit', name: '爬坡分析', hint: '展开全宽剖面，查看高低点' },
  { id: 'expedition', name: '离线远行', hint: '查看本地路网与缓存' },
  { id: 'relay', name: '跨端接力', hint: '核对路书，连接手机' },
  { id: 'classic', name: '经典布局', hint: '恢复原工作台' }
] as const

export type WorkspaceLayout = typeof workspaces[number]['id']

/** The experimental entry is hidden and the classic layout is locked. The stored
 *  preference is never read into the UI, never rewritten and never cleared, so a
 *  later re-enable still sees the user's original choice. */
export const workspaceEntryEnabled = false

export function readLayout(): WorkspaceLayout {
  return 'classic'
}

/** A gap makes every subsequent total ambiguous. Keep the segment's real status instead. */
export function cumulativeStops(segments: readonly { distanceM: number; complete: boolean; hasPath: boolean }[]) {
  let distance = 0
  let known = true
  return segments.map(segment => {
    if (!known || !segment.complete || !segment.hasPath) {
      known = false
      return undefined
    }
    distance += segment.distanceM
    return distance
  })
}

/** List only the grid files intersected by existing rides. Never draw across a
 * transfer, a failed leg or a ferry to estimate coverage for another leg. */
export function ridingGrid(legs: readonly RouteLeg[]) {
  const names = new Set<string>()
  let partial = false
  for (const leg of legs) {
    if (!isCyclingMode(leg.mode)) continue
    const parts = completedRouteParts(leg)
    if (!parts.length || leg.isDirectFallback || leg.parts?.some(p => p.source === 'direct')) partial = true
    for (const part of parts) {
      if (part.ferry) continue
      const line = part.startIndex === 0 && part.endIndex === leg.coordinates.length - 1
        ? leg.coordinates : leg.coordinates.slice(part.startIndex, part.endIndex + 1)
      try {
        for (const file of brouterTileNames(line)) names.add(file)
      } catch (err) {
        if (!(err instanceof RangeError)) throw err
        partial = true
      }
    }
  }
  return { names: [...names], partial }
}
