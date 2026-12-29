import type { RouteLeg, RouteWaypoint } from './types'

export interface StravaRoute {
  id: string
  name: string
  distance: number
  elevation: number
  type: string
  starred: boolean
}

export interface StravaPlan { name: string; waypoints: RouteWaypoint[]; legs: RouteLeg[] }
export interface StravaRideStatus { activity?: string; pending?: boolean; error?: string }
export interface StravaStatus {
  configured: boolean
  connected: boolean
  privateRoutes: boolean
  canRead: boolean
  canUpload: boolean
  automatic: boolean
  rides: Record<string, StravaRideStatus>
}

export type StravaCommand =
  | { action: 'status' | 'disconnect' | 'fromFile' | 'cancel' }
  | { action: 'configure'; clientId: string; secret: string }
  | { action: 'authorize'; privateRoutes: boolean }
  | { action: 'send'; deviceId: string }
  | { action: 'auto'; enabled: boolean }
  | { action: 'upload'; recordId?: string }
  | { action: 'list'; page: number }
  | { action: 'import'; id: string; name: string }

export type StravaResult = StravaStatus & {
  routes?: StravaRoute[]
  plan?: StravaPlan
  notice?: string
}
