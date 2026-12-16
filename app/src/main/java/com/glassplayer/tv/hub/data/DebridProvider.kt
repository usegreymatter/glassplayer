package com.glassplayer.tv.hub.data

import java.io.IOException

/**
 * Provider-agnostic Debrid exception carrying HTTP status and single-IP / VPN violation metadata.
 */
open class DebridException(
    val httpCode: Int,
    val isSingleIpViolation: Boolean,
    message: String
) : IOException(message)

/**
 * Provider-agnostic Debrid backend contract (implemented by [RealDebridClient], extensible to
 * TorBox, AllDebrid, Premiumize, or WebDAV without coupling UI or playback orchestration).
 */
interface DebridProvider {
    suspend fun resolveBestCachedStream(
        rankedStreams: List<RankedStream>,
        maxAttempts: Int = 8,
        season: Int? = null,
        episode: Int? = null,
        onProgress: ((String) -> Unit)? = null
    ): ResolvedStreamResult

    suspend fun orderMagnet(magnetOrHash: String): Result<RdTorrent>

    suspend fun getTorrents(
        limit: Int = 50,
        page: Int = 1,
        forceRefresh: Boolean = false
    ): List<RdTorrent>

    suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails>

    suspend fun unrestrictDirectLink(link: String): Result<String>

    suspend fun deleteTorrent(torrentId: String)

    /** Forgets any cached resolution that produced [downloadUrl], e.g. after the player found it dead. */
    fun invalidateResolvedLink(downloadUrl: String) = Unit

    fun clearAllCaches()
}
