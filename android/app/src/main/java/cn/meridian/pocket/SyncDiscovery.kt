package cn.meridian.pocket

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log

/**
 * Discovers paired Meridian desktops broadcasting `_meridian-sync._tcp.` on the LAN via `NsdManager`.
 * Works alongside static IP / Tailscale direct host as equal first-class connection options.
 */
class SyncDiscovery(
    context: Context,
    private val targetDeviceId: () -> String?,
    private val onFoundHost: (host: String, port: Int) -> Unit
) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    @Volatile private var running = false
    private var listener: NsdManager.DiscoveryListener? = null

    fun start() {
        if (running || nsd == null) return
        val dl = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                running = true
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                val target = targetDeviceId() ?: return
                if (!service.serviceName.contains(target)) return
                runCatching {
                    @Suppress("DEPRECATION")
                    nsd.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val host = serviceInfo.host?.hostAddress ?: return
                            if (host.isNotBlank() && serviceInfo.port in 1..65535) {
                                Log.i(TAG, "sync discovered host=$host port=${serviceInfo.port}")
                                onFoundHost(host, serviceInfo.port)
                            }
                        }
                    })
                }
            }

            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) { running = false }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { running = false }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) { running = false }
        }
        listener = dl
        runCatching {
            nsd?.discoverServices(SYNC_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, dl)
        }.onFailure { running = false }
    }

    fun stop() {
        val dl = listener ?: return
        listener = null
        running = false
        runCatching { nsd?.stopServiceDiscovery(dl) }
    }
}
