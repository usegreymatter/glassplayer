package com.glassplayer.tv.hub.data

/**
 * Keeps the Hub's phone server closed while a video from another app waits for an adult. The check and the start
 * happen under one lock, so once [hold] returns no new start can run, including one from a Hub view model that is
 * still being built.
 */
internal object LanExposureHold {
    internal class Started<T>(val value: T)

    private val holders = HashSet<Any>()
    private val running = HashMap<Any, () -> Unit>()

    /** Blocks further starts for as long as [owner] holds, and stops every server started through here. */
    fun hold(owner: Any) {
        val stops = synchronized(this) {
            holders.add(owner)
            running.values.toList().also { running.clear() }
        }
        stops.forEach { it() } // outside the lock: a stop takes the view model's own lock
    }

    @Synchronized
    fun release(owner: Any) {
        holders.remove(owner)
    }

    /** Null = held, and [start] did not run. [stop] is what a later [hold] calls. */
    @Synchronized
    fun <T> startUnlessHeld(server: Any, stop: () -> Unit, start: () -> T): Started<T>? {
        if (holders.isNotEmpty()) return null
        running[server] = stop
        return Started(start())
    }

    /** [server] was stopped by its owner. */
    @Synchronized
    fun forget(server: Any) {
        running.remove(server)
    }
}
