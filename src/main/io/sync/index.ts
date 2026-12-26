/**
 * @file src/main/io/sync/index.ts
 * @description 桌面端同步服务统一导出入口。
 */
import { DeviceSyncManager, type DeviceSyncOptions } from './server'

export {
  SYNC_PORTS,
  SYNC_UDP_PORT,
  SyncStateStore,
  generateSelfSignedSyncCert,
  resolveCandidatePorts,
  type StoredPairedDevice,
  type SyncCertMaterial,
  type SyncStateFile,
  type Tombstone
} from './state'
export {
  UDP_PROBE_QUERY,
  buildUdpDiscoveryResponse,
  createMdnsResponder,
  createUdpDiscoveryResponder,
  isTailscaleIp,
  isTrustedSyncRemote,
  listSyncHosts,
  type DiscoveryHandle,
  type UdpDiscoveryReply
} from './discovery'
export { SyncPairingManager } from './pairing'
export {
  FIREWALL_RULE_PROFILE,
  FIREWALL_RULE_TCP,
  FIREWALL_RULE_UDP,
  LEGACY_FIREWALL_RULES,
  buildFirewallFixCommand,
  checkSyncFirewallStatus,
  fixSyncFirewall,
  type SyncFirewallStatus
} from './firewall'
export { DeviceSyncManager, SyncPortsExhaustedError, type DeviceSyncOptions } from './server'
export {
  handleTileRelayRequest,
  parseByteRange,
  type ParsedByteRange,
  type TileRelayProvider
} from './tile-relay'
export {
  MAX_RIDE_UPLOAD_BYTES,
  createGeoPackageRideSyncProvider,
  handleRideIndexRequest,
  handleRideUploadRequest,
  readBoundedStream,
  type RideFormat,
  type RideIngestResult,
  type RideSyncProvider
} from './rides'

let singleton: DeviceSyncManager | null = null

export function getDeviceSyncManager(opts: DeviceSyncOptions): DeviceSyncManager {
  if (!singleton) singleton = new DeviceSyncManager(opts)
  return singleton
}
