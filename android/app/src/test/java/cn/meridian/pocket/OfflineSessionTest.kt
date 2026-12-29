package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Test

class OfflineSessionTest {
    private val plan = Plan(listOf(Pin(Place(115.8,28.6)), Pin(Place(115.83,28.65))))
    private val line = Track(plan.points, source=Provider.ONLINE)

    @Test fun restoredBookDoesNotSeedCurrentProfileHistoryBeforeAnySolve() {
        val cache=StrategyHistory()
        val old=Board(plan,line)
        cache.remember(old,Policy(),replace=false)
        assertNull(cache.recall(old,plan,Policy()))
        assertSame(line,old.route)
    }

    @Test fun completionPreservesTheVisibleChoiceAndDoesNotLoseTheWinnerWhenLeaving() {
        val cache = StrategyHistory()
        val p = plan.copy(mode = Strategy.CLIMB)
        val visible = Track(p.points)
        val board = Board(p, visible)
        val winner = Track(listOf(p.points.first(), Place(115.81,28.62), p.points.last()))
        val compared = ResultLine(Choice(p, winner), ranked = mapOf(Strategy.SHORT to visible, Strategy.CLIMB to winner))
        cache.remember(board, Policy(), provisional = true)
        assertTrue(cache.incomplete(p))
        assertNull(cache.complete(board, Policy(strict = true), compared))
        assertNull(cache.complete(board.copy(plan = p.reversed()), Policy(), compared))
        val alternative = cache.complete(board, Policy(), compared)
        assertSame(winner, alternative!!.line)
        assertSame(visible, board.route)
        assertFalse(cache.incomplete(p))
        cache.remember(board, Policy(), replace = false)
        assertSame(winner, cache.recall(board, p, Policy())!!.route)
        assertSame(visible, cache.recall(board, p.copy(mode = Strategy.SHORT), Policy())!!.route)
        assertNull(cache.complete(board, Policy(), compared))
    }

    @Test fun improvingClimbLabelsRequireMeasuredGain() {
        val cache = StrategyHistory()
        fun track(height: Double?) = Track(listOf(Place(115.8,28.6,0.0),
            Place(115.81,28.62,height), Place(115.83,28.65,0.0)))
        assertTrue(cache.improvement(track(100.0),track(20.0),Strategy.CLIMB).contains("−80 m"))
        assertFalse(cache.improvement(track(100.0),track(null),Strategy.CLIMB).contains("更平缓"))
    }

    @Test fun previousStrategiesReturnExactlyTheirOriginalGeometryAndUseNewTitle(){
        val cache=StrategyHistory()
        val boards=Strategy.entries.mapIndexed { i, mode ->
            val p=plan.copy(mode=mode)
            Board(p,Track(listOf(p.points.first(),Place(115.81 + i*.001,28.62),p.points.last())))
        }
        boards.forEach { cache.remember(it,Policy()) }
        repeat(3){
            for (board in boards) {
                val restored=cache.recall(boards.last(),board.plan.copy(title="改名"),Policy())!!
                assertSame(board.route,restored.route)
                assertEquals("改名",restored.plan.title)
                assertEquals(board.plan.mode, restored.plan.mode)
            }
        }
    }

    @Test fun editedPlansAndPoliciesCannotInheritAnOldRoute(){
        val cache=StrategyHistory()
        val board=Board(plan,line)
        cache.remember(board,Policy())
        val changes=listOf(plan.reversed(),plan.copy(directLegs=setOf(0)),
            plan.copy(avoid=listOf(AvoidPoint(point=Place(115.81,28.61)))),
            plan.copy(pins=plan.pins+Pin(Place(115.82,28.66),true)))
        for (p in changes) assertNull(cache.recall(board,p,Policy()))
        assertNull(cache.recall(board,plan,Policy(strict=true)))
        assertNull(cache.recall(board.copy(isolated=true),plan,Policy()))
        cache.clear()
        assertNull(cache.recall(board,plan,Policy()))
    }

    @Test fun incompleteResourceTotalsNeverLookReady(){
        val r=OfflinePart("路网",1000,1000)
        val m=OfflinePart("底图",count=52,expected=-1)
        assertEquals(99,r.percent)
        assertNull(m.percent)
        val ready=r.copy(complete=true)
        val stream=offlineSnapshot("one",ready,m,OfflineStateKind.PREPARING)
        assertEquals("准备离线 · 52 项",stream.caption)
        assertEquals("准备离线 99%",stream.copy(map=m.copy(expected=52)).caption)
        assertFalse(stream.kind==OfflineStateKind.READY)
        assertEquals(OfflineStateKind.READY,offlineSnapshot("one",ready,m.copy(complete=true),OfflineStateKind.PREPARING).kind)
    }

    @Test fun mapFailureDoesNotLoseVerifiedRoads(){
        val r=OfflinePart("路网",complete=true)
        val m=OfflinePart("底图",bytes=3500,count=2,expected=10)
        val state=offlineSnapshot("two",r,m,OfflineStateKind.DEGRADED,"连接中断")
        assertTrue(state.roads.complete)
        assertTrue(state.caption.contains("导航可用"))
        assertEquals("连接中断",state.reason)
        assertEquals(3500L,state.map.bytes)
        assertEquals(20,state.progressPct)
    }
}
