package cn.meridian.pocket

/**
 * Pure Kotlin user-facing copy mapping for [LinkState].
 * Zero Android imports and zero engineering jargon.
 */
object LinkCopy {
    fun label(state: LinkState, desktopName: String = ""): String = when (state) {
        LinkState.Unpaired -> "未连接电脑"
        LinkState.Searching, is LinkState.Connecting -> "正在连接电脑…"
        is LinkState.Online -> "已连接 ${desktopName.trim().ifBlank { "电脑" }}"
        LinkState.Syncing -> "正在同步…"
        is LinkState.Offline -> when (state.reason) {
            OfflineReason.NOT_FOUND -> "未找到电脑，重新连接后将自动同步"
            OfflineReason.NO_NETWORK -> "网络不可用，恢复连接后将自动同步"
        }
        LinkState.NeedsRepair -> "需要重新连接电脑"
    }

    fun isConnectedDot(state: LinkState): Boolean =
        state is LinkState.Online || state is LinkState.Syncing

    fun isWarningDot(state: LinkState): Boolean =
        state is LinkState.NeedsRepair

    fun isBusy(state: LinkState): Boolean =
        state is LinkState.Searching || state is LinkState.Connecting || state is LinkState.Syncing

    fun statusShort(state: LinkState): String = when (state) {
        LinkState.Unpaired -> "未连接"
        LinkState.Searching, is LinkState.Connecting -> "连接中"
        is LinkState.Online -> "已连接"
        LinkState.Syncing -> "同步中"
        is LinkState.Offline -> when (state.reason) {
            OfflineReason.NOT_FOUND -> "未找到电脑"
            OfflineReason.NO_NETWORK -> "无网络"
        }
        LinkState.NeedsRepair -> "待重连"
    }
}
