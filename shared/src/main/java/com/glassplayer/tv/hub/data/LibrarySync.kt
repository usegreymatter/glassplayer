package com.glassplayer.tv.hub.data

import java.io.File

/**
 * Watchlist and position sync for one profile. Trakt is the master: this device keeps a copy, plus the
 * owner's own taps that Trakt has not confirmed yet. A removal can only come from a tap.
 */
class LibrarySync(
    private val profileId: String,
    private val linkedProfileId: String?,
    private val dir: File,
    private val trakt: TraktClient,
    private val session: TraktSession,
    private val clientId: String
) {
    fun tapAdd(mediaType: String, tmdbId: Int): Unit = TODO()

    fun tapRemove(mediaType: String, tmdbId: Int): Unit = TODO()

    /** Keys such as `movie:603` or `tv:1399`: the saved copy with the waiting taps on top. */
    fun watchlist(): Set<String> = TODO()

    /** Position only; history is Trakt's own business. False when it could not be sent. */
    suspend fun reportPosition(entry: WatchProgressEntry, stopped: Boolean): Boolean = TODO()

    /** False when anything failed. A failure keeps the copy and the waiting taps as they were. */
    suspend fun sync(): Boolean = TODO()
}
