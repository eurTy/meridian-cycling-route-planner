package cn.meridian.pocket

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.*
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

internal fun fileLabel(context: Context, uri: Uri): String {
    require(uri.scheme == "content" && uri.authority != context.packageName + ".files")
    return context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')
}

internal fun shouldPrewarmTilesOnWifi(
    enabled: Boolean,
    unmeteredWifi: Boolean,
    canDownload: Boolean,
    missingTiles: List<String>
): Boolean = enabled && unmeteredWifi && canDownload && missingTiles.isNotEmpty()

fun bytesLabel(n: Long): String = if (n < 0) "大小未知" else String.format(Locale.US, "%.1f MB", n / 1048576.0)

class RoadLibrary(
    private val context: Context,
    private val allowed: () -> Boolean,
    var relayProvider: () -> TileRelaySource? = { null }
) {
    val store = SegmentStore(OfflineAssets.root(context))
    private val ui = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2)
    private val queueSeq = AtomicInteger(0)
    var sizes by mutableStateOf(mapOf<String, Long>()); private set
    var limitMiB by mutableIntStateOf(store.limitMiB()); private set
    var usageBytes by mutableLongStateOf(0L); private set
    var active by mutableStateOf(""); private set
    var autoMode by mutableStateOf(false); private set
    var queueIndex by mutableIntStateOf(0); private set
    var queueCount by mutableIntStateOf(0); private set
    var received by mutableLongStateOf(0L); private set
    var total by mutableLongStateOf(-1L); private set
    var feedback by mutableStateOf(""); private set
    var visible by mutableStateOf(false)
    var tab by mutableIntStateOf(0)

    fun sync() {
        val map = store.installed()
        sizes = map
        usageBytes = map.values.sum()
        limitMiB = store.limitMiB()
    }

    fun setLimitMiB(miB: Int, protectedTiles: Set<String> = emptySet()) {
        limitMiB = miB
        executor.execute {
            val evicted = store.setLimitMiB(miB, protectedTiles)
            ui.post {
                sync()
                feedback = if (evicted > 0) "离线空间已满，已清理最久未用的路线" else "离线空间上限已设为 ${tileLimitLabel(store.limitMiB())}"
            }
        }
    }

    fun clearCache(protectedTiles: Set<String> = emptySet()) = job("清理离线数据") {
        val removed = store.clearAll(protectedTiles)
        if (removed > 0) "已清理 $removed 份离线数据" else "没有可清理的离线数据"
    }

    private fun job(label: String, task: () -> String) {
        if (active.isNotEmpty()) return
        val started = android.os.SystemClock.elapsedRealtime()
        active = label; autoMode = false; queueIndex = 0; queueCount = 0; feedback = ""; received = 0L; total = -1L
        executor.execute {
            val done = try {
                task().also {
                    Log.i(TAG, "offline data success bytes=${store.installed().values.sum()} elapsedMs=${android.os.SystemClock.elapsedRealtime() - started}")
                }
            } catch (e: Exception) {
                Log.w(TAG, "offline data failed type=${e.javaClass.simpleName}")
                when {
                    e is CancellationException || !allowed() -> "已暂停准备，可稍后继续"
                    e is LowStorageException -> "离线空间不足，请清理后重试"
                    e is IllegalArgumentException || e is IllegalStateException ->
                        e.message?.takeIf { it.length <= 85 && it.any { c -> c.code in 0x3400..0x9fff } } ?: "离线数据校验未通过"
                    else -> "离线准备未完成，在线时仍可正常使用"
                }
            }
            ui.post { sync(); feedback = done; active = ""; autoMode = false; queueIndex = 0; queueCount = 0 }
        }
    }

    fun importFrom(uri: Uri) = job("校验文件") {
        val name = fileLabel(context, uri)
        val length = context.contentResolver.openInputStream(uri)?.use { store.importTile(name, it) } ?: error("文件读取失败")
        "已导入离线数据 · ${bytesLabel(length)}"
    }

    fun remove(name: String) = job("清理离线数据") {
        if (store.remove(name)) "已移除该离线数据" else "本机没有该文件"
    }

    fun download(name: String) {
        if (!allowed()) {
            feedback = "离线或隐私保护开启，请从文件导入"
            return
        }
        job(name) {
            var last = 0L
            val length = store.download(name, allowed, relay = relayProvider) { bytes, size ->
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - last >= 180 || bytes == size) {
                    last = now
                    ui.post { received = bytes; total = size }
                }
            }
            "已准备离线数据 · ${bytesLabel(length)}"
        }
    }

    /**
     * Unified download queue:
     * - Concurrency 2 when paired desktop LAN relay is online (different tiles in parallel, per-tile locked)
     * - Concurrency 1 when pulling from remote brouter.de
     */
    fun ensureMissing(
        tiles: List<String>,
        protectedTiles: Set<String>,
        silent: Boolean = false,
        onProgressPct: ((Int) -> Unit)? = null,
        onAllReady: () -> Unit,
        onFailed: (String) -> Unit
    ) {
        val pending = tiles.distinct().filter { validTileName(it) && !store.has(it) }
        if (pending.isEmpty()) {
            ui.post {
                onProgressPct?.invoke(100)
                onAllReady()
            }
            return
        }
        if (!allowed()) {
            ui.post { onFailed("连上 Wi-Fi 后自动准备离线") }
            return
        }
        if (active.isNotEmpty()) {
            if (active == "prewarm") {
                stop()
            } else {
                ui.post { onFailed("已在准备离线，请稍候") }
                return
            }
        }
        val mySeq = queueSeq.incrementAndGet()
        val protect = protectedTiles + pending
        val useLanParallel = relayProvider() != null && pending.size > 1
        autoMode = !silent; queueCount = pending.size; queueIndex = 1
        active = if (silent) "prewarm" else pending.first()
        feedback = ""; received = 0L; total = -1L

        val completedCount = AtomicInteger(0)
        val firstError = AtomicReference<String?>(null)
        val lastReport = AtomicInteger(0)

        fun reportTileProgress(tileIdx: Int, bytes: Long, size: Long) {
            val done = completedCount.get()
            val curFrac = if (size > 0L) (bytes.toFloat() / size.toFloat()).coerceIn(0f, 1f) else 0f
            val overallPct = (((done + curFrac) / pending.size.toFloat()) * 100f).toInt().coerceIn(0, 99)
            val now = (android.os.SystemClock.elapsedRealtime() / 200L).toInt()
            if (now != lastReport.getAndSet(now) || bytes == size) {
                ui.post {
                    if (!silent) {
                        received = bytes
                        total = size
                        queueIndex = (tileIdx + 1).coerceAtMost(pending.size)
                    }
                    onProgressPct?.invoke(overallPct)
                }
            }
        }

        executor.execute {
            if (useLanParallel) {
                val workerPool = Executors.newFixedThreadPool(2)
                try {
                    val futures = pending.mapIndexed { idx, name ->
                        workerPool.submit {
                            if (firstError.get() != null) return@submit
                            try {
                                store.download(name, allowed, protect, relayProvider) { b, s ->
                                    reportTileProgress(idx, b, s)
                                }
                                completedCount.incrementAndGet()
                                Log.i(TAG, "lan relay tile ready=$name totalBytes=${store.usageBytes()}")
                            } catch (e: Exception) {
                                val msg = mapOfflineFailure(e)
                                firstError.compareAndSet(null, msg)
                                Log.w(TAG, "lan relay tile failed name=$name type=${e.javaClass.simpleName}")
                            }
                        }
                    }
                    futures.forEach { runCatching { it.get() } }
                } finally {
                    workerPool.shutdownNow()
                }
            } else {
                for ((idx, name) in pending.withIndex()) {
                    ui.post {
                        queueIndex = idx + 1
                        active = if (silent) "prewarm" else name
                        received = 0L; total = -1L
                    }
                    try {
                        store.download(name, allowed, protect, relayProvider) { b, s ->
                            reportTileProgress(idx, b, s)
                        }
                        completedCount.incrementAndGet()
                        Log.i(TAG, "${if (silent) "wifi prewarm" else "auto"} offline tile ready=$name totalBytes=${store.usageBytes()}")
                    } catch (e: Exception) {
                        firstError.compareAndSet(null, mapOfflineFailure(e))
                        Log.w(TAG, "${if (silent) "wifi prewarm" else "auto"} offline tile failed name=$name type=${e.javaClass.simpleName}")
                        break
                    }
                }
            }

            val err = firstError.get()
            ui.post {
                if (queueSeq.get() != mySeq) return@post
                sync(); active = ""; autoMode = false; queueIndex = 0; queueCount = 0
                if (err == null) {
                    onProgressPct?.invoke(100)
                    onAllReady()
                } else {
                    if (!silent) feedback = err
                    onFailed(err)
                }
            }
        }
    }

    private fun mapOfflineFailure(e: Exception): String = when {
        e is CancellationException -> "已暂停准备"
        e is LowStorageException -> "离线空间不足，请清理后重试"
        e is IllegalArgumentException || e is IllegalStateException ->
            e.message?.takeIf { it.length <= 85 && it.any { c -> c.code in 0x3400..0x9fff } } ?: "离线准备未完成，在线时仍可正常使用"
        else -> "离线准备未完成，在线时仍可正常使用"
    }

    fun stop() {
        queueSeq.incrementAndGet()
        store.cancel()
        if (active == "prewarm") {
            ui.post {
                if (active == "prewarm") {
                    active = ""; autoMode = false; queueIndex = 0; queueCount = 0
                }
            }
        }
    }
    fun close() { stop(); executor.shutdownNow(); ui.removeCallbacksAndMessages(null) }
}
