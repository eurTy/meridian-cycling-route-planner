package cn.meridian.pocket

import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

const val SYNC_PROTOCOL_VERSION = 1
const val SYNC_SERVICE_TYPE = "_meridian-sync._tcp."
const val SYNC_UDP_PORT = 48450
val SYNC_DEFAULT_PORTS = listOf(48443, 48444, 48445, 48446, 48447)

fun parseManualHostSpec(raw: String, defaultPort: Int = SYNC_DEFAULT_PORTS.first()): Pair<String, Int>? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val colon = trimmed.lastIndexOf(':')
    if (colon > 0 && trimmed.indexOf(':') == colon) {
        val host = trimmed.substring(0, colon).trim()
        val port = trimmed.substring(colon + 1).trim().toIntOrNull()
        if (host.isNotEmpty() && port != null && port in 1..65535) return host to port
    }
    return trimmed.trimStart('[').trimEnd(']') to defaultPort.coerceIn(1, 65535)
}

data class SyncBookSummary(
    val documentId: String,
    val title: String,
    val revision: Int,
    val manifestSha256: String,
    val parentManifestSha256: String?,
    val updatedAtMs: Long,
    val distanceM: Double,
    val waypointCount: Int,
    val deleted: Boolean = false
)

data class RelayReference(val documentId:String,val revision:Int,val manifestSha256:String)

data class SyncHandoffEvent(
    val documentId: String,
    val title: String,
    val revision: Int,
    val manifestSha256: String,
    val updatedAtMs: Long,
    val centerLon: Double? = null,
    val centerLat: Double? = null,
    val zoom: Double? = null,
    val sourceDeviceName: String = "Meridian Desktop",
    val transferId: String = "",
    val targetDeviceId: String = "",
    val sections: List<RelayReference> = emptyList()
)

data class PairingPayload(
    val v: Int = SYNC_PROTOCOL_VERSION,
    val deviceId: String,
    val name: String,
    val hosts: List<String>,
    val port: Int,
    val certSha256: String,
    val pairToken: String
)

data class PairedDesktop(
    val deviceId: String,
    val name: String,
    val hosts: List<String>,
    val staticHost: String = "",
    val port: Int,
    val certSha256: String,
    val authToken: String,
    val lastSyncMs: Long = 0L,
    val lastGoodHost: String? = null,
    val lastPort: Int? = null
) {
    fun orderedHosts(discoveredHost: String? = null): List<String> = buildList {
        lastGoodHost?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
        parseManualHostSpec(staticHost)?.first?.takeIf { it.isNotEmpty() }?.let(::add)
        discoveredHost?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
        hosts.map { it.trim() }.filter { it.isNotEmpty() }.forEach(::add)
    }.distinct()
}

enum class SyncActionKind {
    SKIP, PULL, PUSH, DELETE_LOCAL, DELETE_REMOTE, CONFLICT
}

data class SyncAction(
    val documentId: String,
    val kind: SyncActionKind,
    val local: SyncBookSummary? = null,
    val remote: SyncBookSummary? = null
)

data class SyncRunResult(
    val pulled: Int = 0,
    val pushed: Int = 0,
    val deletedLocal: Int = 0,
    val deletedRemote: Int = 0,
    val conflicts: Int = 0,
    val skipped: Int = 0
)

/**
 * Shared URI parsing and deterministic lineage reconciliation matching desktop `src/shared/sync-protocol.ts`.
 */
object SyncProtocol {
    private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private const val PAIR_PREFIX = "meridian://pair?"

    fun normalizeCertFingerprint(raw: String): String =
        raw.replace(Regex("[^0-9a-fA-F]"), "").lowercase()

    fun buildPairingUri(payload: PairingPayload): String {
        fun enc(s: String) = URLEncoder.encode(s, StandardCharsets.UTF_8.name())
        return buildString {
            append(PAIR_PREFIX)
            append("v=").append(payload.v)
            append("&deviceId=").append(enc(payload.deviceId))
            append("&name=").append(enc(payload.name))
            append("&hosts=").append(enc(payload.hosts.joinToString(",")))
            append("&port=").append(payload.port)
            append("&certSha256=").append(normalizeCertFingerprint(payload.certSha256))
            append("&pairToken=").append(enc(payload.pairToken))
        }
    }

    fun parsePairingUri(raw: String): PairingPayload? = runCatching {
        val trimmed = raw.trim()
        if (!trimmed.startsWith(PAIR_PREFIX)) return null
        val qs = trimmed.removePrefix(PAIR_PREFIX)
        val params = mutableMapOf<String, String>()
        for (pair in qs.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8.name())
            val v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8.name())
            params[k] = v
        }
        val v = params["v"]?.toIntOrNull() ?: return null
        val deviceId = params["deviceId"]?.trim().orEmpty()
        val name = params["name"]?.trim()?.take(48).orEmpty().ifEmpty { "Meridian Desktop" }
        val hosts = params["hosts"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val port = params["port"]?.toIntOrNull() ?: return null
        val certSha256 = normalizeCertFingerprint(params["certSha256"].orEmpty())
        val pairToken = params["pairToken"]?.trim().orEmpty()
        if (v != SYNC_PROTOCOL_VERSION) return null
        if (deviceId.isEmpty() || deviceId.length > 128) return null
        if (hosts.isEmpty()) return null
        if (port !in 1..65535) return null
        if (!SHA256_REGEX.matches(certSha256)) return null
        if (pairToken.length !in 16..128) return null
        PairingPayload(v, deviceId, name, hosts, port, certSha256, pairToken)
    }.getOrNull()

    fun reconcileSyncIndex(
        local: List<SyncBookSummary>,
        remote: List<SyncBookSummary>
    ): List<SyncAction> {
        val localMap = local.associateBy { it.documentId }
        val remoteMap = remote.associateBy { it.documentId }
        val allIds = (localMap.keys + remoteMap.keys).toSet()
        val actions = mutableListOf<SyncAction>()

        for (docId in allIds) {
            val l = localMap[docId]
            val r = remoteMap[docId]
            if (l != null && r == null) {
                actions.add(SyncAction(docId, if (l.deleted) SyncActionKind.SKIP else SyncActionKind.PUSH, local = l))
                continue
            }
            if (l == null && r != null) {
                actions.add(SyncAction(docId, if (r.deleted) SyncActionKind.SKIP else SyncActionKind.PULL, remote = r))
                continue
            }
            if (l == null || r == null) continue

            if (l.manifestSha256 == r.manifestSha256 && l.deleted == r.deleted) {
                actions.add(SyncAction(docId, SyncActionKind.SKIP, local = l, remote = r))
                continue
            }
            if (l.manifestSha256 == r.manifestSha256 && l.deleted != r.deleted) {
                val kind = when {
                    r.deleted && r.updatedAtMs >= l.updatedAtMs -> SyncActionKind.DELETE_LOCAL
                    l.deleted && l.updatedAtMs >= r.updatedAtMs -> SyncActionKind.DELETE_REMOTE
                    r.deleted -> SyncActionKind.PUSH
                    else -> SyncActionKind.PULL
                }
                actions.add(SyncAction(docId, kind, local = l, remote = r))
                continue
            }
            if (r.parentManifestSha256 == l.manifestSha256 && r.revision > l.revision) {
                actions.add(SyncAction(docId, if (r.deleted) SyncActionKind.DELETE_LOCAL else SyncActionKind.PULL, local = l, remote = r))
                continue
            }
            if (l.parentManifestSha256 == r.manifestSha256 && l.revision > r.revision) {
                actions.add(SyncAction(docId, if (l.deleted) SyncActionKind.DELETE_REMOTE else SyncActionKind.PUSH, local = l, remote = r))
                continue
            }
            actions.add(SyncAction(docId, SyncActionKind.CONFLICT, local = l, remote = r))
        }
        return actions
    }
}

/**
 * Pluggable transport abstraction decoupled from `SyncEngine`.
 * Phase 4 ships `LanDirectTransport`; Phase 4.5 can plug in `WebDavTransport` with zero engine changes.
 */
interface SyncTransport {
    fun fetchIndex(): List<SyncBookSummary>
    fun downloadBook(documentId: String, manifestSha256: String): ByteArray
    fun uploadBook(documentId: String, bytes: ByteArray): SyncBookSummary
    fun deleteBook(documentId: String): Boolean
}

interface LocalSyncStore {
    fun listLocalSummaries(): List<SyncBookSummary>
    fun readLocalBookBytes(documentId: String): ByteArray?
    fun applyPulledBook(summary: SyncBookSummary, bytes: ByteArray)
    fun markLocalSynced(documentId: String, remoteSummary: SyncBookSummary)
    fun confirmExisting(remoteSummary: SyncBookSummary) {}
    fun applyRemoteDelete(documentId: String)
    fun preserveConflictBranch(local: SyncBookSummary, remote: SyncBookSummary, remoteBytes: ByteArray)
}

class SyncEngine(private val transport: SyncTransport) {
    fun reconcile(store: LocalSyncStore): SyncRunResult {
        val local = store.listLocalSummaries()
        val remote = transport.fetchIndex()
        val actions = SyncProtocol.reconcileSyncIndex(local, remote)
        var pulled = 0
        var pushed = 0
        var deletedLocal = 0
        var deletedRemote = 0
        var conflicts = 0
        var skipped = 0

        for (action in actions) {
            when (action.kind) {
                SyncActionKind.SKIP -> {
                    val r=action.remote
                    if(r!=null && !r.deleted && action.local?.manifestSha256==r.manifestSha256) store.confirmExisting(r)
                    skipped++
                }
                SyncActionKind.PULL -> {
                    val r = action.remote ?: continue
                    val bytes = transport.downloadBook(r.documentId, r.manifestSha256)
                    store.applyPulledBook(r, bytes)
                    pulled++
                }
                SyncActionKind.PUSH -> {
                    val l = action.local ?: continue
                    val bytes = store.readLocalBookBytes(l.documentId) ?: continue
                    val saved = transport.uploadBook(l.documentId, bytes)
                    store.markLocalSynced(l.documentId, saved)
                    pushed++
                }
                SyncActionKind.DELETE_LOCAL -> {
                    store.applyRemoteDelete(action.documentId)
                    deletedLocal++
                }
                SyncActionKind.DELETE_REMOTE -> {
                    if (transport.deleteBook(action.documentId)) deletedRemote++
                }
                SyncActionKind.CONFLICT -> {
                    val l = action.local ?: continue
                    val r = action.remote ?: continue
                    val remoteBytes = transport.downloadBook(r.documentId, r.manifestSha256)
                    store.preserveConflictBranch(l, r, remoteBytes)
                    conflicts++
                }
            }
        }
        return SyncRunResult(pulled, pushed, deletedLocal, deletedRemote, conflicts, skipped)
    }
}
