package cn.meridian.pocket

import java.util.Locale
import kotlin.math.*

private inline fun measuredRuns(points: List<Place>, gaps: Set<Int>, visit: (Int, Int) -> Unit) {
    var start = -1
    for (i in 0..points.size) {
        val valid = points.getOrNull(i)?.height != null
        if (start >= 0 && (!valid || i in gaps)) {
            visit(start, i - 1)
            start = -1
        }
        if (valid && start < 0) start = i
    }
}

private fun heightAt(p: List<Place>, d: DoubleArray, start: Int, end: Int, at: Double): Double {
    if (at <= d[start]) return p[start].height!!
    if (at >= d[end]) return p[end].height!!
    val idx = d.binarySearch(at, start, end + 1)
    if (idx >= 0) return p[idx].height!!
    val b = -idx - 1
    val a = b - 1
    val z = p[a].height!!
    return z + (p[b].height!! - z) * ((at - d[a]) / (d[b] - d[a]))
}

internal class ElevationAnalysis(
    input: List<Place>, private val d: DoubleArray, gaps: Set<Int>, spans: List<Span>
) {
    private var changed: MutableList<Place>? = null
    private val original = input
    val points: List<Place> get() = changed ?: original
    private val unsupported = mutableSetOf<Int>()
    val gradeGaps: Set<Int>

    private fun replace(index: Int, value: Double?) {
        val p = changed ?: original.toMutableList().also { changed = it }
        p[index] = p[index].copy(height = value)
    }

    private fun z(i: Int) = points[i].height!!
    private fun unsupportedGrade(i: Int, start: Int, end: Int): Boolean {
        val length = d[i] - d[i - 1]
        if (length < 199.5) return false
        val slope = (z(i) - z(i - 1)) / length
        if (abs(slope) <= 0.20) return false
        fun supported(anchor: Int, step: Int): Boolean {
            var j = anchor + step
            while (j in start..end) {
                val span = d[j] - d[anchor]
                val change = z(j) - z(anchor)
                if (abs(span) >= 20 && (abs(span) >= 50 || abs(change) >= 5))
                    return change / span / slope in .75..(1.0 / .75)
                j += step
            }
            return false
        }
        return !supported(i - 1, -1) && !supported(i, 1)
    }

    private fun extremeSlope(a: Int, b: Int): Boolean {
        for (i in a..b) {
            val z = z(i)
            if (i > a) {
                val change = abs(z - z(i - 1))
                if (change >= 6 && change > .35 * (d[i] - d[i - 1])) return true
            }
            for (delta in doubleArrayOf(-50.0, 50.0, -100.0, 100.0)) {
                val x = d[i] + delta
                if (x < d[a] || x > d[b]) continue
                if (abs(heightAt(points, d, a, b, x) - z) > abs(delta) * .30) return true
            }
        }
        return false
    }

    private fun sparseExcursion(a: Int, peak: Int, b: Int): Boolean {
        if (points[a].distance(points[b]) < .9 * (d[b] - d[a])) return false
        var sparseLeft = 0.0
        var sparseRight = 0.0
        var leftError = 0.0
        var rightError = 0.0
        var dominant = false
        for (j in a + 1..b) {
            val anchor = if (j <= peak) a else b
            val relief = z(peak) - z(anchor)
            val expected = z(anchor) + relief * (d[j] - d[anchor]) / (d[peak] - d[anchor])
            val error = abs((z(j) - expected) / relief)
            if (j <= peak) leftError = max(leftError, error) else rightError = max(rightError, error)
            val span = d[j] - d[j - 1]
            if (span < 100) continue
            if (j <= peak) sparseLeft += span else sparseRight += span
            if (j in unsupported && abs(z(j) - z(j - 1)) >= .6 * abs(relief)) dominant = true
        }
        return dominant && min(leftError, rightError) > .1 &&
            sparseLeft >= .5 * (d[peak] - d[a]) && sparseRight >= .5 * (d[b] - d[peak])
    }

    init {
        for (i in input.indices) {
            val z = input[i].height ?: continue
            if (z !in -450.0..9000.0) replace(i, null)
        }
        val barriers = if (spans.isEmpty()) gaps else gaps.toMutableSet().apply {
            for (span in spans) if (span.kind == "bridge" || span.kind == "tunnel")
                addAll((span.start + 1).coerceAtLeast(1)..span.end.coerceAtMost(input.lastIndex))
        }
        measuredRuns(points, barriers) { start, end ->
            for (i in start + 1 until end) {
                val left = d[i] - d[i - 1]
                val right = d[i + 1] - d[i]
                if (max(left, right) > 150) continue
                val a = z(i - 1)
                val b = z(i + 1)
                val h = z(i)
                val jump = min(abs(h - a), abs(h - b))
                if ((h - a) * (h - b) <= 0 || abs(a - b) > max(1.5, .15 * (left + right))) continue
                if ((jump >= 6 && abs(h - a) > .35 * left && abs(h - b) > .35 * right) ||
                    (min(left, right) < 3 && jump > 2 && jump > abs(b - a))) {
                    replace(i, if (left + right > 0) a + (b - a) * left / (left + right) else a)
                }
            }
            for (i in start + 1..end) if (unsupportedGrade(i, start, end)) unsupported.add(i)
            var i = start
            while (++i < end) {
                val h = points[i].height ?: continue
                val sign = sign(h - (points[i - 1].height ?: continue))
                if (sign == 0.0 || sign * (z(i + 1) - h) > 0) continue
                fun shoulder(step: Int, span: Int): Int {
                    var best = i
                    var j = i + step
                    while (j in start..end && abs(d[j] - d[i]) <= span) {
                        val change = sign * (z(best) - (points[j].height ?: break))
                        if (change < -2 || (sign * (h - z(best)) >= 18 && change <= .05 * abs(d[j] - d[best]))) break
                        if (change > 0) best = j
                        j += step
                    }
                    return best
                }
                fun excursion(a: Int, b: Int, wide: Boolean): Boolean {
                    if (b - a < 3 || a == i || b == i) return false
                    val prominence = min(sign * (h - z(a)), sign * (h - z(b)))
                    if (prominence < (if (wide) 40 else 18) || abs(z(a) - z(b)) > max(6.0, .35 * prominence)) return false
                    return if (wide) sparseExcursion(a, i, b) else extremeSlope(a, b)
                }
                var a = shoulder(-1, 400)
                var b = shoulder(1, 400)
                if (!excursion(a, b, false)) {
                    if (i !in unsupported && i + 1 !in unsupported) continue
                    a = shoulder(-1, 1500)
                    b = shoulder(1, 1500)
                    if (!excursion(a, b, true)) continue
                }
                for (j in a + 1 until b) replace(j, null)
                i = b
            }
        }
        gradeGaps = if (unsupported.isEmpty()) gaps else gaps + unsupported
    }
}

private class HeightCursor(
    private val p: List<Place>, private val d: DoubleArray, start: Int, private val end: Int
) {
    private var i = start
    operator fun invoke(at: Double): Double {
        while (i < end && d[i + 1] <= at) i++
        val z = p[i].height!!
        if (i == end || d[i] >= at) return z
        return z + (p[i + 1].height!! - z) * ((at - d[i]) / (d[i + 1] - d[i]))
    }
}

internal fun steepIntervals(points: List<Place>, d: DoubleArray, gaps: Set<Int>): List<RouteRisk> {
    val result = mutableListOf<RouteRisk>()
    val width = 100.0
    val threshold = 8.0
    val cutoff = threshold - 1e-8
    measuredRuns(points, gaps) { start, end ->
        if (d[end] - d[start] < 199.5) return@measuredRuns
        var first = 0.0
        var last = 0.0
        var direction = 0
        var cursor = start
        fun flush() {
            if (direction == 0) return
            while (cursor < end && d[cursor + 1] <= first) cursor++
            var tail = cursor
            while (tail < end && d[tail] < last) tail++
            fun below(i: Int) = direction * (points[i].height!! - points[i - 1].height!!) * 100 <
                cutoff * (d[i] - d[i - 1])
            val from = first
            val to = last
            while (cursor < tail && d[cursor + 1] <= from + width && below(cursor + 1)) first = d[++cursor]
            while (tail > cursor && d[tail - 1] >= to - width && below(tail)) last = d[--tail]
            val length = last - first
            if (length >= 199.5) {
                val delta = heightAt(points, d, start, end, last) - heightAt(points, d, start, end, first)
                val average = delta * 100 / length
                if (direction * average >= cutoff) {
                    val title = if (direction > 0) "陡上坡" else "陡下坡"
                    val label = String.format(Locale.US, "%s %.1f%% · %d m", title, abs(average), length.roundToInt())
                    val mid = (first + last) * .5
                    val idx = d.binarySearch(mid, cursor, tail + 1)
                    val location = if (idx >= 0) points[idx] else {
                        val b = -idx - 1
                        val a = b - 1
                        val t = (mid - d[a]) / (d[b] - d[a])
                        Place(points[a].lon + (points[b].lon - points[a].lon) * t,
                            points[a].lat + (points[b].lat - points[a].lat) * t,
                            heightAt(points, d, a, b, mid))
                    }
                    result.add(RouteRisk("steep_" + result.size, "steep", label, cursor, tail, first, last,
                        location, length, average, delta))
                }
            }
            direction = 0
        }

        val left = HeightCursor(points, d, start, end)
        val right = HeightCursor(points, d, start, end)
        fun grade(x: Double) = (right(x + width) - left(x)) * 100 / width
        val limit = d[end] - width
        var x = d[start]
        var g = grade(x)
        var u = start + 1
        var v = start + 1
        fun include(dir: Int, y: Double, h: Double) {
            val p = dir * g
            val q = dir * h
            if (max(p, q) < cutoff || min(p, q) > 35) return
            fun crossing(at: Double) = x + (y - x) * (at - p) / (q - p)
            val a = when { p < cutoff -> crossing(threshold); p > 35 -> crossing(35.0); else -> x }
            val b = when { q < cutoff -> crossing(threshold); q > 35 -> crossing(35.0); else -> y }
            if (a > b) return
            if (direction != 0 && (dir != direction || a - last > 150)) flush()
            if (direction == 0) first = a
            direction = dir
            last = b + width
        }
        while (v < end && d[v] <= d[start] + width) v++
        while (x < limit) {
            val y = minOf(d[u], d[v] - width, limit)
            if (u < end && d[u] <= y) u++
            if (v < end && d[v] - width <= y) v++
            if (y <= x) continue
            val h = grade(y)
            if (max(abs(g), abs(h)) >= cutoff) {
                val firstSign = if (g <= h) -1 else 1
                include(firstSign, y, h)
                include(-firstSign, y, h)
            }
            if (abs(h) > 35) flush()
            x = y
            g = h
        }
        flush()
    }
    return result
}

data class ElevationSample(val fraction: Double, val height: Double, val gradePct: Double?, val gap: Boolean)

class ElevationProfile internal constructor(
    points: List<Place>, private val d: DoubleArray, gaps: Set<Int>, observed: Boolean
) {
    val samples: List<ElevationSample>
    val minHeight: Double
    val maxHeight: Double
    private val grades = if (observed) FloatArray(d.size) { Float.NaN } else FloatArray(0)

    init {
        if (!observed) {
            samples = emptyList()
            minHeight = 0.0
            maxHeight = 0.0
        } else {
            measuredRuns(points, gaps) { start, end ->
                val width = min(50.0, d[end] - d[start])
                if (width >= 3) {
                    val from = HeightCursor(points, d, start, end)
                    val initial = heightAt(points, d, start, end, d[start] + width)
                    for (i in start + 1..end) {
                        val x = max(d[start], d[i] - width)
                        val to = if (d[i] - d[start] >= width) points[i].height!! else initial
                        grades[i] = ((to - from(x)) * 100 / width).toFloat()
                    }
                }
            }
            val out = ArrayList<ElevationSample>()
            val total = d.last()
            var bucket = -1
            var minimum = -1
            var maximum = -1
            var last = -1
            var prev = -1
            var lastGap = -1
            fun emit(i: Int) {
                if (i <= prev) return
                val height = points[i].height ?: return
                val gap = lastGap > prev || (prev >= 0 && !grades[i].isFinite())
                val grade = if (gap || !grades[i].isFinite()) null else grades[i].toDouble()
                out += ElevationSample(d[i] / total, height, grade, gap)
                prev = i
            }
            fun flush() {
                emit(min(minimum, maximum))
                emit(max(minimum, maximum))
            }
            for (i in points.indices) {
                val height = points[i].height
                if (height == null || i in gaps) {
                    flush()
                    emit(last)
                    lastGap = i
                    bucket = -1
                }
                if (height == null) continue
                val b = (d[i] * 256.0 / total).toInt()
                if (bucket != b) {
                    flush()
                    if (bucket == -1) emit(i)
                    bucket = b
                    minimum = i
                    maximum = i
                } else {
                    if (height < points[minimum].height!!) minimum = i
                    if (height > points[maximum].height!!) maximum = i
                }
                last = i
            }
            flush()
            emit(last)
            samples = out
            minHeight = samples.minOf { it.height }
            maxHeight = samples.maxOf { it.height }
        }
    }

    fun gradeAt(fraction: Double): Double? {
        if (grades.isEmpty()) return null
        val idx = d.binarySearch(fraction.coerceIn(0.0, 1.0) * d.last())
        val i = if (idx >= 0) idx.coerceAtLeast(1) else -idx - 1
        return grades[i].takeIf { it.isFinite() }?.toDouble()
    }
}
