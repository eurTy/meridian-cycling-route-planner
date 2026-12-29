package cn.meridian.pocket

import android.util.Log
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

class SyncUnauthorizedException : IOException("Sync unauthorized")

/**
 * Dedicated certificate-pinned HTTPS + WebSocket sync client.
 * NEVER reuses `mapClient`, and NEVER trusts arbitrary self-signed certificates:
 * every TLS handshake must match the exact SHA-256 leaf fingerprint from pairing.
 */
object SyncTls {
    fun certSha256Hex(cert: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded)
            .joinToString("") { "%02x".format(it) }

    fun isAllowedSyncHost(host: String): Boolean {
        val h = host.trim().trimStart('[').trimEnd(']').lowercase()
        if (h.isBlank()) return false
        if (h == "localhost" || h.endsWith(".local")) return true
        val parts = h.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size == 4 && parts.all { it in 0..255 }) {
            val (a, b) = parts
            return a == 127 ||
                a == 10 ||
                (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) ||
                (a == 169 && b == 254) ||
                (a == 100 && b in 64..127) // Tailscale CGNAT 100.64.0.0/10
        }
        // IPv6 loopback / ULA (fc00::/7) / link-local (fe80::/10)
        return h == "::1" || h.startsWith("fc") || h.startsWith("fd") || h.startsWith("fe8") ||
            h.startsWith("fe9") || h.startsWith("fea") || h.startsWith("feb")
    }

    fun buildPinnedClient(
        expectedCertSha256: String,
        timeoutSec: Long = 10,
        pingIntervalSec: Long = 0
    ): OkHttpClient {
        val expected = SyncProtocol.normalizeCertFingerprint(expectedCertSha256)
        require(expected.matches(Regex("^[0-9a-f]{64}$"))) { "无效的配对信息" }

        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
                throw CertificateException("Client cert unsupported")

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull() ?: throw CertificateException("Missing server certificate")
                val actual = certSha256Hex(leaf)
                if (!actual.equals(expected, ignoreCase = true)) {
                    throw CertificateException("Certificate fingerprint mismatch")
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }

        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), SecureRandom())
        }

        return OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier { hostname, session ->
                if (!isAllowedSyncHost(hostname)) return@hostnameVerifier false
                val leaf = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull()
                leaf != null && certSha256Hex(leaf).equals(expected, ignoreCase = true)
            }
            .connectTimeout(timeoutSec, TimeUnit.SECONDS)
            .readTimeout(timeoutSec * 2, TimeUnit.SECONDS)
            .writeTimeout(timeoutSec * 2, TimeUnit.SECONDS)
            .apply { if (pingIntervalSec > 0) pingInterval(pingIntervalSec, TimeUnit.SECONDS) }
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
    }
}

class LanDirectTransport(
    private val desktop: PairedDesktop,
    private val activeEndpoint: () -> Pair<String, Int>? = { null }
) : SyncTransport {
    private val client = SyncTls.buildPinnedClient(desktop.certSha256)
    @Volatile private var lastGood: Pair<String, Int>? = null

    private fun candidateEndpoints(): List<Pair<String, Int>> = buildList {
        lastGood?.let(::add)
        activeEndpoint()?.let(::add)
        val defaultPort = desktop.lastPort ?: desktop.port
        desktop.lastGoodHost?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it to defaultPort) }
        parseManualHostSpec(desktop.staticHost, defaultPort)?.let(::add)
        desktop.hosts.map { it.trim() }.filter { it.isNotEmpty() }.forEach { add(it to desktop.port) }
    }.distinct()

    private fun <T> withHostFallback(block: (String, Int) -> T): T {
        var lastError: Exception? = null
        for ((host, port) in candidateEndpoints()) {
            try {
                val res = block(host, port)
                lastGood = host to port
                return res
            } catch (e: SyncUnauthorizedException) {
                throw e
            } catch (e: IOException) {
                lastError = e
            }
        }
        throw lastError ?: IOException("无法连接已配对电脑")
    }

    private fun authReq(url: String): Request.Builder =
        Request.Builder().url(url).header("Authorization", "Bearer ${desktop.authToken}")

    internal fun claimStravaApp(key: String) = withHostFallback { host, port ->
        val body = PortableArchive.bytes(mapOf("key" to key)).toRequestBody("application/json".toMediaType())
        val req = authReq("https://$host:$port/api/v1/strava/app").post(body).build()
        client.newCall(req).execute().use { response ->
            if (!response.isSuccessful) throw StravaProblem("配置已过期，请在电脑上重新发送")
            val payload = JsonParser.parseString(response.body?.string()).asJsonObject
            StravaApp(payload.str("clientId"), payload.str("secret"))
        }
    }

    fun received(transferId:String, hashes:List<String>) = withHostFallback { host, port ->
        val payload=PortableArchive.bytes(mapOf("transferId" to transferId,"hashes" to hashes))
        val req=authReq("https://$host:$port/api/v1/handoff/received")
            .post(payload.toRequestBody("application/json".toMediaType())).build()
        client.newCall(req).execute().use { res ->
            if(!res.isSuccessful)throw IOException("Receipt status ${res.code}")
        }
    }

    override fun fetchIndex(): List<SyncBookSummary> = withHostFallback { host, port ->
        val req = authReq("https://$host:$port/api/v1/books").get().build()
        client.newCall(req).execute().use { res ->
            if (res.code == 401) throw SyncUnauthorizedException()
            if (!res.isSuccessful) throw IOException("Sync index status ${res.code}")
            val body = res.body?.string().orEmpty()
            val arr = JsonParser.parseString(body).asJsonObject.getAsJsonArray("books") ?: return@use emptyList()
            arr.map { el -> parseSummary(el.asJsonObject) }
        }
    }

    override fun downloadBook(documentId: String, manifestSha256: String): ByteArray = withHostFallback { host, port ->
        val encId = URLEncoder.encode(documentId, StandardCharsets.UTF_8.name())
        val req = authReq("https://$host:$port/api/v1/books/$encId/$manifestSha256").get().build()
        client.newCall(req).execute().use { res ->
            if (res.code == 401) throw SyncUnauthorizedException()
            if (!res.isSuccessful) throw IOException("Sync download status ${res.code}")
            val bytes = res.body?.bytes() ?: throw IOException("Empty book response")
            require(bytes.size <= 16 * 1024 * 1024) { "路线文件过大" }
            bytes
        }
    }

    override fun uploadBook(documentId: String, bytes: ByteArray): SyncBookSummary = withHostFallback { host, port ->
        val encId = URLEncoder.encode(documentId, StandardCharsets.UTF_8.name())
        val body = bytes.toRequestBody("application/vnd.meridian.route+zip".toMediaType())
        val req = authReq("https://$host:$port/api/v1/books/$encId").put(body).build()
        client.newCall(req).execute().use { res ->
            if (res.code == 401) throw SyncUnauthorizedException()
            if (!res.isSuccessful) throw IOException("Sync upload status ${res.code}")
            parseSummary(JsonParser.parseString(res.body?.string().orEmpty()).asJsonObject)
        }
    }

    override fun deleteBook(documentId: String): Boolean = withHostFallback { host, port ->
        val encId = URLEncoder.encode(documentId, StandardCharsets.UTF_8.name())
        val req = authReq("https://$host:$port/api/v1/books/$encId").delete().build()
        client.newCall(req).execute().use { res ->
            if (res.code == 401) throw SyncUnauthorizedException()
            res.isSuccessful
        }
    }

    companion object {
        fun parseSummary(o: JsonObject): SyncBookSummary = SyncBookSummary(
            documentId = o.get("documentId").asString,
            title = o.get("title")?.asString.orEmpty(),
            revision = o.get("revision")?.asInt ?: 1,
            manifestSha256 = o.get("manifestSha256").asString,
            parentManifestSha256 = o.get("parentManifestSha256")?.takeUnless { it.isJsonNull }?.asString,
            updatedAtMs = o.get("updatedAtMs")?.asLong ?: 0L,
            distanceM = o.get("distanceM")?.asDouble ?: 0.0,
            waypointCount = o.get("waypointCount")?.asInt ?: 0,
            deleted = o.get("deleted")?.asBoolean ?: false
        )

        fun pairWithDesktop(payload: PairingPayload, mobileDeviceId: String, mobileName: String): PairedDesktop {
            val client = SyncTls.buildPinnedClient(payload.certSha256, timeoutSec = 6)
            val bodyJson = JsonObject().apply {
                addProperty("pairToken", payload.pairToken)
                addProperty("deviceId", mobileDeviceId)
                addProperty("deviceName", mobileName)
            }.toString()
            var lastErr: Exception? = null
            for (host in payload.hosts) {
                try {
                    val req = Request.Builder()
                        .url("https://$host:${payload.port}/api/v1/pair")
                        .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                        .build()
                    client.newCall(req).execute().use { res ->
                        val text = res.body?.string().orEmpty()
                        if (!res.isSuccessful) {
                            val err = runCatching { JsonParser.parseString(text).asJsonObject.get("error")?.asString }.getOrNull()
                            throw IOException(err ?: "配对失败，请在电脑上重新生成配对码")
                        }
                        val obj = JsonParser.parseString(text).asJsonObject
                        val authToken = obj.get("authToken")?.asString?.takeIf { it.length >= 16 }
                            ?: throw IOException("电脑端未返回有效令牌")
                        val serverName = obj.get("deviceName")?.asString.orEmpty().ifBlank { payload.name }
                        return PairedDesktop(
                            deviceId = obj.get("deviceId")?.asString ?: payload.deviceId,
                            name = serverName,
                            hosts = payload.hosts,
                            staticHost = host,
                            port = payload.port,
                            certSha256 = payload.certSha256,
                            authToken = authToken,
                            lastSyncMs = System.currentTimeMillis(),
                            lastGoodHost = host,
                            lastPort = payload.port
                        )
                    }
                } catch (e: IOException) {
                    lastErr = e
                }
            }
            throw lastErr ?: IOException("无法连接电脑端，请确认处于同一局域网或 Tailscale")
        }
    }
}

class SyncWebSocketClient(
    private val desktop: PairedDesktop,
    private val onOpen: () -> Unit,
    private val onClosed: () -> Unit,
    private val onUnauthorized: () -> Unit,
    private val onHandoff: (SyncHandoffEvent) -> Unit,
    private val onStravaApp: (String) -> Unit = {},
    private val onIndexChanged: () -> Unit
) {
    private val client = SyncTls.buildPinnedClient(
        expectedCertSha256 = desktop.certSha256,
        timeoutSec = 8,
        pingIntervalSec = 20
    )
    @Volatile private var ws: WebSocket? = null
    @Volatile private var closed = false

    fun connect(host: String, port: Int) {
        if (closed) return
        val req = Request.Builder()
            .url("wss://$host:$port/api/v1/ws")
            .header("Authorization", "Bearer ${desktop.authToken}")
            .build()
        ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (closed) return
                Log.i(TAG, "sync ws connected host=$host port=$port")
                onOpen()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching {
                    val obj = JsonParser.parseString(text).asJsonObject
                    when (obj.get("type")?.asString) {
                        "handoff", "handoff-group" -> {
                            val p = obj.getAsJsonObject("payload") ?: return@runCatching
                            onHandoff(
                                SyncHandoffEvent(
                                    documentId = p.get("documentId").asString,
                                    title = p.get("title")?.asString.orEmpty(),
                                    revision = p.get("revision")?.asInt ?: 1,
                                    manifestSha256 = p.get("manifestSha256")?.asString.orEmpty(),
                                    updatedAtMs = p.get("updatedAtMs")?.asLong ?: System.currentTimeMillis(),
                                    centerLon = p.get("centerLon")?.takeUnless { it.isJsonNull }?.asDouble,
                                    centerLat = p.get("centerLat")?.takeUnless { it.isJsonNull }?.asDouble,
                                    zoom = p.get("zoom")?.takeUnless { it.isJsonNull }?.asDouble,
                                    sourceDeviceName = p.get("sourceDeviceName")?.asString ?: desktop.name,
                                    transferId = p.opt("transferId"),
                                    targetDeviceId = p.opt("targetDeviceId"),
                                    sections = if(obj.str("type")=="handoff-group")p.list("sections").map {
                                        val s=it.asJsonObject
                                        RelayReference(s["documentId"].identifier(),s["revision"].integer(),s.str("manifestSha256"))
                                    }.also { require(it.isNotEmpty()) } else emptyList()
                                )
                            )
                        }
                        "strava-app" -> obj.opt("key")?.let(onStravaApp)
                        "index-changed" -> onIndexChanged()
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (closed) return
                Log.w(TAG, "sync ws failure code=${response?.code} type=${t.javaClass.simpleName}")
                if (response?.code == 401) onUnauthorized() else onClosed()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (closed) return
                onClosed()
            }
        })
    }

    fun close() {
        closed = true
        ws?.close(1000, "bye")
        ws = null
        client.dispatcher.executorService.shutdown()
    }
}
