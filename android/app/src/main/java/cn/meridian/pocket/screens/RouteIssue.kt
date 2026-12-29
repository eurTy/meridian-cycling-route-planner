package cn.meridian.pocket

import kotlin.math.roundToInt

/**
 * Only flag a leg that cannot fit even if both endpoints snap 180 m inwards.
 * Bend pins may disappear when removing retraces, so omit them here.
 * Track still enforces the actual travelled length.
 */
internal fun routeDistanceHint(plan: Plan): String? {
    val stops = plan.visible
    for (i in 1..stops.lastIndex) {
        val distance = stops[i - 1].point.distance(stops[i].point)
        val allowance = if (i - 1 in plan.directLegs) 0.0 else 2 * 180.0
        val minimum = (distance - allowance).coerceAtLeast(0.0)
        if (minimum > MAX_LEG_METERS) {
            val segment = if (stops.size == 2) "起终点" else "第 ${i} 段两点"
            val km = (distance / 1_000).roundToInt()
            val gap = if (km > 250) "约 $km km" else "超过 250 km"
            return "${segment}相距$gap，请插入途经点，将每段缩短至 250 km 以内"
        }
    }
    return null
}

internal fun routeIssueMessage(
    issue: String,
    missing: Boolean,
    offline: OfflineRouteState,
    preparing: Boolean,
    localOnly: Boolean,
    preview: Boolean
): String {
    if (missing) {
        if (preparing) {
            val progress = offline.progressPct.coerceIn(0, 99)
            return if (progress > 0) "正在准备沿途路网 · $progress%" else "正在准备沿途路网"
        }
        if (offline.kind == OfflineStateKind.LOW_SPACE) return "离线空间不足，请清理后重试"
        if (localOnly) return "本机缺少沿途路网，请导入离线数据"
        if (offline.kind == OfflineStateKind.PAUSED) return "沿途路网准备已暂停，点击重试继续"
        if (issue.isBlank() || issue == OfflineCopy.DEGRADED || issue == OfflineCopy.NEEDS_WIFI) {
            return "沿途路网不完整，请补齐离线数据后重试"
        }
    }
    if (issue.isNotBlank()) {
        val text = publicNotice(issue)
        return if (preview) text else text.replace("准星", "路点")
    }
    return if (preview) "改道未完成，请将准星移近可骑道路" else "路线尚未生成，请重试或调整路点"
}
