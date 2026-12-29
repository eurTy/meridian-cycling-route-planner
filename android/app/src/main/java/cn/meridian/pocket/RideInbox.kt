package cn.meridian.pocket

import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID

const val RIDE_RAW_RETENTION_MS: Long = 30L * 24L * 60L * 60L * 1000L

data class RemoteRideIndexEntry(
    val id: String,
    val rawSha256: String,
    val deleted: Boolean
)

sealed interface RideImportOutcome {
    data class Imported(val row: MeridianDb.RideRow) : RideImportOutcome
    data class Duplicate(val existing: MeridianDb.RideRow) : RideImportOutcome
    data class RouteInstead(val format: ExternalTrackFormat) : RideImportOutcome
    data class Rejected(val reason: String) : RideImportOutcome
}

data class RideSyncResult(
    val uploaded: Int,
    val markedSyncedFromIndex: Int,
    val failed: Int
)

interface RideLocalStore {
    fun listActive(): List<MeridianDb.RideRow>
    fun listAll(): List<MeridianDb.RideRow>
    fun upsert(row: MeridianDb.RideRow)
    fun setSyncState(id: String, state: String)
    fun clearRawPath(id: String)
    fun softDelete(id: String, nowMs: Long)
}

class RepositoryRideStore(private val repo: Repository) : RideLocalStore {
    override fun listActive(): List<MeridianDb.RideRow> = repo.activeRideMetadata()
    override fun listAll(): List<MeridianDb.RideRow> = repo.listAllRides()
    override fun upsert(row: MeridianDb.RideRow) = repo.upsertRide(row)
    override fun setSyncState(id: String, state: String) = repo.setRideSyncState(id, state)
    override fun clearRawPath(id: String) = repo.clearRideRawPath(id)
    override fun softDelete(id: String, nowMs: Long) = repo.softDeleteRide(id, nowMs)
}

/**
 * M4 ride inbox orchestrator:
 * - Ingests FIT/GPX/TCX files (<= 50 MB), auto-classifies ride vs route
 * - Enforces two-layer deduplication (exact raw SHA-256 + startTime±5s / duration±5s / distance±1%)
 * - One-way sync phone -> desktop over pinned HTTPS (desktop deletions never delete mobile rides)
 * - Cleans raw files only after syncState == "synced" for >= 30 days (keeps DB summary & polyline)
 */
class RideInbox(
    private val ridesDir: File,
    private val store: RideLocalStore,
    private val clientBuilder: (String) -> OkHttpClient = { sha ->
        SyncTls.buildPinnedClient(sha, timeoutSec = 20)
    }
) {
    fun ingestBytes(
        bytes: ByteArray,
        fileName: String,
        sourceApp: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): RideImportOutcome {
        if (bytes.isEmpty()) return RideImportOutcome.Rejected("文件为空")
        if (bytes.size.toLong() > MAX_RIDE_FILE_BYTES) {
            return RideImportOutcome.Rejected("文件超过 50 MB 上限")
        }

        val format = TrackParser.detectExternalFileFormat(bytes, fileName)
        if (format == ExternalTrackFormat.MERIDIAN) {
            return RideImportOutcome.RouteInstead(format)
        }
        if (format == ExternalTrackFormat.UNKNOWN) {
            return RideImportOutcome.Rejected("不支持的文件格式")
        }

        val parsed = runCatching {
            when (format) {
                ExternalTrackFormat.FIT -> TrackParser.parseFit(bytes)
                ExternalTrackFormat.GPX, ExternalTrackFormat.TCX -> TrackParser.parseXmlBytes(bytes, format)
                else -> error("unreachable")
            }
        }.getOrElse {
            return RideImportOutcome.Rejected("无法读取该轨迹文件")
        }

        if (parsed.pointCount == 0) {
            return RideImportOutcome.Rejected("文件中没有有效轨迹点")
        }

        // Tracks without monotonic timestamps are planning routes, not ride histories.
        if (!parsed.isRideHistory) {
            return RideImportOutcome.RouteInstead(format)
        }

        val candidateFp = RideFingerprint(
            rawSha256 = parsed.rawSha256,
            startTimeMs = parsed.startTimeMs,
            durationS = parsed.durationS,
            distanceM = parsed.distanceM
        )
        val duplicate = store.listActive().firstOrNull { existing ->
            TrackParser.matchesExistingRide(
                candidateFp,
                RideFingerprint(existing.rawSha256, existing.startTimeMs, existing.durationS, existing.distanceM)
            )
        }
        if (duplicate != null) {
            return RideImportOutcome.Duplicate(duplicate)
        }

        val id = "ride_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        ridesDir.mkdirs()
        val rawFile = File(ridesDir, "$id.${parsed.sourceFormat}")
        val tmp = File.createTempFile("ride-", ".tmp", ridesDir)
        try {
            tmp.outputStream().use {
                it.write(bytes)
                it.fd.sync()
            }
            check(tmp.renameTo(rawFile)) { "保存文件失败" }
        } finally {
            tmp.delete()
        }

        val row = MeridianDb.RideRow().apply {
            this.id = id
            this.rawSha256 = parsed.rawSha256
            this.startTimeMs = parsed.startTimeMs
            this.durationS = parsed.durationS
            this.distanceM = parsed.distanceM
            this.ascentM = parsed.ascentM
            this.sourceFormat = parsed.sourceFormat
            this.sourceApp = sourceApp
            this.rawPath = rawFile.absolutePath
            this.mapPolyline = parsed.previewPolyline
            this.previewPolyline = LibraryPreview.compact(parsed.previewPolyline)
            this.title = File(fileName).nameWithoutExtension.trim().take(96)
            this.syncState = "pending"
            this.importedAtMs = nowMs
            this.deletedAtMs = null
        }
        store.upsert(row)
        return RideImportOutcome.Imported(row)
    }

    /** Deletes raw files only when synced for >= 30 days; preserves DB summary & previewPolyline. */
    fun pruneOldSyncedRawFiles(nowMs: Long = System.currentTimeMillis()): Int {
        var removed = 0
        for (row in store.listAll()) {
            if (row.syncState != "synced") continue
            if (row.rawPath.isBlank()) continue
            val ageMs = nowMs - row.importedAtMs
            if (ageMs < RIDE_RAW_RETENTION_MS) continue
            val f = File(row.rawPath)
            if (f.exists() && f.isFile) {
                f.delete()
                removed++
            }
            store.clearRawPath(row.id)
        }
        return removed
    }

    fun deleteRide(row: MeridianDb.RideRow, nowMs: Long = System.currentTimeMillis()) {
        if (row.rawPath.isNotBlank()) {
            runCatching { File(row.rawPath).delete() }
            store.clearRawPath(row.id)
        }
        store.softDelete(row.id, nowMs)
    }

    /**
     * One-way sync (phone -> desktop) over pinned HTTPS.
     * Desktop `deleted: true` entries NEVER delete mobile rides.
     */
    fun syncPendingToDesktop(
        host: String,
        port: Int,
        authToken: String,
        certSha256: String
    ): RideSyncResult {
        val pending = store.listActive().filter { it.syncState != "synced" }
        if (pending.isEmpty()) return RideSyncResult(0, 0, 0)

        val client = clientBuilder(certSha256)
        val baseUrl = "https://$host:$port"
        val remoteBySha = fetchRemoteIndex(client, baseUrl, authToken)

        var uploaded = 0
        var marked = 0
        var failed = 0

        for (row in pending) {
            val sha = row.rawSha256.lowercase(Locale.US)
            if (sha in remoteBySha) {
                store.setSyncState(row.id, "synced")
                marked++
                continue
            }
            val rawFile = File(row.rawPath)
            if (row.rawPath.isBlank() || !rawFile.isFile) {
                store.setSyncState(row.id, "failed")
                failed++
                continue
            }
            val ok = runCatching {
                val req = Request.Builder()
                    .url("$baseUrl/api/v1/rides/${row.id}")
                    .header("Authorization", "Bearer $authToken")
                    .header("X-Meridian-Format", row.sourceFormat)
                    .header("X-Meridian-Sha256", sha)
                    .put(rawFile.asRequestBody("application/octet-stream".toMediaType()))
                    .build()
                client.newCall(req).execute().use { res ->
                    if (res.code == 401) throw SyncUnauthorizedException()
                    if (!res.isSuccessful) throw IOException("upload status ${res.code}")
                }
            }.onFailure { err ->
                if (err is SyncUnauthorizedException) throw err
            }.isSuccess

            if (ok) {
                store.setSyncState(row.id, "synced")
                uploaded++
            } else {
                store.setSyncState(row.id, "failed")
                failed++
            }
        }

        pruneOldSyncedRawFiles()
        return RideSyncResult(uploaded, marked, failed)
    }

    private fun fetchRemoteIndex(client: OkHttpClient, baseUrl: String, authToken: String): Set<String> {
        val req = Request.Builder()
            .url("$baseUrl/api/v1/rides/index")
            .header("Authorization", "Bearer $authToken")
            .get()
            .build()
        return client.newCall(req).execute().use { res ->
            if (res.code == 401) throw SyncUnauthorizedException()
            if (!res.isSuccessful) throw IOException("ride index status ${res.code}")
            val body = res.body?.string().orEmpty()
            val arr = runCatching {
                JsonParser.parseString(body).asJsonObject.getAsJsonArray("rides")
            }.getOrNull() ?: return@use emptySet()
            arr.mapNotNull { el ->
                runCatching { el.asJsonObject.get("rawSha256")?.asString?.lowercase(Locale.US) }.getOrNull()
            }.toSet()
        }
    }
}

fun formatRideToastSummary(count: Int, totalDistanceM: Double): String {
    val km = String.format(Locale.US, "%.1f", totalDistanceM / 1000.0)
    return "已收到 $count 条骑行记录 · $km km"
}

fun formatRideDuration(seconds: Int): String {
    val s = seconds.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    return if (h > 0) "${h}h ${m}m" else "${m} 分钟"
}
