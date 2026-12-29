package cn.meridian.pocket

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.*
import java.util.Locale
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
    var relayProvider: () -> TileRelaySource? = { null },
    private val relayAllowed: () -> Boolean = { false }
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
    var bytesPerSec by mutableLongStateOf(0L); private set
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

    private fun postCurrent(seq: Int, update: () -> Unit) {
        ui.post { if (queueSeq.get() == seq) update() }
    }

    private fun resetTransfer() {
        received = 0L
        total = -1L
        bytesPerSec = 0L
    }

    private fun applyTransfer(snapshot: RoadTransferSnapshot) {
        received = snapshot.received
        total = snapshot.total
        bytesPerSec = snapshot.bytesPerSec
    }

    private fun job(label: String, task: (Int) -> String) {
        if (active.isNotEmpty()) return
        val seq = queueSeq.incrementAndGet()
        val started = SystemClock.elapsedRealtime()
        active = label; autoMode = false; queueIndex = 0; queueCount = 0; feedback = ""
        resetTransfer()
        executor.execute {
            if (queueSeq.get() != seq) return@execute
            val done = try {
                task(seq).also {
                    Log.i(TAG, "offline data success bytes=${store.usageBytes()} elapsedMs=${SystemClock.elapsedRealtime() - started}")
                }
            } catch (e: Exception) {
                Log.w(TAG, "offline data failed reason=${roadFailureReason(e)}")
                roadFailureMessage(e)
            }
            postCurrent(seq) {
                OfflineDownloadService.finish(this)
                sync(); feedback = done; active = ""; bytesPerSec = 0L
            }
        }
    }

    fun importFrom(uri: Uri) = job("校验文件") { seq ->
        val name = fileLabel(context, uri)
        val length = context.contentResolver.openInputStream(uri)?.use { input ->
            store.importTile(name, input) { queueSeq.get() == seq }
        } ?: error("文件读取失败")
        "已导入离线数据 · ${bytesLabel(length)}"
    }

    fun remove(name: String) = job("清理离线数据") {
        if (store.remove(name)) "已移除该离线数据" else "本机没有该文件"
    }

    fun download(name: String) {
        val relayOnly = !allowed()
        if (relayOnly && !canRelay()) {
            feedback = "离线或隐私保护开启，请从文件导入"
            return
        }
        if (active.isNotEmpty()) return
        val refresh = store.has(name)
        fun status() = OfflineRouteState(OfflineStateKind.PREPARING,
            roads = OfflinePart("路网", received, total, bytesPerSec, stage = offlineAreaLabel(name)))
        job(name) { seq ->
            val meter = RoadTransferProgress(1)
            fun permit() = queueSeq.get() == seq && (if (relayOnly) canRelay() else allowed())
            fun report(bytes: Long, size: Long, verified: Boolean = false) {
                val snapshot = meter.update(0, bytes, size, SystemClock.elapsedRealtime(), verified) ?: return
                postCurrent(seq) {
                    applyTransfer(snapshot)
                    OfflineDownloadService.progress(this, status())
                }
            }
            val length = store.download(name, ::permit, relay = ::authorizedRelay, relayOnly = relayOnly, refresh = refresh) { b, s ->
                report(b, s)
            }
            report(length, length, true)
            "已准备离线数据 · ${bytesLabel(length)}"
        }
        if (!OfflineDownloadService.begin(context, this, status(), ::stop)) feedback = "请在前台完成下载"
    }

    private fun authorizedRelay() = if (relayAllowed()) relayProvider() else null

    fun canRelay() = authorizedRelay() != null

    // Preserve callers that supplied every callback positionally before byte telemetry was added.
    fun ensureMissing(
        tiles: List<String>, protectedTiles: Set<String>, silent: Boolean, relayOnly: Boolean,
        onProgressPct: ((Int) -> Unit)?, onAllReady: () -> Unit, onFailed: (String) -> Unit
    ) = ensureMissing(tiles, protectedTiles, silent, relayOnly, null, onProgressPct, onAllReady, onFailed)

    /**
     * Unified download queue:
     * - Concurrency 2 when paired desktop LAN relay is online (different tiles in parallel, per-tile locked)
     * - Concurrency 1 when pulling from remote brouter.de
     */
    fun ensureMissing(
        tiles: List<String>,
        protectedTiles: Set<String>,
        silent: Boolean = false,
        relayOnly: Boolean = false,
        onTransfer: ((Long, Long, Long) -> Unit)? = null,
        onProgressPct: ((Int) -> Unit)? = null,
        onAllReady: () -> Unit,
        onFailed: (String) -> Unit
    ) {
        if (active == "prewarm") stop()
        val requested = tiles.distinct()
        val seq = if (active.isEmpty()) queueSeq.incrementAndGet() else queueSeq.get()
        if (requested.any { !validTileName(it) }) {
            postCurrent(seq) { onFailed("离线区域无效，请重新选择路线") }
            return
        }
        val pending = requested.filterNot(store::has)
        if (pending.isEmpty()) {
            postCurrent(seq) {
                onTransfer?.invoke(0L, 0L, 0L)
                onProgressPct?.invoke(100)
                onAllReady()
            }
            return
        }
        val permitted = if (relayOnly) ::canRelay else allowed
        if (!permitted()) {
            postCurrent(seq) { onFailed(if (relayOnly) "请重新连接电脑后继续准备离线" else "当前无法联网，请检查网络和隐私设置") }
            return
        }
        if (active.isNotEmpty()) {
            postCurrent(seq) { onFailed("已在准备离线，请稍候") }
            return
        }

        val mySeq = seq
        val firstError = AtomicReference<String?>(null)
        val permit = { queueSeq.get() == mySeq && firstError.get() == null && permitted() }
        val protect = protectedTiles + requested
        val useLanParallel = canRelay() && pending.size > 1
        val meter = RoadTransferProgress(pending.size)
        autoMode = !silent; queueCount = pending.size; queueIndex = 1
        active = if (silent) "prewarm" else pending.first()
        feedback = ""
        resetTransfer()

        fun report(index: Int, bytes: Long, size: Long, verified: Boolean = false) {
            // Post under the same lock as the update so parallel callbacks cannot overtake one another.
            synchronized(meter) {
                if (queueSeq.get() != mySeq || firstError.get() != null) return
                val snapshot = meter.update(index, bytes, size, SystemClock.elapsedRealtime(), verified) ?: return
                postCurrent(mySeq) {
                    applyTransfer(snapshot)
                    queueIndex = (snapshot.completed + 1).coerceAtMost(pending.size)
                    if (!silent) active = pending[snapshot.activeIndex]
                    onTransfer?.invoke(snapshot.received, snapshot.total, snapshot.bytesPerSec)
                    onProgressPct?.invoke(snapshot.percent)
                }
            }
        }

        fun fetch(index: Int) {
            try {
                val length = store.download(pending[index], permit, protect, ::authorizedRelay, relayOnly) { bytes, size ->
                    report(index, bytes, size)
                }
                report(index, length, length, verified = true)
            } catch (e: Exception) {
                firstError.compareAndSet(null, roadFailureMessage(e))
                Log.w(TAG, "offline download failed reason=${roadFailureReason(e)}")
            }
        }

        executor.execute {
            if (queueSeq.get() != mySeq) return@execute
            val next = AtomicInteger()
            fun consume() {
                while (queueSeq.get() == mySeq && firstError.get() == null) {
                    val index = next.getAndIncrement()
                    if (index >= pending.size) break
                    fetch(index)
                }
            }
            if (useLanParallel) {
                val worker = Executors.newSingleThreadExecutor()
                try {
                    val other = worker.submit { consume() }
                    consume()
                    other.get()
                } catch (e: Exception) {
                    firstError.compareAndSet(null, roadFailureMessage(e))
                } finally {
                    worker.shutdownNow()
                }
            } else consume()

            val err = firstError.get()
            postCurrent(mySeq) {
                sync(); active = ""; autoMode = false; queueIndex = 0; queueCount = 0; bytesPerSec = 0L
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

    fun stopDownloads() {
        if (queueCount > 0 || validTileName(active)) stop()
    }

    fun stop() {
        val stopped = queueSeq.incrementAndGet()
        store.cancel()
        fun clear() {
            OfflineDownloadService.finish(this)
            sync()
            active = ""; autoMode = false; queueIndex = 0; queueCount = 0
            resetTransfer()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) clear() else postCurrent(stopped, ::clear)
    }
    fun close() { stop(); executor.shutdownNow(); ui.removeCallbacksAndMessages(null) }
}
