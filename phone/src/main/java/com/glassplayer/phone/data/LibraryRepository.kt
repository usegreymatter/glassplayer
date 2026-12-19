package com.glassplayer.phone.data

import com.glassplayer.phone.ApiException
import com.glassplayer.phone.auth.AuthRepository
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.TraktClient
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONException
import java.io.IOException

data class ContinueItem(
    val media: MediaItemMeta,
    val progressPercent: Float,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null
)

/** The user's Trakt library, online only. TMDB adds posters and localised titles. */
class LibraryRepository(
    private val clientId: String,
    private val trakt: TraktClient,
    private val auth: AuthRepository,
    private val tmdb: TmdbApi
) {
    private val lookups = Semaphore(6)

    suspend fun continueWatching(): List<ContinueItem> {
        val entries = auth.authedCall { trakt.pullPlaybackProgress(clientId, it) }
            .sortedByDescending { it.updatedAtMs }
        return coroutineScope {
            entries.map { entry ->
                async {
                    val fromTrakt = MediaItemMeta(
                        tmdbId = entry.tmdbId,
                        imdbId = entry.imdbId,
                        mediaType = entry.mediaType,
                        title = entry.title
                    )
                    ContinueItem(
                        enrich(fromTrakt),
                        entry.progressPercent,
                        entry.season,
                        entry.episode,
                        entry.episodeTitle
                    )
                }
            }.awaitAll()
        }
    }

    suspend fun watchlist(): List<MediaItemMeta> {
        val items = traktWatchlist()
        return coroutineScope { items.map { async { enrich(it) } }.awaitAll() }
    }

    suspend fun isInWatchlist(tmdbId: Int, mediaType: String): Boolean =
        traktWatchlist().any { it.tmdbId == tmdbId && it.mediaType.equals(mediaType, ignoreCase = true) }

    suspend fun addToWatchlist(tmdbId: Int, mediaType: String) {
        auth.authedCall { trakt.addToWatchlist(clientId, it, tmdbId, mediaType) }
    }

    suspend fun removeFromWatchlist(tmdbId: Int, mediaType: String) {
        auth.authedCall { trakt.removeFromWatchlist(clientId, it, tmdbId, mediaType) }
    }

    /** For a show, leaving out [season] and [episode] marks the whole show as watched. */
    suspend fun markWatched(tmdbId: Int, mediaType: String, season: Int? = null, episode: Int? = null) {
        auth.authedCall { trakt.markWatched(clientId, it, tmdbId, mediaType, season, episode) }
    }

    private suspend fun traktWatchlist() =
        auth.authedCall { trakt.pullWatchlist(clientId, it, failOnError = true) }

    /** A failed lookup keeps the Trakt title: one missing poster must not fail the whole list. */
    private suspend fun enrich(item: MediaItemMeta): MediaItemMeta = lookups.withPermit {
        try {
            val found = tmdb.details(item.tmdbId, item.mediaType)
            item.copy(
                title = found.title.ifBlank { item.title },
                year = found.year ?: item.year,
                overview = found.overview,
                posterPath = found.posterPath
            )
        } catch (e: IOException) {
            item
        } catch (e: ApiException) {
            item
        } catch (e: JSONException) {
            item
        }
    }
}
