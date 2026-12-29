package cn.meridian.pocket

internal class StrategyHistory {
    private data class Shape(
        val pins: List<Pair<Place, Boolean>>,
        val avoid: List<Pair<Place, Double>>,
        val direct: Set<Int>,
        val isolated: Boolean,
        val policy: Policy
    )
    private fun shape(plan: Plan, isolated: Boolean, policy: Policy) = Shape(
        plan.pins.map { it.point to it.shape }, plan.avoid.map { it.point to it.radiusM },
        plan.directLegs, isolated, policy
    )
    private var current: Shape? = null
    private val routes = LinkedHashMap<List<Strategy>, Track>(4, .75f, true)

    private val pending = mutableSetOf<List<Strategy>>()

    fun incomplete(plan: Plan) = plan.effectiveLegModes() in pending

    fun clear() {
        pending.clear()
        current = null
        routes.clear()
    }

    fun remember(board: Board, policy: Policy, ranked: Map<Strategy, Track> = emptyMap(),
                 provisional: Boolean = false, replace: Boolean = true) {
        val track = board.route ?: return
        if (track.source == Provider.AMAP) return
        val key = shape(board.plan, board.isolated, policy)
        if (key != current) {
            // A visible draft can predate the current routing inputs. Only an
            // accepted solve may open a session for this set of waypoints.
            if (!replace) return
            clear()
            current = key
        }
        for ((mode, winner) in ranked) {
            val keyModes = List(board.plan.legCount) { mode }
            routes[keyModes] = winner
            pending.remove(keyModes)
        }
        val modes = board.plan.effectiveLegModes()
        if (replace || modes !in routes) {
            routes[modes] = track
            if (provisional) pending.add(modes) else pending.remove(modes)
        }
        while (routes.size > 6) {
            val oldest = routes.keys.first()
            routes.remove(oldest)
            pending.remove(oldest)
        }
    }

    /** Commit the comparison for future switches, leaving the visible route under user control. */
    fun complete(board: Board, policy: Policy, result: ResultLine): Choice? {
        val visible = board.route ?: return null
        val winner = result.primary
        if (shape(board.plan, board.isolated, policy) != current ||
            shape(winner.plan, board.isolated, policy) != current ||
            winner.plan.effectiveLegModes() != board.plan.effectiveLegModes() ||
            !incomplete(board.plan)) return null
        remember(board.copy(route = winner.line), policy, result.ranked)
        return Choice(board.plan, winner.line).takeIf { visible.nodes != it.line.nodes }
    }

    fun improvement(visible: Track, winner: Track, mode: Strategy): String {
        val saving = visible.meters - winner.meters
        val climb = visible.ascent - winner.ascent
        return when {
            mode == Strategy.CLIMB && climb > 0 && visible.metric().ascentM != null &&
                winner.metric().ascentM != null -> "⇄ 更平缓 −$climb m · 切换"
            saving >= 100 -> "⇄ 更短 −%.1f km · 切换".format(java.util.Locale.US, saving / 1000)
            else -> "⇄ 更优路线 · 切换"
        }
    }

    fun recall(board: Board, target: Plan, policy: Policy): Board? {
        if (shape(target, board.isolated, policy) != current) return null
        val line = routes[target.effectiveLegModes()] ?: return null
        val previous = board.route?.takeIf { it !== line && it.nodes != line.nodes }
        return Board(target, line, previous?.let { Choice(board.plan, it) }, board.amap, board.isolated)
    }
}
