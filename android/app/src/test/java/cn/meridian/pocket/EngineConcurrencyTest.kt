package cn.meridian.pocket

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineConcurrencyTest {
    @Test fun parallelReadersKeepIndependentProfilesAndLogOnlyMeasurements() {
        val root = testEngineRoot
        val store = SegmentStore(root)
        val events = CopyOnWriteArrayList<String>()
        val engine = Engine(root) { events.add(it) }
        val pool = Executors.newFixedThreadPool(2)
        val bothReading = CyclicBarrier(2)
        try {
            val modes = listOf(Strategy.SHORT, Strategy.CLIMB)
            val pending = modes.associateWith { mode ->
                pool.submit<Track> {
                    store.withRoads {
                        bothReading.await(5, TimeUnit.SECONDS)
                        engine.solve(0, mode, null, Demo.points())
                    }
                }
            }
            val parallel = pending.mapValues { (_, future) -> future.get(40, TimeUnit.SECONDS) }
            assertEquals(2, events.size)
            for ((mode, track) in parallel) {
                val format = Regex("""localSolve id=0 mode=${mode.name} ctorMs=\d+ doRunMs=\d+ postMs=\d+ nodes=${track.nodes.size} result=ok""")
                assertTrue(events.any { format.matches(it) })
                assertEquals(engine.solve(0, mode, null, Demo.points()).nodes, track.nodes)
            }
        } finally {
            engine.close()
            pool.shutdownNow()
        }
    }
}
