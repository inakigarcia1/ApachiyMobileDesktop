package com.nuvio.app.features.autosync

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Final timing for an accepted match: the subtitle's own timing plus an offset that stays constant
 * between act breaks. Releases differ by a second or two per ad break, and the reference holds cues
 * no translation has ("[footsteps approaching]"), so moving each line to its paired reference cue
 * showed lines seconds early or late. Here one line that disagrees with its neighbours cannot move.
 */
internal object AutoSyncStepOffsets {
    private const val STEP_MS = 100L
    private const val MAX_RESIDUAL_MS = 6_000L
    private const val MISS_MS = 400.0

    // In units of "one line that lands nowhere near a reference start".
    private const val DRIFT_COST = 0.3
    private const val JUMP_COST = 3.0

    fun apply(
        result: AutoSyncTimelineRetimeResult,
        referenceStartsMs: List<Long>,
    ): AutoSyncTimelineRetimeResult {
        if (referenceStartsMs.isEmpty() || result.cues.isEmpty()) return result
        val scale = result.alignmentScale
        val base = LongArray(result.cues.size) {
            (result.cues[it].originalStartTimeMs * scale + result.alignmentInterceptMs).roundToLong()
        }
        val residuals = residuals(base, referenceStartsMs.sorted().toLongArray())
        val starts = LongArray(base.size) { (base[it] + residuals[it]).coerceAtLeast(0L) }
        for (i in 1 until starts.size) starts[i] = max(starts[i], starts[i - 1])
        val cues = result.cues.mapIndexed { i, cue ->
            var end = starts[i] + ((cue.originalEndTimeMs - cue.originalStartTimeMs) * scale).roundToLong()
            val next = result.cues.getOrNull(i + 1)
            // An offset that steps back must not stack two lines that were sequential in the file.
            if (next != null && cue.originalEndTimeMs <= next.originalStartTimeMs) end = min(end, starts[i + 1])
            cue.copy(startTimeMs = starts[i], endTimeMs = max(end, starts[i] + 1L))
        }
        return result.copy(cues = cues, followsSteps = true)
    }

    /** Cheapest path through (line, offset): misses cost up to 1, changing the offset costs extra. */
    private fun residuals(startsMs: LongArray, referenceMs: LongArray): LongArray {
        val states = (2 * MAX_RESIDUAL_MS / STEP_MS + 1).toInt()
        fun residual(state: Int) = state * STEP_MS - MAX_RESIDUAL_MS
        var cost = DoubleArray(states)
        val from = Array(startsMs.size) { IntArray(states) }
        for (i in startsMs.indices) {
            val cheapest = cost.indices.minBy { cost[it] }
            val next = DoubleArray(states)
            for (s in 0 until states) {
                var best = cost[s]
                var origin = s
                fun consider(state: Int, candidate: Double) {
                    if (candidate < best) { best = candidate; origin = state }
                }
                consider(cheapest, cost[cheapest] + JUMP_COST)
                if (s > 0) consider(s - 1, cost[s - 1] + DRIFT_COST)
                if (s < states - 1) consider(s + 1, cost[s + 1] + DRIFT_COST)
                from[i][s] = origin
                next[s] = best + min(distance(referenceMs, startsMs[i] + residual(s)) / MISS_MS, 1.0)
            }
            cost = next
        }
        var state = cost.indices.minBy { cost[it] }
        val out = LongArray(startsMs.size)
        for (i in startsMs.indices.reversed()) {
            out[i] = residual(state)
            state = from[i][state]
        }
        return out
    }

    private fun distance(sorted: LongArray, x: Long): Long {
        var lo = 0
        var hi = sorted.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid] < x) lo = mid + 1 else hi = mid
        }
        val after = if (lo < sorted.size) abs(sorted[lo] - x) else Long.MAX_VALUE
        val before = if (lo > 0) abs(sorted[lo - 1] - x) else Long.MAX_VALUE
        return min(after, before)
    }
}

/** Where the match moves [timeMs]. With act-break steps no single transform fits, so follow the nearest line. */
internal fun AutoSyncTimelineRetimeResult.retimedTimeMs(timeMs: Long): Long {
    val nearest = if (followsSteps) cues.minByOrNull { abs(it.originalStartTimeMs - timeMs) } else null
    return if (nearest != null) {
        timeMs + nearest.startTimeMs - nearest.originalStartTimeMs
    } else {
        (timeMs * alignmentScale + alignmentInterceptMs).roundToLong()
    }
}
