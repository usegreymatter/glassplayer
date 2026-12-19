package com.glassplayer.tv

import java.util.Locale

internal enum class SmoothScreen(val id: String) {
    HOME("home"),
    BROWSE("browse"),
    SEARCH("search"),
    DETAIL("detail"),
    PLAYER_OVERLAY("player-overlay")
}

internal data class FrameStats(val frames: Int, val jankPercent: Double, val p50Ms: Double, val p90Ms: Double)

/** Fixed-size frame-time histogram (0.5 ms buckets up to 250 ms). [add] never allocates. */
internal class FrameHistogram {
    private val buckets = IntArray(BUCKETS)
    private var frames = 0
    private var janky = 0

    fun add(durationNs: Long, deadlineNs: Long) {
        if (durationNs <= 0L) return
        buckets[(durationNs / BUCKET_NS).coerceAtMost(BUCKETS - 1L).toInt()]++
        frames++
        if (deadlineNs > 0L && durationNs > deadlineNs) janky++
    }

    /** Stats since the last drain, then resets; null when no frame was drawn. */
    fun drain(): FrameStats? {
        if (frames == 0) return null
        val stats = FrameStats(frames, janky * 100.0 / frames, percentileMs(50), percentileMs(90))
        buckets.fill(0)
        frames = 0
        janky = 0
        return stats
    }

    /** Upper edge of the bucket holding the nearest-rank percentile. */
    private fun percentileMs(percent: Int): Double {
        val rank = (frames.toLong() * percent + 99) / 100
        var seen = 0L
        for (i in buckets.indices) {
            seen += buckets[i]
            if (seen >= rank) return (i + 1) * BUCKET_NS / 1_000_000.0
        }
        return BUCKETS * BUCKET_NS / 1_000_000.0
    }

    private companion object {
        const val BUCKET_NS = 500_000L
        const val BUCKETS = 500
    }
}

/** The periodic flush runs only while a measured screen is up and its activity is not stopped. */
internal fun shouldTick(stopped: Boolean, hasActive: Boolean): Boolean = !stopped && hasActive

/** One visit of a screen; [openedAtMs] is when it was first composed. */
internal class ScreenVisit(val screen: SmoothScreen, val openedAtMs: Long) {
    var contentLogged = false
}

/**
 * Which screen the frames belong to, and what gets logged. The newest active visit owns the frames, so a
 * screen that is still fading out never takes them from its successor.
 */
internal class SmoothnessTracker(
    private val refreshHz: () -> Float,
    private val log: (event: String, detail: String) -> Unit
) {
    private val active = ArrayList<ScreenVisit>()
    private val histogram = FrameHistogram()

    @Synchronized
    fun enter(visit: ScreenVisit) {
        flush()
        active.add(visit)
    }

    @Synchronized
    fun exit(visit: ScreenVisit) {
        if (active.lastOrNull() === visit) flush()
        active.remove(visit)
    }

    @Synchronized
    fun hasActive(): Boolean = active.isNotEmpty()

    @Synchronized
    fun frame(durationNs: Long, deadlineNs: Long) {
        if (active.isNotEmpty()) histogram.add(durationNs, deadlineNs)
    }

    @Synchronized
    fun content(visit: ScreenVisit, nowMs: Long) {
        if (visit.contentLogged) return
        visit.contentLogged = true
        log("screen_open", "screen=${visit.screen.id} ms=${(nowMs - visit.openedAtMs).coerceAtLeast(0L)}")
    }

    @Synchronized
    fun flush() {
        val screen = active.lastOrNull()?.screen ?: return
        val s = histogram.drain() ?: return
        log(
            "screen_frames",
            String.format(
                Locale.US, "screen=%s frames=%d janky=%.1f p50=%.1f p90=%.1f hz=%.2f",
                screen.id, s.frames, s.jankPercent, s.p50Ms, s.p90Ms, refreshHz()
            )
        )
    }
}
