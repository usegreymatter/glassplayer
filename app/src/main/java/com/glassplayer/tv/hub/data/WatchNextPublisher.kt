package com.glassplayer.tv.hub.data

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram

/**
 * Safe wrapper around Google TV / Android TV's `WatchNextProgram` provider.
 * All ContentResolver calls are wrapped in `runCatching` so non-Google-TV devices
 * and JVM unit tests never crash.
 */
object WatchNextPublisher {

    private const val TAG = "WatchNextPublisher"
    private const val MAX_SYNC_ENTRIES = 8

    fun buildDeepLinkUri(mediaType: String, tmdbId: Int): Uri =
        Uri.parse("glassplayer://detail/${mediaType.lowercase()}/$tmdbId")

    fun buildInternalProviderId(mediaType: String, tmdbId: Int): String =
        "${mediaType.lowercase()}:$tmdbId"

    fun posterAspectRatioFor(entry: WatchProgressEntry): Int =
        if (!entry.backdropPath.isNullOrBlank()) {
            TvContractCompat.WatchNextPrograms.ASPECT_RATIO_16_9
        } else {
            TvContractCompat.WatchNextPrograms.ASPECT_RATIO_2_3
        }

    /**
     * Full reconcile for [profileId]: publishes its recent Continue Watching and removes every
     * other Watch Next row of this app (other profiles, legacy ids), even when [entries] is empty.
     */
    fun syncAllContinueWatching(context: Context, profileId: String, entries: List<WatchProgressEntry>): Int {
        val selected = WatchNextPlan.select(entries)
        runCatching {
            val appContext = context.applicationContext
            val existing = existingPrograms(appContext)
            val plan = WatchNextPlan.reconcile(
                selected.map { WatchNextPlan.providerId(profileId, it.mediaType, it.tmdbId) },
                existing.keys
            )
            plan.remove.forEach { id ->
                existing[id]?.let {
                    appContext.contentResolver.delete(TvContractCompat.buildWatchNextProgramUri(it), null, null)
                }
            }
        }
        var published = 0
        selected.forEach { if (publishWatchNext(context, profileId, it)) published++ }
        return published
    }

    @SuppressLint("RestrictedApi")
    fun publishWatchNext(context: Context, profileId: String, entry: WatchProgressEntry): Boolean = runCatching {
        if (entry.isCompleted) {
            return@runCatching removeWatchNext(context, profileId, entry.tmdbId, entry.mediaType)
        }
        val appContext = context.applicationContext
        val resolver = appContext.contentResolver
        val providerId = WatchNextPlan.providerId(profileId, entry.mediaType, entry.tmdbId)

        val builder = WatchNextProgram.Builder()
            .setType(
                if (entry.mediaType.equals("tv", ignoreCase = true)) {
                    TvContractCompat.WatchNextPrograms.TYPE_TV_EPISODE
                } else {
                    TvContractCompat.WatchNextPrograms.TYPE_MOVIE
                }
            )
            .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
            .setLastEngagementTimeUtcMillis(entry.updatedAtMs)
            .setTitle(entry.title)
            .setIntentUri(buildDeepLinkUri(entry.mediaType, entry.tmdbId))
            .setInternalProviderId(providerId)

        if (entry.mediaType.equals("tv", ignoreCase = true)) {
            entry.season?.let { builder.setSeasonNumber(it) }
            entry.episode?.let { builder.setEpisodeNumber(it) }
            entry.episodeTitle?.takeIf { it.isNotBlank() }?.let { builder.setEpisodeTitle(it) }
        }
        if (entry.durationMs > 0L) {
            builder.setDurationMillis(entry.durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }
        if (entry.positionMs > 0L) {
            builder.setLastPlaybackPositionMillis(entry.positionMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }
        val artUrl = tmdbImageUrl(entry.backdropPath ?: entry.posterPath, "w780")
        if (!artUrl.isNullOrBlank()) {
            builder.setPosterArtUri(Uri.parse(artUrl))
            builder.setPosterArtAspectRatio(posterAspectRatioFor(entry))
        }

        val values = builder.build().toContentValues()
        val existingId = findExistingProgramId(appContext, providerId)
        if (existingId != null) {
            val uri = TvContractCompat.buildWatchNextProgramUri(existingId)
            resolver.update(uri, values, null, null) > 0
        } else {
            resolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, values) != null
        }
    }.onFailure { err ->
        runCatching { Log.w(TAG, "publishWatchNext failed: ${err.message}") }
    }.getOrDefault(false)

    fun removeWatchNext(context: Context, profileId: String, tmdbId: Int, mediaType: String): Boolean = runCatching {
        val appContext = context.applicationContext
        val providerId = WatchNextPlan.providerId(profileId, mediaType, tmdbId)
        val existingId = findExistingProgramId(appContext, providerId) ?: return@runCatching true
        val uri = TvContractCompat.buildWatchNextProgramUri(existingId)
        appContext.contentResolver.delete(uri, null, null) > 0
    }.getOrDefault(false)

    private fun findExistingProgramId(context: Context, internalProviderId: String): Long? =
        existingPrograms(context)[internalProviderId]

    /** internalProviderId -> row id for every Watch Next row this app owns. */
    private fun existingPrograms(context: Context): Map<String, Long> {
        val out = HashMap<String, Long>()
        val projection = arrayOf(
            TvContractCompat.WatchNextPrograms._ID,
            TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID
        )
        context.contentResolver.query(
            TvContractCompat.WatchNextPrograms.CONTENT_URI,
            projection,
            null,
            null,
            null
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(TvContractCompat.WatchNextPrograms._ID)
            val providerIdx = cursor.getColumnIndex(TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID)
            if (idIdx < 0 || providerIdx < 0) return out
            while (cursor.moveToNext()) {
                val pid = cursor.getString(providerIdx) ?: continue
                out[pid] = cursor.getLong(idIdx)
            }
        }
        return out
    }
}
