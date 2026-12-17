package com.glassplayer.tv

import kotlin.math.abs

/**
 * Pure frame-rate logic (no Android): the single snap table, DefaultDuration -> fps, and the PTS-span meter.
 * Rate decisions never use wall-clock render counts: at 60 Hz output those quantise to +-0.5 fps and cannot
 * tell 23.976 from 24.000 (0.1 % apart).
 */
object FrameRateSnap {
    /** Canonical cinema/broadcast rates the display policy understands. */
    val TABLE: List<Float> = listOf(23.976f, 24f, 25f, 29.97f, 30f, 47.952f, 48f, 50f, 59.94f, 60f)

    /** Container-declared rates are exact: allow only float noise (0.02 %, well under the 0.1 % 23.976/24 gap). */
    const val DECLARED_REL_TOLERANCE = 2e-4

    /** Raw (decoder/legacy) rates carry measurement noise: nearest table entry within 0.5 %, else null. */
    const val RAW_REL_TOLERANCE = 5e-3

    /** Rates that may get ALWAYS in Auto/MOVIES (they judder on a 60 Hz family output); 29.97/30/59.94/60 never do. */
    val ALWAYS_FAMILY: Set<Float> = setOf(23.976f, 24f, 25f, 47.952f, 48f, 50f)

    fun isAlwaysFamily(fps: Float): Boolean = ALWAYS_FAMILY.any { abs(it - fps) <= 0.01f }

    /** Timestamps are quantised to 1 ms; a span has up to 1 ms error, x1.5 safety. */
    const val PTS_ERROR_SEC = 1.5e-3

    /** Nearest table entry within [relTolerance] of [fps]; null (never a guess) when none. */
    fun snap(fps: Double, relTolerance: Double): Float? {
        if (!fps.isFinite() || fps <= 0.0 || !relTolerance.isFinite()) return null
        val best = TABLE.minByOrNull { abs(it - fps) } ?: return null
        return if (abs(best - fps) <= best * relTolerance) best else null
    }

    /** Matroska DefaultDuration (ns per frame) -> snapped fps; 41708333 -> 23.976, 41666667 -> 24, 20000000 -> 50. */
    fun fromDefaultDurationNs(ns: Long): Float? =
        if (ns <= 0L) null else snap(1_000_000_000.0 / ns, DECLARED_REL_TOLERANCE)

    /** Rate from [frames] presentation timestamps spanning [spanSec]; the tolerance comes from the span (1 ms quantisation). */
    fun fromPtsSpan(frames: Int, spanSec: Double): Float? {
        if (frames < 2 || !spanSec.isFinite() || spanSec <= 0.0) return null
        return snap((frames - 1) / spanSec, PTS_ERROR_SEC / spanSec)
    }
}

/**
 * Accumulates the presentation timestamps (microseconds) of consecutively RENDERED frames and reports the rate
 * once [MIN_FRAMES] frames past the first [DISCARD_US] after a start/seek span a clean run. Not thread safe: callers synchronise.
 * A non-increasing timestamp or a gap > 1.5x the running mean spacing (a dropped/skipped frame, a seek) restarts the window.
 */
class PtsFrameRateMeter {
    private var firstPts = Long.MIN_VALUE
    private var windowStart = Long.MIN_VALUE
    private var last = Long.MIN_VALUE
    private var count = 0
    private var minDelta = Long.MAX_VALUE

    fun reset() {
        firstPts = Long.MIN_VALUE
        restartAt(Long.MIN_VALUE)
        count = 0
    }

    private fun restartAt(ptsUs: Long) {
        windowStart = ptsUs
        last = ptsUs
        count = if (ptsUs == Long.MIN_VALUE) 0 else 1
        minDelta = Long.MAX_VALUE
    }

    /** Feeds one rendered frame; returns the snapped rate once ready (null while collecting or when the rate is not a known one). */
    fun add(ptsUs: Long): Float? {
        if (firstPts == Long.MIN_VALUE) firstPts = ptsUs
        if (ptsUs < firstPts + DISCARD_US) return null
        if (last != Long.MIN_VALUE) {
            val delta = ptsUs - last
            if (delta <= 0L || (minDelta != Long.MAX_VALUE && delta > 1.5 * minDelta)) {
                restartAt(ptsUs) // non-increasing, or a gap against the smallest spacing seen (works from the very first interval)
                return null
            }
            if (minDelta != Long.MAX_VALUE && delta * 1.5 < minDelta) {
                // Everything before was spaced wider than this: those earlier intervals were gaps. Keep only the last frame.
                restartAt(last)
                minDelta = delta
                last = ptsUs
                count = 2
                return null
            }
            if (delta < minDelta) minDelta = delta
        } else {
            windowStart = ptsUs
        }
        last = ptsUs
        count++
        if (count < MIN_FRAMES) return null
        val fps = FrameRateSnap.fromPtsSpan(count, (last - windowStart) / 1_000_000.0)
        if (fps == null && count >= MAX_FRAMES) { // not a known rate: keep the window bounded, retry from here
            windowStart = last
            count = 1
        }
        return fps
    }

    companion object {
        const val MIN_FRAMES = 240
        const val MAX_FRAMES = 2_400
        const val DISCARD_US = 2_000_000L
    }
}
