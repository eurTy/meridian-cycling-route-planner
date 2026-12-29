package cn.meridian.pocket

import java.net.ServerSocket
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.Executors

internal class FakeVault(var account: StravaAccount? = null) : StravaVault {
    override fun read() = account
    override fun write(account: StravaAccount?) { this.account = account }
}

internal fun withStub(handler: (String, String, String?) -> Pair<Int, String>, test: (String) -> Unit) {
    val server = ServerSocket().apply { bind(InetSocketAddress("127.0.0.1", 0)) }
    val serving = Thread {
        while (!server.isClosed) {
            val socket = try { server.accept() } catch (_: java.net.SocketException) { break }
            socket.use {
                val input = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val path = input.readLine().split(' ')[1]
                val headers = generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }
                    .associate { h -> h.substringBefore(':').lowercase() to h.substringAfter(':').trim() }
                val body = CharArray(headers["content-length"]?.toInt() ?: 0)
                var n = 0
                while (n < body.size) {
                    val count = input.read(body, n, body.size - n)
                    if (count < 0) break
                    n += count
                }
                val (code, reply) = handler(path, String(body), headers["authorization"])
                val bytes = reply.toByteArray()
                val header = "HTTP/1.1 $code Reply\r\nContent-Length: " + bytes.size + "\r\nConnection: close\r\n\r\n"
                it.getOutputStream().write(header.toByteArray() + bytes)
            }
        }
    }
    serving.start()
    try { test("http://127.0.0.1:" + server.localPort) } finally { server.close(); serving.join(3000) }
}

private fun get(url: String): Int {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.readTimeout = 2500
    return try { conn.responseCode } finally { conn.disconnect() }
}

class StravaAuthTest {
    @Test fun loopbackChecksAndRefreshRotation() {
        val requests = mutableListOf<String>()
        var revoke = ""
        var revokeHeader: String? = null
        withStub({ path, body, header ->
            when(path) {
                "/oauth/token" -> {
                    requests += body
                    val index = requests.size
                    val expiry = System.currentTimeMillis()/1000 + if(index == 1) 20 else 1800
                    200 to """{"athlete":{"id":3},"access_token":"a$index","refresh_token":"r$index","expires_at":$expiry}"""
                }
                "/oauth/revoke" -> {
                    revoke = body
                    revokeHeader = header
                    200 to ""
                }
                else -> if(header == "Bearer a2") 200 to "{}" else 401 to ""
            }
        }) { base ->
            val vault = FakeVault()
            val auth = StravaAuth(vault, base)
            auth.configure(StravaApp("55", "fake"))
            val worker = Executors.newFixedThreadPool(2)
            try {
                var callback = ""
                val login = worker.submit {
                    auth.authorize { url ->
                        val query = url.toHttpUrl()
                        callback = query.queryParameter("redirect_uri")!!
                        val state = query.queryParameter("state")
                        worker.submit {
                            assertEquals(400, get(callback + "/extra?state=$state"))
                            assertEquals(400, get(callback + "?state=bad"))
                            get(callback + "?code=ok&scope=activity:write&state=$state")
                        }
                    }
                }
                login.get(5, java.util.concurrent.TimeUnit.SECONDS)
                assertFalse(vault.read()!!.grant!!.automatic)
                assertTrue(runCatching { get(callback) }.isFailure)
                val calls = List(2) { worker.submit<Int> { auth.api("3", "/uploads/1").use { it.code } } }
                assertEquals(listOf(200, 200), calls.map { it.get() })
                assertEquals(2, requests.size)
                assertTrue(requests.last().contains("refresh_token=r1"))
                assertEquals("r2", vault.read()!!.grant!!.refresh)
                auth.disconnect()
                assertEquals("token=r2", revoke)
                assertTrue(revokeHeader!!.startsWith("Basic "))
                assertNull(vault.read())
            } finally { auth.close(); worker.shutdownNow() }
        }
    }

    @Test fun timeoutAndRefusal() {
        assertTrue(runCatching { StravaCallback(25).receive("1") {} }.exceptionOrNull()!!.message!!.contains("超时"))
        val failure = runCatching {
            StravaCallback(3000).receive("1") { url ->
                val query = url.toHttpUrl()
                val callback = query.queryParameter("redirect_uri")
                val state = query.queryParameter("state")
                Thread { get("$callback?error=access_denied&state=$state") }.start()
            }
        }.exceptionOrNull()
        assertTrue(failure!!.message!!.contains("未获得"))
    }
}
