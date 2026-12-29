package cn.meridian.pocket

import android.content.Context
import android.util.AtomicFile
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File

internal data class UploadEntry(
    val upload: String? = null,
    val activity: String? = null,
    val sending: Boolean = false,
    val error: String? = null
)
internal enum class UploadMode { SINGLE, BATCH, AUTO, RESUME }

internal fun stravaDuplicate(error: String): String? {
    val suffix = Regex("""\bduplicate of activity\b([\s\S]*)""", RegexOption.IGNORE_CASE)
        .find(error)?.groupValues?.get(1) ?: return null
    val link = Regex("""/activities/(\d+)\b""").find(suffix)?.groupValues?.get(1)
    val plain = Regex("""^[\s:#]*(\d+)\b""").find(suffix.replace(Regex("<[^>]+>|&nbsp;"), " "))?.groupValues?.get(1)
    return (link ?: plain).stravaId()
}

private fun parseUpload(response: Response): UploadEntry = response.use {
    if (it.code == 429 || it.code >= 500) stravaCheck(it.code)
    val data = JsonParser.parseString(it.body?.string()).asJsonObject
    val error = data.textOrNull("error") ?: data.textOrNull("message").orEmpty()
    val duplicate = stravaDuplicate(error)
    if (duplicate != null) return UploadEntry(activity = duplicate)
    stravaCheck(it.code)
    if (error.isNotEmpty()) return UploadEntry(error = "Strava 未接受此记录，请检查文件或重复活动")
    val activity = data.textOrNull("activity_id").stravaId()
    if (activity != null) return UploadEntry(activity = activity)
    val upload = data.textOrNull("id_str").stravaId() ?: data.textOrNull("id").stravaId()
        ?: throw StravaProblem("未取得有效上传编号")
    UploadEntry(upload = upload)
}

internal fun localUploads(context: Context, auth: StravaAuth): StravaUploads {
    val file = AtomicFile(File(context.noBackupFilesDir, "strava-uploads.json"))
    val gson = Gson()
    val type = object : TypeToken<MutableMap<String, UploadEntry>>() {}.type
    val ledger: MutableMap<String, UploadEntry> = try {
        if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists())
            requireNotNull(gson.fromJson(String(file.readFully(), Charsets.UTF_8), type))
        else mutableMapOf()
    } catch (_: Exception) { throw StravaProblem("无法读取上传记录，已暂停同步") }
    return StravaUploads(auth, ledger, { state ->
        try { file.replace(gson.toJson(state).toByteArray()) }
        catch (_: Exception) { throw StravaProblem("无法保存上传记录，请检查设备存储") }
    })
}

internal class StravaUploads(
    private val auth: StravaAuth, private val ledger: MutableMap<String, UploadEntry>,
    private val save: (Map<String, UploadEntry>) -> Unit,
    private val file: (MeridianDb.RideRow) -> StravaRideFile = ::originalRide
) {
    fun snapshot(athlete: String): Map<String, UploadEntry> =
        ledger.filterKeys { it.startsWith("$athlete/") }.mapKeys { it.key.substringAfter('/') }

    @Synchronized fun run(rows: List<MeridianDb.RideRow>, mode: UploadMode, changed: () -> Unit = {}) {
        val account = auth.current()?.grant
        if (mode == UploadMode.AUTO && account?.automatic != true) return
        if (account == null || "activity:write" !in account.scopes) {
            if (mode == UploadMode.RESUME) return
            throw StravaProblem("请先授权上传骑行记录")
        }
        val athlete = account.athlete
        for (row in rows) {
            if (Thread.currentThread().isInterrupted) return
            if (row.deletedAtMs != null || row.startTimeMs <= 0L || row.rawSha256.isBlank()) continue
            val key = "$athlete/" + row.rawSha256
            val old = ledger[key]
            if (old?.activity != null || (old?.sending == true && mode != UploadMode.SINGLE) ||
                (mode == UploadMode.RESUME && old?.upload == null)) continue
            if (auth.current()?.grant?.athlete != athlete) return
            upload(athlete, key, row)
            changed()
            if (ledger[key]?.error?.contains("请求过于频繁") == true) break
        }
    }

    private fun upload(owner: String, key: String, row: MeridianDb.RideRow) {
        var pending = ledger[key]?.upload
        var sending = false
        fun persist(entry: UploadEntry) {
            ledger[key] = entry
            save(ledger)
        }
        try {
            if (pending == null) {
                val ride = file(row)
                val mime = if (ride.format == "fit") "application/octet-stream" else "application/gpx+xml"
                val form = MultipartBody.Builder().setType(MultipartBody.FORM)
                    .addFormDataPart("data_type", ride.format)
                    .addFormDataPart("external_id", row.rawSha256)
                    .addFormDataPart("file", "ride." + ride.format, ride.bytes.toRequestBody(mime.toMediaType())).build()
                // A token exchange can fail before any ride data leaves the device.
                val response = auth.api(owner, "/uploads", form) { posting ->
                    persist(UploadEntry(sending = posting))
                    sending = posting
                }
                if (response.code in 400..499) sending = false
                val item = parseUpload(response)
                sending = false
                pending = item.upload
                persist(item)
                if (pending == null) return
            }
            repeat(15) { index ->
                Thread.sleep(if (index < 4) 1200 else 3000)
                val item = parseUpload(auth.api(owner, "/uploads/$pending"))
                if (item.activity != null || item.error != null) return persist(item)
            }
            persist(UploadEntry(upload = pending, error = "Strava 仍在处理，请稍后查询"))
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: Exception) {
            persist(UploadEntry(upload = pending, sending = sending, error = e.stravaReason()))
        }
    }
}
