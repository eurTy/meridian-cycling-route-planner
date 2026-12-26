package cn.meridian.pocket

// ── Pure Kotlin Link State Machine (zero android.* dependencies) ────────────

enum class OfflineReason {
    NO_NETWORK,
    NOT_FOUND
}

sealed interface LinkState {
    object Unpaired : LinkState
    object Searching : LinkState
    data class Connecting(val host: String, val port: Int) : LinkState
    data class Online(val host: String, val port: Int, val sinceMs: Long) : LinkState
    object Syncing : LinkState
    data class Offline(val reason: OfflineReason, val nextRetryAtMs: Long) : LinkState
    object NeedsRepair : LinkState
}

sealed interface LinkEvent {
    object Paired : LinkEvent
    object Unpaired : LinkEvent
    data class CandidateFound(val host: String, val port: Int) : LinkEvent
    data class ProbeOk(val host: String, val port: Int) : LinkEvent
    object ProbeFail : LinkEvent
    object WsOpen : LinkEvent
    object WsClosed : LinkEvent
    object Unauthorized : LinkEvent
    object NetworkAvailable : LinkEvent
    object NetworkLost : LinkEvent
    object Foreground : LinkEvent
    object Background : LinkEvent
    object SyncStart : LinkEvent
    object SyncEnd : LinkEvent
    data class Tick(val nowMs: Long) : LinkEvent
}

data class MachineSnapshot(
    val state: LinkState = LinkState.Unpaired,
    val backoffIndex: Int = 0,
    val lastOnlineHost: String? = null,
    val lastOnlinePort: Int? = null,
    val lastOnlineSinceMs: Long = 0L
)

object LinkMachine {
    val BACKOFF_SEC = intArrayOf(0, 2, 4, 8, 16, 30)

    fun reduce(current: MachineSnapshot, event: LinkEvent, nowMs: Long): MachineSnapshot {
        val state = current.state

        if (event is LinkEvent.Paired) {
            return MachineSnapshot(state = LinkState.Searching, backoffIndex = 0)
        }

        // NeedsRepair is sticky: only Paired can leave it.
        if (state is LinkState.NeedsRepair) {
            return current
        }

        if (event is LinkEvent.Unauthorized) {
            return if (state is LinkState.Unpaired) current
            else MachineSnapshot(state = LinkState.NeedsRepair, backoffIndex = 0)
        }

        if (event is LinkEvent.Unpaired) {
            return MachineSnapshot(state = LinkState.Unpaired, backoffIndex = 0)
        }

        if (state is LinkState.Unpaired) {
            return current
        }

        return when (event) {
            is LinkEvent.NetworkAvailable -> when (state) {
                is LinkState.Offline -> current.copy(state = LinkState.Searching, backoffIndex = 0)
                else -> current.copy(backoffIndex = 0)
            }
            is LinkEvent.Foreground -> when (state) {
                is LinkState.Offline -> if (state.reason == OfflineReason.NOT_FOUND) {
                    current.copy(state = LinkState.Searching, backoffIndex = 0)
                } else {
                    current.copy(backoffIndex = 0)
                }
                else -> current.copy(backoffIndex = 0)
            }
            is LinkEvent.CandidateFound -> current.copy(backoffIndex = 0)
            is LinkEvent.NetworkLost -> current.copy(
                state = LinkState.Offline(OfflineReason.NO_NETWORK, Long.MAX_VALUE),
                lastOnlineHost = null,
                lastOnlinePort = null
            )
            is LinkEvent.Background -> current.copy(
                state = LinkState.Offline(OfflineReason.NOT_FOUND, Long.MAX_VALUE)
            )
            is LinkEvent.ProbeOk -> when (state) {
                is LinkState.Searching, is LinkState.Offline -> current.copy(
                    state = LinkState.Connecting(event.host, event.port)
                )
                else -> current
            }
            is LinkEvent.ProbeFail -> failWithBackoff(current, nowMs)
            is LinkEvent.WsOpen -> when (state) {
                is LinkState.Connecting -> MachineSnapshot(
                    state = LinkState.Online(state.host, state.port, nowMs),
                    backoffIndex = 0,
                    lastOnlineHost = state.host,
                    lastOnlinePort = state.port,
                    lastOnlineSinceMs = nowMs
                )
                is LinkState.Online -> current.copy(backoffIndex = 0)
                else -> current
            }
            is LinkEvent.WsClosed -> failWithBackoff(current, nowMs)
            is LinkEvent.SyncStart -> when (state) {
                is LinkState.Online -> current.copy(
                    state = LinkState.Syncing,
                    lastOnlineHost = state.host,
                    lastOnlinePort = state.port,
                    lastOnlineSinceMs = state.sinceMs
                )
                else -> current
            }
            is LinkEvent.SyncEnd -> when (state) {
                is LinkState.Syncing -> {
                    val h = current.lastOnlineHost
                    val p = current.lastOnlinePort
                    if (h != null && p != null) {
                        current.copy(state = LinkState.Online(h, p, current.lastOnlineSinceMs))
                    } else {
                        current.copy(state = LinkState.Searching)
                    }
                }
                else -> current
            }
            is LinkEvent.Tick -> when (state) {
                is LinkState.Offline -> if (state.reason == OfflineReason.NOT_FOUND && event.nowMs >= state.nextRetryAtMs) {
                    current.copy(state = LinkState.Searching)
                } else {
                    current
                }
                else -> current
            }
            else -> current
        }
    }

    private fun failWithBackoff(current: MachineSnapshot, nowMs: Long): MachineSnapshot {
        val idx = current.backoffIndex.coerceIn(0, BACKOFF_SEC.lastIndex)
        val delayMs = BACKOFF_SEC[idx] * 1000L
        val nextIdx = (idx + 1).coerceAtMost(BACKOFF_SEC.lastIndex)
        return MachineSnapshot(
            state = LinkState.Offline(OfflineReason.NOT_FOUND, nowMs + delayMs),
            backoffIndex = nextIdx
        )
    }
}

/** Pure helper generating IPv4 scan candidates for a subnet (for /24: 253 hosts excluding .0, .255, and self). */
fun generateSubnetCandidates(localIp: String, prefixLength: Int): List<String> {
    val parts = localIp.trim().split('.')
    if (parts.size != 4) return emptyList()
    val octets = parts.map { it.toIntOrNull() ?: return emptyList() }
    if (octets.any { it !in 0..255 }) return emptyList()
    val effectivePrefix = prefixLength.coerceIn(24, 30)
    val ipInt = (octets[0] shl 24) or (octets[1] shl 16) or (octets[2] shl 8) or octets[3]
    val mask = if (effectivePrefix == 0) 0 else (-1 shl (32 - effectivePrefix))
    val network = ipInt and mask
    val broadcast = network or mask.inv()
    val out = ArrayList<String>((broadcast - network).coerceAtLeast(0))
    var cur = network + 1
    while (cur < broadcast) {
        if (cur != ipInt) {
            out.add(
                "${(cur ushr 24) and 0xff}.${(cur ushr 16) and 0xff}.${(cur ushr 8) and 0xff}.${cur and 0xff}"
            )
        }
        cur++
    }
    return out
}
