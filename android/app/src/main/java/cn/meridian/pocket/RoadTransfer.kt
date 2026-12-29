package cn.meridian.pocket

import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathBuilderException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.util.concurrent.CancellationException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

internal data class RoadTransferSnapshot(
    val received: Long,
    val total: Long,
    val bytesPerSec: Long,
    val percent: Int,
    val completed: Int,
    val activeIndex: Int
)

/** One counter per file. The caller serializes update and dispatch together. */
internal class RoadTransferProgress(private val count: Int) {
    private val received = LongArray(count)
    private val totals = LongArray(count) { -1L }
    private val started = BooleanArray(count)
    private val finished = BooleanArray(count)
    private var sampleAt = -1L
    private var sampledBytes = 0L
    private var rate = 0L
    private var percent = 0
    private var lastReportAt = -1L

    fun update(index: Int, bytes: Long, total: Long, nowMs: Long, verified: Boolean = false): RoadTransferSnapshot? {
        if (finished[index]) return null
        val first = !started[index]
        val sizeChanged = totals[index] != total
        val restart = bytes < received[index]
        val firstPayload = bytes > 0 && received[index] == 0L
        // A resumed prefix or an already installed file contributes to coverage, never to speed.
        if (!first && !restart) sampledBytes += bytes - received[index]
        started[index] = true
        received[index] = bytes
        totals[index] = if (verified) bytes else total
        finished[index] = verified
        if (sampleAt < 0) sampleAt = nowMs
        val elapsed = nowMs - sampleAt
        if (elapsed >= 400L) {
            rate = sampledBytes * 1000L / elapsed
            sampledBytes = 0
            sampleAt = nowMs
        }
        if (!first && !firstPayload && !sizeChanged && !restart && !verified && bytes != total &&
            nowMs - lastReportAt < 150L) return null
        lastReportAt = nowMs
        val done = finished.count { it }
        val sum = received.sum()
        val expected = if (totals.all { it >= 0L }) totals.sum() else -1L
        val current = if (expected > 0L) (sum * 100L / expected).toInt() else done * 100 / count
        // The queue owns 100% and emits it only after all files have been verified and committed.
        percent = maxOf(percent, current.coerceIn(0, 99))
        val activeIndex = finished.indexOfFirst { !it }.takeIf { it >= 0 } ?: index
        return RoadTransferSnapshot(sum, expected, if (done == count) 0L else rate, percent, done, activeIndex)
    }
}

internal class RoadResponseFailure(val status: Int, val retryAfter: String?) : IOException()
internal class RoadNetworkFailure(cause: IOException) : IOException("下载连接失败", cause)
internal class RoadRelayFailure(cause: Exception? = null) : IllegalStateException("请重新连接电脑后继续准备离线", cause)

private enum class RoadTlsFailure(val reason: String, val retry: Boolean) {
    IDENTITY("tls_identity", false),
    DISCONNECTED("tls_disconnect", true),
    TIMED_OUT("tls_timeout", true),
    HANDSHAKE("tls_handshake", false)
}

// Some Android providers expose only an English connection error on the outer SSL exception.
// Parse known signals locally, never forward any exception text to logs or the UI.
private val identitySignals = listOf("certificate", "certpath", "trust anchor", "hostname", "unknown ca", "unknown_ca")
private val disconnectSignals = listOf("connection reset", "connection closed by peer", "peer closed connection",
    "remote host terminated the handshake", "unexpected eof", "unexpected end of stream", "broken pipe", "econnreset")

private fun Throwable.tlsFailure(): RoadTlsFailure? {
    val chain = generateSequence(this) { it.cause }.take(16).toList()
    if (chain.any { it is CertificateException || it is CertPathValidatorException ||
            it is CertPathBuilderException || it is SSLPeerUnverifiedException }) return RoadTlsFailure.IDENTITY
    val ssl = chain.filterIsInstance<SSLException>()
    if (ssl.isEmpty()) return null
    fun matches(signals: List<String>) = ssl.any { cause ->
        signals.any { cause.message?.contains(it, ignoreCase = true) == true }
    }
    return when {
        matches(identitySignals) -> RoadTlsFailure.IDENTITY
        chain.any { it is SocketTimeoutException } -> RoadTlsFailure.TIMED_OUT
        chain.any { it is SocketException || it is EOFException } || matches(disconnectSignals) -> RoadTlsFailure.DISCONNECTED
        else -> RoadTlsFailure.HANDSHAKE
    }
}

/** Only fixed categories, never URLs, credentials, file names, or provider diagnostics. */
internal fun roadFailureReason(error: Exception): String {
    error.tlsFailure()?.let { return it.reason }
    val failure = if (error is RoadRelayFailure) error.cause else error
    return when (if (failure is RoadNetworkFailure) failure.cause else failure) {
        is CancellationException -> "cancelled"
        is LowStorageException -> "space"
        is InterruptedIOException -> "timeout"
        is UnknownHostException -> "dns"
        is SocketException, is EOFException -> "disconnect"
        is RoadResponseFailure -> "response"
        is IllegalArgumentException, is IllegalStateException -> "validation"
        else -> when {
            error is RoadRelayFailure -> "relay"
            failure is RoadNetworkFailure -> "network"
            else -> "local"
        }
    }
}

/** Two retries per endpoint. Never retry local writes, invalid data, or authentication failures. */
internal fun roadRetryDelayMs(error: IOException, retries: Int, relay: Boolean): Long? {
    val delay = when (retries) {
        0 -> 350L
        1 -> 1_050L
        else -> return null
    }
    error.tlsFailure()?.let { return if (it.retry) delay else null }
    return when (error) {
        is RoadResponseFailure -> {
            if (error.status !in setOf(408, 429, 500, 502, 503, 504)) return null
            val after = error.retryAfter ?: return delay
            // A long or unrecognized Retry-After is left for a later user-initiated attempt.
            val seconds = after.toLongOrNull()?.takeIf { it in 0..4 } ?: return null
            maxOf(delay, seconds * 1000L)
        }
        is RoadNetworkFailure -> when (error.cause) {
            is InterruptedIOException, is SocketException, is EOFException, is UnknownHostException -> delay
            is ProtocolException -> null
            else -> if (relay) null else delay
        }
        else -> null
    }
}

internal fun roadFailureMessage(error: Exception): String {
    val relay = error is RoadRelayFailure
    when (error.tlsFailure()) {
        RoadTlsFailure.IDENTITY -> return if (relay) "无法验证电脑身份，请重新配对" else "无法验证下载服务，请检查设备时间和网络"
        RoadTlsFailure.DISCONNECTED -> return if (relay) "与电脑的安全连接中断，请检查连接后继续" else "下载时安全连接中断，请检查网络后继续"
        RoadTlsFailure.TIMED_OUT -> return "建立安全连接超时，请检查网络后继续"
        RoadTlsFailure.HANDSHAKE -> return "无法建立安全连接，请检查网络后重试"
        null -> Unit
    }
    val failure = if (relay) error.cause else error
    val cause = if (failure is RoadNetworkFailure) failure.cause else failure
    return when (cause) {
        is CancellationException -> "已暂停准备，可稍后继续"
        is LowStorageException -> "离线空间不足，请清理缓存或调高上限后重试"
        is InterruptedIOException -> "下载超时，请检查连接后继续"
        is RoadResponseFailure -> when (cause.status) {
            401, 403 -> if (relay) "电脑授权已失效，请重新配对" else "下载服务拒绝了请求，请稍后重试"
            404, 410 -> if (relay) "电脑上没有该区域的离线数据" else "该区域暂无可下载的离线数据"
            408, 504 -> "下载超时，请检查连接后继续"
            429 -> "下载请求过于频繁，请稍后重试"
            in 500..599 -> "下载服务暂时不可用，请稍后重试"
            else -> "无法获取离线数据，请稍后重试"
        }
        is IllegalArgumentException, is IllegalStateException -> when (cause.message) {
            "无效的配对信息" -> "电脑授权已失效，请重新配对"
            "离线数据续传位置不一致" -> "续传位置不一致，请重新下载"
            "路网标签版本不兼容，请下载当前官方版本", "此路网使用旧版编码，请更新离线数据" -> "离线数据版本不兼容，请重新下载"
            "这一区域没有道路数据" -> "这一区域没有道路数据"
            "请选择有效的离线路网文件" -> "请选择有效的离线路网文件"
            "无法访问本地路网目录", "无法重置离线数据下载", "文件读取失败" -> "无法读写离线数据，请检查文件和存储空间"
            "离线数据大小异常", "离线路网文件过大", "路网文件大小异常" -> "离线数据大小异常，请检查文件"
            else -> "离线数据校验未通过，请重新下载"
        }
        else -> when {
            relay -> "请重新连接电脑后继续准备离线"
            failure is RoadNetworkFailure -> "下载中断，请检查网络后继续"
            cause is IOException -> "无法读写离线数据，请检查文件和存储空间"
            else -> "离线准备未完成，请稍后重试"
        }
    }
}
