package cn.meridian.pocket

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.JsonParser
import okhttp3.Request
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

// ── Android Orchestrator (multi-path discovery + pinned status probe + WS) ─

private const val UDP_PROBE_QUERY = "MRDN?v1"
private const val PROBE_TIMEOUT_MS = 2500L
private const val SCAN_FALLBACK_DELAY_MS = 5000L
private const val SCAN_COOLDOWN_MS = 5L * 60_000L
private const val SCAN_CONNECT_TIMEOUT_MS = 400
private const val BACKGROUND_STOP_DELAY_MS = 60_000L
private const val SCAN_CONCURRENCY = 32

class SyncLink(
    private val context: Context,
    private val onStateChanged: (LinkState) -> Unit,
    private val onEndpointVerified: (host: String, port: Int) -> Unit,
    private val onUnauthorized: () -> Unit,
    private val onHandoff: (SyncHandoffEvent) -> Unit,
    private val onStravaApp: (String, String) -> Unit = { _, _ -> },
    private val onIndexChanged: () -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private val probePool = Executors.newCachedThreadPool()
    private val scanPool = Executors.newFixedThreadPool(SCAN_CONCURRENCY)
    private val lock = Any()

    @Volatile private var snapshot = MachineSnapshot()
    @Volatile private var desktop: PairedDesktop? = null
    @Volatile private var activeDiscoveryGen = AtomicInteger(0)
    @Volatile private var disposed = false
    @Volatile private var lastScanAtMs = 0L
    @Volatile private var inForeground = true
    @Volatile private var wsClient: SyncWebSocketClient? = null
    @Volatile private var nsdDiscovery: SyncDiscovery? = null
    private var retryFuture: ScheduledFuture<*>? = null
    private var scanFuture: ScheduledFuture<*>? = null
    private var bgFuture: ScheduledFuture<*>? = null
    private var networkRegistered = false

    val state: LinkState get() = snapshot.state

    val activeEndpoint: Pair<String, Int>?
        get() = when (val s = snapshot.state) {
            is LinkState.Online -> s.host to s.port
            is LinkState.Connecting -> s.host to s.port
            is LinkState.Syncing -> {
                val h = snapshot.lastOnlineHost
                val p = snapshot.lastOnlinePort
                if (h != null && p != null) h to p else null
            }
            else -> desktop?.let { d ->
                val h = d.lastGoodHost?.takeIf { it.isNotBlank() }
                val p = d.lastPort ?: d.port
                if (h != null && p in 1..65535) h to p else null
            }
        }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (!disposed) dispatch(LinkEvent.NetworkAvailable)
        }

        override fun onLost(network: Network) {
            if (!disposed && !hasActiveNetwork()) dispatch(LinkEvent.NetworkLost)
        }
    }

    fun start(paired: PairedDesktop?) {
        ensureNetworkCallback()
        desktop = paired
        if (paired == null) {
            stopRuntime()
            setSnapshot(MachineSnapshot(LinkState.Unpaired))
            return
        }
        val next = LinkMachine.reduce(snapshot, LinkEvent.Paired, System.currentTimeMillis())
        setSnapshot(next)
        if (!hasActiveNetwork()) {
            dispatch(LinkEvent.NetworkLost)
        } else {
            beginDiscovery(paired)
        }
    }

    fun updateDesktop(paired: PairedDesktop) {
        desktop = paired
        if (snapshot.state is LinkState.NeedsRepair) return
        dispatch(LinkEvent.Foreground)
    }

    fun detachUnpaired() {
        desktop = null
        stopRuntime()
        setSnapshot(MachineSnapshot(LinkState.Unpaired))
    }

    fun notifySyncStart() {
        dispatch(LinkEvent.SyncStart)
    }

    fun notifySyncEnd() {
        dispatch(LinkEvent.SyncEnd)
    }

    fun onForeground() {
        inForeground = true
        bgFuture?.cancel(false)
        bgFuture = null
        if (desktop == null) return
        dispatch(LinkEvent.Foreground)
    }

    fun onBackground() {
        inForeground = false
        bgFuture?.cancel(false)
        bgFuture = scheduler.schedule({
            if (!disposed && !inForeground && desktop != null) {
                dispatch(LinkEvent.Background)
            }
        }, BACKGROUND_STOP_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    fun close() {
        disposed = true
        stopRuntime()
        bgFuture?.cancel(false)
        if (networkRegistered) {
            runCatching { cm.unregisterNetworkCallback(networkCallback) }
            networkRegistered = false
        }
        scheduler.shutdownNow()
        probePool.shutdownNow()
        scanPool.shutdownNow()
    }

    private fun ensureNetworkCallback() {
        if (networkRegistered) return
        runCatching {
            cm.registerDefaultNetworkCallback(networkCallback)
            networkRegistered = true
        }
    }

    private fun hasActiveNetwork(): Boolean {
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    private fun isWifiActive(): Boolean {
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    fun notifyUnauthorized() {
        dispatch(LinkEvent.Unauthorized)
    }

    private fun dispatch(event: LinkEvent) {
        val d = desktop
        val now = System.currentTimeMillis()
        val prev: MachineSnapshot
        val next: MachineSnapshot
        synchronized(lock) {
            prev = snapshot
            next = LinkMachine.reduce(prev, event, now)
            snapshot = next
        }

        if (next.state != prev.state) {
            mainHandler.post { if (!disposed) onStateChanged(next.state) }
        }

        if (event is LinkEvent.Unauthorized && next.state is LinkState.NeedsRepair) {
            stopRuntime()
            mainHandler.post { if (!disposed) onUnauthorized() }
            return
        }

        when (val s = next.state) {
            is LinkState.Searching -> {
                if (prev.state !is LinkState.Searching && d != null) {
                    beginDiscovery(d)
                }
            }
            is LinkState.Connecting -> {
                if (prev.state != s && d != null) {
                    cancelDiscoveryOnly()
                    connectWebSocket(d, s.host, s.port)
                }
            }
            is LinkState.Offline -> {
                if (prev.state !is LinkState.Offline) {
                    stopRuntime()
                }
                if (s.reason == OfflineReason.NOT_FOUND && s.nextRetryAtMs < Long.MAX_VALUE) {
                    val delay = (s.nextRetryAtMs - now).coerceAtLeast(0L)
                    scheduleRetry(delay)
                } else {
                    retryFuture?.cancel(false)
                }
            }
            is LinkState.Unpaired, is LinkState.NeedsRepair -> stopRuntime()
            is LinkState.Online, is LinkState.Syncing -> Unit
        }
    }

    private fun setSnapshot(next: MachineSnapshot) {
        synchronized(lock) { snapshot = next }
        mainHandler.post { if (!disposed) onStateChanged(next.state) }
    }

    private fun scheduleRetry(delayMs: Long) {
        retryFuture?.cancel(false)
        retryFuture = scheduler.schedule({
            if (!disposed) dispatch(LinkEvent.Tick(System.currentTimeMillis()))
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun cancelDiscoveryOnly() {
        activeDiscoveryGen.incrementAndGet()
        scanFuture?.cancel(false)
        scanFuture = null
        nsdDiscovery?.stop()
        nsdDiscovery = null
    }

    private fun stopRuntime() {
        cancelDiscoveryOnly()
        retryFuture?.cancel(false)
        retryFuture = null
        wsClient?.close()
        wsClient = null
    }

    private fun connectWebSocket(paired: PairedDesktop, host: String, port: Int) {
        wsClient?.close()
        val client = SyncWebSocketClient(
            desktop = paired,
            onOpen = { dispatch(LinkEvent.WsOpen) },
            onClosed = { dispatch(LinkEvent.WsClosed) },
            onUnauthorized = { dispatch(LinkEvent.Unauthorized) },
            onStravaApp = { key -> mainHandler.post {
                if (!disposed && paired.deviceId == desktop?.deviceId) onStravaApp(paired.deviceId, key)
            } },
            onHandoff = { ev -> mainHandler.post { if (!disposed) onHandoff(ev) } },
            onIndexChanged = { mainHandler.post { if (!disposed) onIndexChanged() } }
        )
        wsClient = client
        client.connect(host, port)
    }

    private fun beginDiscovery(paired: PairedDesktop) {
        cancelDiscoveryOnly()
        val gen = activeDiscoveryGen.get()
        val won = AtomicBoolean(false)
        val probeClient = SyncTls.buildPinnedClient(paired.certSha256, timeoutSec = 3)
        val tested = java.util.Collections.synchronizedSet(mutableSetOf<String>())

        fun tryCandidate(hostRaw: String, port: Int) {
            val host = hostRaw.trim()
            if (host.isEmpty() || port !in 1..65535) return
            if (won.get() || activeDiscoveryGen.get() != gen || disposed) return
            val key = "$host:$port"
            if (!tested.add(key)) return
            dispatch(LinkEvent.CandidateFound(host, port))
            probePool.execute {
                if (won.get() || activeDiscoveryGen.get() != gen || disposed) return@execute
                when (probeStatus(probeClient, paired, host, port)) {
                    ProbeResult.OK -> {
                        if (won.compareAndSet(false, true) && activeDiscoveryGen.get() == gen && !disposed) {
                            desktop = paired.copy(lastGoodHost = host, lastPort = port)
                            mainHandler.post { if (!disposed) onEndpointVerified(host, port) }
                            dispatch(LinkEvent.ProbeOk(host, port))
                        }
                    }
                    ProbeResult.UNAUTHORIZED -> {
                        if (won.compareAndSet(false, true) && activeDiscoveryGen.get() == gen && !disposed) {
                            dispatch(LinkEvent.Unauthorized)
                        }
                    }
                    ProbeResult.FAIL -> Unit
                }
            }
        }

        val initialPort = paired.lastPort ?: paired.port
        val seedCandidates = buildList {
            paired.lastGoodHost?.takeIf { it.isNotBlank() }?.let { add(it to initialPort) }
            parseManualHostSpec(paired.staticHost, initialPort)?.let(::add)
            paired.hosts.forEach { add(it to paired.port) }
        }.distinct()
        seedCandidates.forEach { (h, p) -> tryCandidate(h, p) }

        // UDP 48450 active probe (with MulticastLock wrapped safely).
        probePool.execute {
            val found = probeUdpDiscovery(paired.deviceId)
            found.forEach { (h, p) -> tryCandidate(h, p) }
        }

        // NsdManager discovery (mDNS).
        nsdDiscovery = SyncDiscovery(context, { paired.deviceId }) { host, port ->
            tryCandidate(host, port)
        }.also { it.start() }

        // Fallback: /24 Wi-Fi subnet scan after 5 s if still unverified (5 min cooldown).
        scanFuture = scheduler.schedule({
            if (won.get() || activeDiscoveryGen.get() != gen || disposed) return@schedule
            val now = System.currentTimeMillis()
            if (isWifiActive() && now - lastScanAtMs >= SCAN_COOLDOWN_MS) {
                lastScanAtMs = now
                val localInfo = findLocalIpv4AndPrefix()
                if (localInfo != null) {
                    val (localIp, prefix) = localInfo
                    val hosts = generateSubnetCandidates(localIp, prefix)
                    val ports = buildList {
                        paired.lastPort?.takeIf { it in 1..65535 }?.let(::add)
                        addAll(SYNC_DEFAULT_PORTS)
                    }.distinct()
                    runSubnetScan(hosts, ports, gen, won, ::tryCandidate)
                }
            }
            if (!won.get() && activeDiscoveryGen.get() == gen && !disposed) {
                scheduler.schedule({
                    if (!won.get() && activeDiscoveryGen.get() == gen && !disposed) {
                        dispatch(LinkEvent.ProbeFail)
                    }
                }, PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
        }, SCAN_FALLBACK_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    private fun runSubnetScan(
        hosts: List<String>,
        ports: List<Int>,
        gen: Int,
        won: AtomicBoolean,
        onCandidate: (String, Int) -> Unit
    ) {
        for (host in hosts) {
            if (won.get() || activeDiscoveryGen.get() != gen || disposed) break
            scanPool.execute {
                if (won.get() || activeDiscoveryGen.get() != gen || disposed) return@execute
                for (port in ports) {
                    if (won.get() || activeDiscoveryGen.get() != gen || disposed) return@execute
                    val open = runCatching {
                        Socket().use { sock ->
                            sock.connect(InetSocketAddress(host, port), SCAN_CONNECT_TIMEOUT_MS)
                            true
                        }
                    }.getOrDefault(false)
                    if (open) {
                        onCandidate(host, port)
                        return@execute
                    }
                }
            }
        }
    }

    private enum class ProbeResult { OK, UNAUTHORIZED, FAIL }

    private fun probeStatus(
        client: okhttp3.OkHttpClient,
        paired: PairedDesktop,
        host: String,
        port: Int
    ): ProbeResult {
        return try {
            val req = Request.Builder()
                .url("https://$host:$port/api/v1/status")
                .header("Authorization", "Bearer ${paired.authToken}")
                .get()
                .build()
            client.newCall(req).execute().use { res ->
                when (res.code) {
                    401 -> ProbeResult.UNAUTHORIZED
                    in 200..299 -> {
                        val obj = JsonParser.parseString(res.body?.string().orEmpty()).asJsonObject
                        val id = obj.get("deviceId")?.asString
                        if (id == paired.deviceId) ProbeResult.OK else ProbeResult.FAIL
                    }
                    else -> ProbeResult.FAIL
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "sync probe skipped: ${e.javaClass.simpleName}")
            ProbeResult.FAIL
        }
    }

    private fun findLocalIpv4AndPrefix(): Pair<String, Int>? {
        val net = cm.activeNetwork ?: return null
        val lp = cm.getLinkProperties(net) ?: return null
        val linkAddr = lp.linkAddresses.firstOrNull {
            val addr = it.address
            addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress
        } ?: return null
        val ip = linkAddr.address.hostAddress ?: return null
        return ip to linkAddr.prefixLength
    }

    private fun probeUdpDiscovery(targetDeviceId: String): List<Pair<String, Int>> {
        val found = mutableListOf<Pair<String, Int>>()
        var lockHeld: WifiManager.MulticastLock? = null
        try {
            runCatching {
                lockHeld = wifi?.createMulticastLock("meridian-udp-probe")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
            DatagramSocket().use { sock ->
                sock.broadcast = true
                sock.soTimeout = 1500
                val query = UDP_PROBE_QUERY.toByteArray(StandardCharsets.US_ASCII)
                val targets = mutableSetOf("255.255.255.255")
                findLocalIpv4AndPrefix()?.let { (ip, _) ->
                    val dot = ip.lastIndexOf('.')
                    if (dot > 0) targets.add(ip.substring(0, dot) + ".255")
                }
                for (t in targets) {
                    runCatching {
                        val addr = InetAddress.getByName(t)
                        sock.send(DatagramPacket(query, query.size, addr, SYNC_UDP_PORT))
                    }
                }
                val deadline = System.currentTimeMillis() + 1500L
                val buf = ByteArray(1024)
                while (System.currentTimeMillis() < deadline && !disposed) {
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(pkt)
                        val text = String(pkt.data, pkt.offset, pkt.length, StandardCharsets.UTF_8)
                        val obj = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: continue
                        if (obj.get("v")?.asInt != SYNC_PROTOCOL_VERSION) continue
                        if (obj.get("deviceId")?.asString != targetDeviceId) continue
                        val port = obj.get("port")?.asInt ?: continue
                        val host = pkt.address?.hostAddress ?: continue
                        if (port in 1..65535 && host.isNotBlank()) found.add(host to port)
                    } catch (_: java.net.SocketTimeoutException) {
                        break
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "udp discovery error: ${e.javaClass.simpleName}")
        } finally {
            runCatching { lockHeld?.release() }
        }
        return found
    }
}
