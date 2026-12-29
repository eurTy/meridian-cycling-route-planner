package cn.meridian.pocket

import java.io.InterruptedIOException
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Only formal, parsed route candidates live here. Nothing is persisted or logged. */
internal class OnlineCandidateCache(private val now: () -> Long) {
    data class Segment(
        val node: String, val points: List<Place>, val exclusions: List<Pair<Place, Double>>, val policy: Policy
    ) {
        override fun toString() = "OnlineSegment"
    }

    data class Key(val segment: Segment, val scriptHash: String, val parameter: String?) {
        override fun toString() = "OnlineCandidate"
    }

    private class Entry(val line: Track, val saved: Long)
    private val ready = LinkedHashMap<Key, Entry>(16, .75f, true)
    private val running = mutableMapOf<Key, FutureTask<Track>>()
    private var nodes = 0

    @Synchronized fun clear() {
        ready.clear()
        nodes = 0
        // Detach existing requests. Their results cannot repopulate a cleared cache.
        running.clear()
    }

    // Discover optional profiles without loading their BRFs on a cold request.
    // The caller must still match the current script hash before using a line.
    @Synchronized fun available(segment: Segment): Set<String?> {
        val time = now()
        return ready.entries.asSequence()
            .filter { it.key.segment == segment && time - it.value.saved in 0L until TTL_MS }
            .map { it.key.parameter }.toSet()
    }

    @Synchronized fun lookup(key: Key): Track? {
        val hit = ready[key] ?: return null
        if (now() - hit.saved in 0L until TTL_MS) return hit.line
        nodes -= hit.line.nodes.size
        ready.remove(key)
        return null
    }

    private fun save(key: Key, line: Track) {
        val count = line.nodes.size
        if (count > 40_000 || !line.complete || line.source != Provider.ONLINE) return
        while (ready.size >= 24 || nodes + count > 40_000) {
            val oldest = ready.entries.iterator()
            nodes -= oldest.next().value.line.nodes.size
            oldest.remove()
        }
        ready[key] = Entry(line, now())
        nodes += count
    }

    fun candidate(
        key: Key, waitMs: Long, permit: () -> Boolean, solve: () -> Track
    ): Track {
        val started = System.nanoTime()
        while (permit()) {
            val job = FutureTask {
                val line = solve()
                if (!permit()) throw CancellationException()
                line
            }
            val flight = synchronized(this) {
                lookup(key)?.let { return it }
                running.getOrPut(key) { job }
            }
            val owner = job === flight
            try {
                if (owner) job.run()
                val line = if (owner) job.get() else {
                    val left = waitMs - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                    flight.get(left.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                }
                if (!permit()) throw CancellationException()
                if (owner && key.segment.policy.allows(line.nodes)) synchronized(this) {
                    if (running[key] === job) save(key, line)
                }
                return line
            } catch (e: ExecutionException) {
                val cause = e.cause ?: e
                if (!owner && (cause is CancellationException || cause is InterruptedException)) {
                    synchronized(this) { running.remove(key, flight) }
                    continue
                }
                throw cause
            } catch (_: TimeoutException) {
                throw InterruptedIOException()
            } finally {
                if (owner) synchronized(this) { running.remove(key, flight) }
            }
        }
        throw CancellationException()
    }

    private companion object {
        const val TTL_MS = 180_000L
    }
}
