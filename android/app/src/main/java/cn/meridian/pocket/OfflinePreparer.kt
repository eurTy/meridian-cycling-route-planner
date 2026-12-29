package cn.meridian.pocket

import android.content.Context
import android.os.SystemClock
import java.io.File

class OfflinePreparer(
    private val context: Context,
    private val library: RoadLibrary,
    loadBaseStyleText: (String) -> String,
    private val onStateChanged: (OfflineRouteState) -> Unit
) {
    private val maps = OfflineMapQueue(context, loadBaseStyleText)
    private val prefs = context.getSharedPreferences("offline-jobs", Context.MODE_PRIVATE)
    private var last = OfflineRouteState()
    private var generation = 0L
    private var activeSource = OfflineSource.NONE
    private var cellularKey = ""
    private var roadsOnly = false
    private var background = false
    private var visible = true
    private var transferring = false
    private var activeNodes = emptyList<Place>()
    private var activeNames = emptyList<String>()
    private var intent = OfflineIntent.AUTO
    val cachedMapBytes get() = maps.cachedMapBytes
    val localOfflineStyleUri get() = maps.localOfflineStyleUri
    fun hasCachedOfflineStyle() = maps.hasCachedOfflineStyle()
    fun writeCanonicalOsmStyleFile() = maps.writeCanonicalOsmStyleFile()
    fun hasOfflineMapFor(nodes: List<Place>) = maps.hasMap(computeOfflineRouteKey(nodes))

    private fun emit(state: OfflineRouteState) {
        if (state == last) return
        last = state
        if (state.kind == OfflineStateKind.PREPARING) {
            OfflineDownloadService.progress(this, state)
        } else {
            background = false
            transferring = false
            OfflineDownloadService.finish(this)
        }
        if (state.kind == OfflineStateKind.READY) {
            prefs.edit().remove(state.routeKey).apply()
            cellularKey = ""
        }
        onStateChanged(state)
    }

    private fun interrupt() {
        generation++
        maps.cancel()
        if (library.active == "prewarm" || library.autoMode) library.stop()
        activeSource = OfflineSource.NONE
        transferring = false
        background = false
        OfflineDownloadService.finish(this)
    }

    fun reset() {
        interrupt()
        cellularKey = ""
        activeNodes = emptyList()
        activeNames = emptyList()
        emit(OfflineRouteState())
    }

    fun pause() {
        hold(OfflineStateKind.PAUSED, "已暂停，继续时复用本机数据")
    }

    private fun localRoads(): OfflinePart {
        val installed = library.store.installed().filterKeys { it in activeNames && library.store.has(it) }
        return offlineRoadProgress(activeNames, installed) { name ->
            runCatching { File(OfflineAssets.root(context), "segments4/$name.part").length() }.getOrDefault(0L)
        }
    }

    private fun hold(kind: OfflineStateKind, reason: String) {
        val key = last.routeKey
        if (key.isEmpty() || last.kind != OfflineStateKind.PREPARING) return
        interrupt()
        val id = generation
        intent = when (kind) {
            OfflineStateKind.PAUSED -> OfflineIntent.PAUSE
            OfflineStateKind.NEXT_BATCH -> OfflineIntent.NEXT
            else -> intent.afterInterruption()
        }
        prefs.edit().putString(key, intent.value).apply()
        cellularKey = ""
        val roads = localRoads()
        fun report(verified: Boolean) {
            if (generation != id) return
            val saved = if (roadsOnly) OfflinePart("底图") else maps.lastVerified(key)
            emit(offlineSnapshot(key, roads, saved.copy(complete = verified && saved.complete), kind, reason))
        }
        report(false)
        // Stop the native observer first. Its live counters can include resources
        // that have not reached the database yet. Read inactive regions only.
        if (!roadsOnly && activeNodes.size >= 2) {
            maps.start(key, activeNodes, emptySet(), false, { _, _, _, _ -> report(false) }, { ok, _ -> report(ok) })
        }
    }

    private fun foregroundLost(reason: OfflineServiceLoss) {
        background = false
        if (!transferring || last.kind != OfflineStateKind.PREPARING) return
        if (visible) {
            emit(last.copy(foregroundOnly = true))
        } else {
            val message = if (reason == OfflineServiceLoss.TIMEOUT) "后台下载时间已到" else "系统限制了后台下载"
            hold(OfflineStateKind.INTERRUPTED, "$message，回到应用后继续")
        }
    }

    fun onBackground() {
        visible = false
        if (shouldInterruptOffline(visible, background, transferring)) foregroundLost(OfflineServiceLoss.RESTRICTED)
    }

    fun onForeground() {
        visible = true
        if (transferring && !background && last.kind == OfflineStateKind.PREPARING) {
            background = OfflineDownloadService.begin(context, this, last, ::pause, ::foregroundLost)
            emit(last.copy(foregroundOnly = !background))
        }
    }

    fun clearAllRegions(keys: Set<String>) {
        reset()
        maps.clearAllRegions(keys)
    }

    fun prepareRoute(
        nodes: List<Place>, protectedTiles: Set<String>, protectedRouteKeys: Set<String>,
        unmeteredWifi: Boolean, allowDownload: Boolean, allowRelay: Boolean,
        automatic: Boolean, manual: Boolean = false, metered: Boolean = false, restriction: String = "",
        missing: List<String> = emptyList(), resumeRouting: (() -> Unit)? = null
    ) {
        if (nodes.size < 2) return
        val key = computeOfflineRouteKey(nodes)
        val routing = resumeRouting != null
        val request = if (manual) OfflineIntent.REQUESTED else OfflineIntent.read(prefs.getString(key, null))
        val same = key == last.routeKey && routing == roadsOnly
        val waitForeground = !visible && same && last.kind == OfflineStateKind.INTERRUPTED
        val enabled = request.allowRoads(automatic, routing) && !waitForeground
        val source = offlineSource(unmeteredWifi || cellularKey == key || manual && metered,
            enabled && allowDownload, enabled && allowRelay)
        if (same && activeSource == source && last.kind == OfflineStateKind.PREPARING) return
        val names = (if (routing) missing else requiredTiles(nodes)).distinct()
        val cached = names.filter(library.store::has)
        val bytes = cached.sumOf { library.store.installed()[it] ?: 0L }
        val ready = names.isNotEmpty() && cached.size == names.size
        if (same && !manual && ready && !routing && last.kind == OfflineStateKind.READY && maps.hasMap(key)) return
        interrupt()
        intent = request
        if (manual) {
            prefs.edit().putString(key, request.value).apply()
            cellularKey = if (metered) key else ""
            maps.newBatch(key)
        }
        roadsOnly = routing
        activeNodes = nodes
        activeNames = names
        val id = generation
        activeSource = source
        var roads = localRoads()
        var map = if (routing) OfflinePart("底图") else maps.lastVerified(key).copy(complete = false)
        fun update(phase: OfflineStateKind, reason: String = "") {
            if (id != generation) return
            emit(offlineSnapshot(key, roads, map, phase, reason,
                phase == OfflineStateKind.PREPARING && transferring && !background))
        }
        fun waiting() {
            when {
                request == OfflineIntent.NEXT && roads.complete -> update(OfflineStateKind.NEXT_BATCH, OFFLINE_MORE)
                request == OfflineIntent.PAUSE -> update(OfflineStateKind.PAUSED, "已暂停，继续时复用本机数据")
                restriction.isNotBlank() -> update(OfflineStateKind.DEGRADED, restriction)
                waitForeground -> update(OfflineStateKind.INTERRUPTED, "系统中断了后台下载，回到应用后继续")
                roads.complete && !request.allowMap() -> update(OfflineStateKind.IDLE, "路网已就绪，点击准备沿线地图")
                !enabled -> update(OfflineStateKind.IDLE, "自动准备已关闭")
                !same && request.interrupted -> update(OfflineStateKind.INTERRUPTED, "上次下载中断，连接不限流量的 Wi-Fi 后继续")
                else -> update(OfflineStateKind.NEEDS_WIFI, "连接不限流量的 Wi-Fi 后继续")
            }
        }
        fun fail(reason: String) {
            roads = roads.copy(speed = 0)
            map = map.copy(speed = 0)
            if (reason == OFFLINE_MORE) {
                hold(OfflineStateKind.NEXT_BATCH, reason)
                return
            }
            update(if (reason.contains("空间")) OfflineStateKind.LOW_SPACE else OfflineStateKind.DEGRADED, reason)
        }
        fun startBackground(): Boolean {
            transferring = true
            // A killed process has no callback. Distinguish resumable work from
            // a user's explicit pause and preserve whether auto-download applied.
            prefs.edit().putString(key, request.afterInterruption().value).apply()
            if (!background) background = OfflineDownloadService.begin(context, this,
                offlineSnapshot(key, roads, map, OfflineStateKind.PREPARING), ::pause, ::foregroundLost)
            update(OfflineStateKind.PREPARING)
            if (shouldInterruptOffline(visible, background, transferring)) foregroundLost(OfflineServiceLoss.RESTRICTED)
            return id == generation
        }
        fun afterRoads() {
            if (id != generation) return
            if (routing) {
                update(OfflineStateKind.IDLE)
                resumeRouting?.invoke()
                return
            }
            val network = source == OfflineSource.NETWORK && request.allowMap()
            map = map.copy(stage = "检查本地缓存")
            if (network && !maps.hasMap(key)) {
                if (!startBackground()) return
            } else if (!network) waiting() else update(OfflineStateKind.PREPARING)
            var stamp = 0L
            var previous = 0L
            maps.start(key, nodes, protectedRouteKeys, network,
                progress = { received, count, total, stage ->
                    if (id == generation) {
                        val now = SystemClock.elapsedRealtime()
                        val elapsed = now - stamp
                        val speed = if (stamp == 0L) 0L else if (elapsed < 800) map.speed
                            else (received - previous).coerceAtLeast(0L) * 1000 / elapsed
                        if (stamp == 0L || elapsed >= 800) { stamp = now; previous = received }
                        map = OfflinePart("底图", received, count = count, expected = total, stage = stage, speed = speed)
                        if (network) update(OfflineStateKind.PREPARING) else waiting()
                    }
                },
                done = { ok, reason ->
                    if (id == generation) {
                        if (ok) {
                            map = map.copy(complete = true, speed = 0, stage = "已校验")
                            update(OfflineStateKind.READY)
                        } else if (!network) waiting()
                        else fail(reason.ifBlank { "底图未完成，可继续准备" })
                    }
                })
        }
        if (ready) return afterRoads()
        if (source == OfflineSource.NONE) {
            waiting()
            // A missing road file must not hide a partially cached map.
            if (!routing) maps.start(key, nodes, protectedRouteKeys, false,
                progress = { _, _, _, _ ->
                    if (id == generation) {
                        map = maps.lastVerified(key)
                        waiting()
                    }
                }, done = { _, _ -> })
            return
        }
        if (names.isEmpty()) return fail("无法确定所需路网，请检查路线")
        if (!startBackground()) return
        library.ensureMissing(names, protectedTiles + names, silent = !routing,
            relayOnly = source == OfflineSource.DESKTOP_ONLY,
            onTransfer = { received, total, speed ->
                if (id == generation) {
                    val done = names.count(library.store::has)
                    val stage = if (total > 0 && received >= total) "正在校验" else "已缓存 $done/${names.size} 区"
                    roads = offlineRoadTransfer(bytes, received, total, speed, stage)
                    update(OfflineStateKind.PREPARING)
                }
            },
            onAllReady = {
                if (id == generation) {
                    if (names.all(library.store::has)) {
                        val size = names.sumOf { library.sizes[it] ?: 0L }
                        roads = OfflinePart("路网", size, size, complete = true, stage = "已校验")
                        afterRoads()
                    } else fail("路网不完整，请检查可用空间")
                }
            },
            onFailed = { if (id == generation) fail(it) }
        )
    }
}
