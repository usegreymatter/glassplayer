package com.glassplayer.tv

import java.util.concurrent.atomic.AtomicBoolean

/**
 * MPV's playback-restart event fires after the load AND after every seek. Startup timing must only be closed by
 * the first one of a load, so this guard lets exactly one through until [rearm] (a new load) is called.
 * Thread-safe: libmpv delivers events on its own thread.
 */
class FirstFrameOnce {
    private val armed = AtomicBoolean(true)

    /** True exactly once per load: the caller should log `rendered_first_frame`. */
    fun onPlaybackRestart(): Boolean = armed.compareAndSet(true, false)

    /** A new file is being loaded into the same engine. */
    fun rearm() = armed.set(true)
}
