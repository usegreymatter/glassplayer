package com.glassplayer.tv.hub.data

/**
 * Keeps a response that started before an invalidation out of the cache: take [token] before
 * sending the request and store the answer only through [writeIfCurrent].
 */
internal class CacheGeneration {
    private var current = 0L

    @Synchronized
    fun token(): Long = current

    @Synchronized
    fun invalidate(clear: () -> Unit) {
        current++
        clear()
    }

    @Synchronized
    fun writeIfCurrent(token: Long, write: () -> Unit) {
        if (token == current) write()
    }
}
