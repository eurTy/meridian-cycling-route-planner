package cn.meridian.pocket

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

internal class StravaProblem(val reason: String) : Exception(reason)
internal fun Throwable.stravaReason() = (this as? StravaProblem)?.reason ?: "无法连接 Strava，请检查网络或代理后重试"
internal fun stravaCheck(code: Int) {
    if (code == 429) throw StravaProblem("Strava 请求过于频繁，请稍后重试")
    if (code == 401 || code == 403) throw StravaProblem("授权不足或已失效，请重新授权")
    if (code !in 200..299) throw StravaProblem("Strava 请求失败（$code），请稍后重试")
}
internal fun JsonObject.textOrNull(field: String) = get(field)?.takeIf { it.isJsonPrimitive }?.asString
internal fun String?.stravaId() = this?.takeIf { it.matches(Regex("[1-9][0-9]{0,19}")) }
internal const val STRAVA_URL = "https://www.strava.com"
private const val CALLBACK = "/oauth/strava/callback"
private const val SCOPES = "read,activity:read_all,activity:write"
private enum class OAuthField { token, access_token, refresh_token }

internal class StravaApp(val clientId: String, val secret: String)
internal data class StravaGrant(
    val athlete: String, val access: String, val refresh: String, val expires: Long,
    val scopes: Set<String>, val automatic: Boolean
)
internal class StravaAccount(val config: StravaApp, val grant: StravaGrant? = null)
internal interface StravaVault {
    fun read(): StravaAccount?
    fun write(account: StravaAccount?)
}

internal class StravaCallback(private val timeoutMs: Int = 180_000) {
    @Volatile private var socket: ServerSocket? = null
    fun cancel() { socket?.close() }

    fun receive(clientId: String, open: (String) -> Unit): Pair<String, Set<String>> {
        val state = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
        fun remaining() = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).toInt()
            .takeIf { it > 0 } ?: throw StravaProblem("Strava 授权超时，请重试")
        try {
            ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
                socket = server
                val origin = "http://127.0.0.1:" + server.localPort
                val url = "$STRAVA_URL/oauth/mobile/authorize".toHttpUrl().newBuilder()
                    .addQueryParameter("client_id", clientId)
                    .addQueryParameter("redirect_uri", origin + CALLBACK)
                    .addQueryParameter("response_type", "code")
                    .addQueryParameter("approval_prompt", "force")
                    .addQueryParameter("scope", SCOPES)
                    .addQueryParameter("state", state).build()
                open(url.toString())
                while (!server.isClosed) {
                    server.soTimeout = remaining()
                    val incoming = try { server.accept() } catch (_: SocketTimeoutException) { continue }
                    incoming.use { peer ->
                        peer.soTimeout = minOf(remaining(), 2000)
                        val line = try {
                            val input = peer.getInputStream().buffered()
                            buildString {
                                while (length < 8192) {
                                    val byte = input.read()
                                    if (byte < 0 || byte == 10) break
                                    append(byte.toChar())
                                }
                            }
                        } catch (_: IOException) { return@use }
                        val fields = line.trim().split(' ')
                        val path = fields.getOrNull(1) ?: return@use
                        val query = (origin + path).toHttpUrl()
                        val valid = fields.first() == "GET" && path.substringBefore('?') == CALLBACK &&
                            query.queryParameterValues("state") == listOf(state)
                        val scopes = query.queryParameter("scope").orEmpty().split(',', ' ').filter { it.isNotEmpty() }.toSet()
                        val code = query.queryParameter("code")
                        val ok = valid && query.queryParameter("error") == null && !code.isNullOrBlank() &&
                            scopes.any { it in SCOPES.split(',') }
                        val status = if (ok) "200 OK" else "400 Bad Request"
                        val body = if (ok) "已收到授权，请返回 Meridian。" else "请求无效或授权未完成。"
                        val protocol = Protocol.HTTP_1_1.toString().uppercase()
                        val reply = "$protocol $status\r\nContent-Type: text/plain; charset=utf-8\r\n" +
                            "Cache-Control: no-store\r\nConnection: close\r\n\r\n$body"
                        runCatching { peer.getOutputStream().write(reply.toByteArray()) }
                        if (valid) {
                            if (!ok || code == null) throw StravaProblem("未获得 Strava 授权")
                            return code to scopes
                        }
                    }
                }
            }
        } finally { socket = null }
        throw StravaProblem("授权已取消")
    }
}

internal class StravaAuth(
    private val vault: StravaVault, private val base: String = STRAVA_URL,
    private val http: OkHttpClient = OkHttpClient.Builder().followRedirects(false)
        .followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(65, TimeUnit.SECONDS).writeTimeout(55, TimeUnit.SECONDS).build()
) {
    private val callback = StravaCallback()
    fun close() { callback.cancel(); http.dispatcher.cancelAll() }
    fun current() = vault.read()
    fun configure(config: StravaApp) {
        if (config.clientId.stravaId() == null || config.secret.isBlank() || config.secret.any { it.isWhitespace() })
            throw StravaProblem("请检查应用编号与应用密钥")
        if (current()?.grant != null) throw StravaProblem("请先解除本机授权")
        vault.write(StravaAccount(config))
    }

    @Synchronized fun authorize(open: (String) -> Unit) {
        val account = current() ?: throw StravaProblem("请先设置 Strava 应用")
        val (code, scopes) = callback.receive(account.config.clientId, open)
        exchange(account, FormBody.Builder().add("grant_type", "authorization_code").add("code", code), scopes)
    }

    private fun exchange(account: StravaAccount, fields: FormBody.Builder, scopes: Set<String>?): StravaGrant {
        val cfg = account.config
        val form = fields.add("client_id", cfg.clientId).add("client_secret", cfg.secret).build()
        val request = Request.Builder().url("$base/oauth/" + OAuthField.token.name).post(form).build()
        val data = http.newCall(request).execute().use { res ->
            stravaCheck(res.code)
            JsonParser.parseString(res.body?.string()).asJsonObject
        }
        val old = account.grant
        val athlete = if (scopes != null) data.getAsJsonObject("athlete")?.textOrNull("id").stravaId() else old?.athlete
        val access = data.textOrNull(OAuthField.access_token.name)
        val refresh = data.textOrNull(OAuthField.refresh_token.name)
        val expires = data.textOrNull("expires_at")?.toLongOrNull() ?: 0
        if (athlete == null || access.isNullOrBlank() || refresh.isNullOrBlank() || expires <= System.currentTimeMillis()/1000)
            throw StravaProblem("授权已失效，请重新授权")
        val rights = scopes ?: requireNotNull(old).scopes
        val grant = StravaGrant(athlete, access, refresh, expires, rights,
            old?.athlete == athlete && old.automatic && "activity:write" in rights)
        vault.write(StravaAccount(cfg, grant))
        return grant
    }

    @Synchronized private fun access(athlete: String, stale: String? = null): String {
        val account = current()
        val grant = account?.grant
        if (grant == null || grant.athlete != athlete || "activity:write" !in grant.scopes)
            throw StravaProblem("请先授权上传骑行记录")
        if (grant.expires > System.currentTimeMillis()/1000 + 120 && grant.access != stale) return grant.access
        val field = OAuthField.refresh_token.name
        return exchange(account, FormBody.Builder().add("grant_type", field).add(field, grant.refresh), null).access
    }

    fun api(
        athlete: String,
        path: String,
        body: RequestBody? = null,
        method: String = if (body != null) "POST" else "GET",
        posting: (Boolean) -> Unit = {}
    ): Response {
        fun call(access: String): Response {
            val request = Request.Builder().url("$base/api/v3$path")
                .header("Authorization", "Bearer $access")
                .apply { if (body != null) method(method, body) }.build()
            if (body != null) posting(true)
            return http.newCall(request).execute()
        }
        val first = access(athlete)
        val response = call(first)
        if (response.code != 401) return response
        response.close()
        if (body != null) posting(false)
        return call(access(athlete, first))
    }

    @Synchronized fun automatic(enabled: Boolean) {
        val account = current() ?: return
        val grant = account.grant ?: return
        if ("activity:write" !in grant.scopes) throw StravaProblem("请先授权上传骑行记录")
        vault.write(StravaAccount(account.config, grant.copy(automatic = enabled)))
    }

    @Synchronized fun disconnect() {
        val account = current() ?: return
        account.grant?.let { grant ->
            val cfg = account.config
            val req = Request.Builder().url("$base/oauth/revoke")
                .header("Authorization", Credentials.basic(cfg.clientId, cfg.secret))
                .post(FormBody.Builder().add(OAuthField.token.name, grant.refresh).build()).build()
            http.newCall(req).execute().use { stravaCheck(it.code) }
        }
        vault.write(null)
    }
}
