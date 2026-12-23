package com.glassplayer.tv.hub.data

import android.content.Context
import okhttp3.OkHttpClient
import java.io.File

/**
 * Local JSON-backed persistence for Continue Watching, Watchlist, Quality Radar,
 * Per-Show Track Preferences, and Offline Home Cache.
 * Local file persistence uses a self-contained pure-Kotlin JSON encoder/decoder so it is 100%
 * testable on the JVM without Android framework stubs.
 * Trakt OAuth2 & scrobble HTTP calls delegate to [TraktClient].
 */
class WatchProgressStore(
    private val storageFile: File,
    httpClient: OkHttpClient? = null,
    val trakt: TraktClient = TraktClient(httpClient = httpClient ?: HubHttpClient.shared)
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, FILE_NAME))

    private val entries = LinkedHashMap<String, WatchProgressEntry>()
    private var loaded = false

    @Volatile
    private var activeProfileId: String = CredentialStore.DEFAULT_PROFILE_ID

    private val baseDir: File get() = storageFile.parentFile ?: File(".")
    private fun activeDir(): File =
        if (activeProfileId == CredentialStore.DEFAULT_PROFILE_ID) {
            baseDir
        } else {
            File(File(baseDir, "profiles"), sanitizeProfileId(activeProfileId))
        }

    private fun activeProgressFile(): File =
        if (activeProfileId == CredentialStore.DEFAULT_PROFILE_ID) {
            storageFile
        } else {
            File(activeDir(), storageFile.name)
        }

    private val watchlistFile: File get() = File(activeDir(), WATCHLIST_FILE_NAME)
    private val homeCacheFile: File get() = File(activeDir(), HOME_CACHE_FILE_NAME)
    private val radarFile: File get() = File(activeDir(), QUALITY_RADAR_FILE_NAME)
    private val showTrackPrefsFile: File get() = File(activeDir(), SHOW_TRACK_PREFS_FILE_NAME)
    private val subtitleDelaysFile: File get() = File(activeDir(), SUBTITLE_DELAYS_FILE_NAME)
    private val hiddenItemsFile: File get() = File(activeDir(), HIDDEN_ITEMS_FILE_NAME)

    private val watchlist = LinkedHashMap<String, WatchlistItem>()
    private var watchlistLoaded = false
    private val radarItems = LinkedHashMap<String, QualityRadarItem>()
    private var radarLoaded = false
    private val showTrackPrefs = LinkedHashMap<String, ShowTrackPreference>()
    private var showTrackPrefsLoaded = false
    private val subtitleDelays = LinkedHashMap<String, Double>()
    private var subtitleDelaysLoaded = false
    private val frameRateOverrides = LinkedHashMap<String, String>()
    private var frameRateOverridesLoaded = false
    private val frameRateOverridesFile: File get() = File(activeDir(), FRAME_RATE_OVERRIDES_FILE_NAME)
    private val hiddenKeys = LinkedHashSet<String>()
    private var hiddenLoaded = false

    fun getActiveProfileId(): String = activeProfileId

    /** The active profile's data directory (per-profile side files such as last-good streams live here). */
    fun profileDirectory(): File = activeDir()

    @Synchronized
    fun setActiveProfileId(profileId: String) {
        val clean = profileId.trim().ifEmpty { CredentialStore.DEFAULT_PROFILE_ID }
        if (clean == activeProfileId) return
        activeProfileId = clean
        entries.clear()
        loaded = false
        watchlist.clear()
        watchlistLoaded = false
        radarItems.clear()
        radarLoaded = false
        showTrackPrefs.clear()
        showTrackPrefsLoaded = false
        subtitleDelays.clear()
        subtitleDelaysLoaded = false
        frameRateOverrides.clear()
        frameRateOverridesLoaded = false
        hiddenKeys.clear()
        hiddenLoaded = false
    }

    /** True when a write captured for [expectedProfileId] may still land in the active profile. Call under the lock. */
    private fun profileMatches(expectedProfileId: String?): Boolean =
        expectedProfileId == null ||
            expectedProfileId.trim().ifEmpty { CredentialStore.DEFAULT_PROFILE_ID } == activeProfileId

    /**
     * Writes [entry] into the active profile. [expectedProfileId] is validated INSIDE the lock, so a late
     * write after a profile switch is dropped. [gate] may refuse; it covers the memory put, never the disk.
     */
    @Synchronized
    fun upsertProgress(entry: WatchProgressEntry, expectedProfileId: String? = null, gate: (() -> Unit) -> Boolean = { it(); true }): Boolean {
        if (!profileMatches(expectedProfileId)) return false
        ensureLoaded()
        val sanitized = entry.copy(
            positionMs = entry.positionMs.coerceAtLeast(0L),
            durationMs = entry.durationMs.coerceAtLeast(0L)
        )
        val existing = entries[sanitized.storageKey]
        // Reject stale out-of-order IO writes so a delayed 15s tick never overwrites a newer exit/completion save
        if (existing != null && sanitized.updatedAtMs < existing.updatedAtMs) {
            return false
        }
        if (!gate { entries[sanitized.storageKey] = sanitized }) return false
        runCatching { persistLocked() }
        return true
    }

    @Synchronized
    fun getEntry(
        tmdbId: Int,
        mediaType: String,
        season: Int? = null,
        episode: Int? = null
    ): WatchProgressEntry? {
        ensureLoaded()
        val key = buildKey(tmdbId, mediaType, season, episode)
        return entries[key]
    }

    @Synchronized
    fun getAllEntries(): List<WatchProgressEntry> {
        ensureLoaded()
        return entries.values.sortedByDescending { it.updatedAtMs }
    }

    /**
     * Returns in-progress items suitable for the Continue Watching rail:
     * - Excludes completed items (>= 90%)
     * - Excludes barely-started items (< 3% or positionMs < 30s when duration > 0)
     * - For TV shows, keeps only the most recently watched episode per show
     * - Sorted by most recently updated first
     */
    @Synchronized
    fun getContinueWatching(limit: Int = 20): List<WatchProgressEntry> {
        ensureLoaded()
        val eligible = entries.values.filter { isResumable(it) }.sortedByDescending { it.updatedAtMs }
        val dedupedByShow = LinkedHashMap<String, WatchProgressEntry>()
        for (item in eligible) {
            val groupKey = if (item.mediaType.equals("tv", ignoreCase = true)) {
                "tv:${item.tmdbId}"
            } else {
                item.storageKey
            }
            if (groupKey !in dedupedByShow) {
                dedupedByShow[groupKey] = item
            }
        }
        return dedupedByShow.values.take(limit.coerceAtLeast(1))
    }

    @Synchronized
    fun markCompleted(
        tmdbId: Int,
        mediaType: String,
        season: Int? = null,
        episode: Int? = null
    ) {
        ensureLoaded()
        val key = buildKey(tmdbId, mediaType, season, episode)
        val existing = entries[key] ?: return
        val completedPos = if (existing.durationMs > 0L) existing.durationMs else existing.positionMs
        entries[key] = existing.copy(
            positionMs = completedPos,
            updatedAtMs = System.currentTimeMillis()
        )
        persistLocked()
    }

    @Synchronized
    fun removeEntry(
        tmdbId: Int,
        mediaType: String,
        season: Int? = null,
        episode: Int? = null
    ) {
        ensureLoaded()
        if (entries.remove(buildKey(tmdbId, mediaType, season, episode)) != null) {
            persistLocked()
        }
    }

    /**
     * Dismisses a movie or TV show from Continue Watching (for TV shows, removes all episode entries for that show).
     */
    @Synchronized
    fun removeProgress(tmdbId: Int, mediaType: String) {
        removeTitleProgress(tmdbId, mediaType)
    }

    /**
     * Removes all progress entries for a movie or TV show so it disappears from Continue Watching.
     */
    @Synchronized
    fun removeTitleProgress(tmdbId: Int, mediaType: String, expectedProfileId: String? = null): Boolean {
        if (!profileMatches(expectedProfileId)) return false
        ensureLoaded()
        val lowerType = mediaType.lowercase()
        val removed = if (lowerType == "tv") {
            val prefix = "tv:$tmdbId"
            val keysToRemove = entries.keys.filter { it == prefix || it.startsWith("$prefix:") }
            keysToRemove.forEach { entries.remove(it) }
            keysToRemove.isNotEmpty()
        } else {
            entries.remove("$lowerType:$tmdbId") != null
        }
        if (removed) {
            persistLocked()
        }
        return true
    }

    /**
     * Marks a movie or TV show as watched/completed so it clears Continue Watching and shows as watched.
     */
    @Synchronized
    fun markTitleWatched(meta: MediaItemMeta, expectedProfileId: String? = null): Boolean {
        if (!profileMatches(expectedProfileId)) return false
        ensureLoaded()
        val now = System.currentTimeMillis()
        val fallbackDurationMs = (meta.runtimeMin?.takeIf { it > 0 }?.toLong()?.times(60_000L)) ?: 60_000L
        val lowerType = meta.mediaType.lowercase()
        if (lowerType == "tv") {
            val prefix = "tv:${meta.tmdbId}"
            val matchingKeys = entries.keys.filter { it == prefix || it.startsWith("$prefix:") }
            if (matchingKeys.isNotEmpty()) {
                for (key in matchingKeys) {
                    val existing = entries[key] ?: continue
                    val dur = if (existing.durationMs > 0L) existing.durationMs else fallbackDurationMs
                    entries[key] = existing.copy(
                        positionMs = dur,
                        durationMs = dur,
                        updatedAtMs = now
                    )
                }
            } else {
                entries[prefix] = WatchProgressEntry(
                    tmdbId = meta.tmdbId,
                    imdbId = meta.imdbId,
                    mediaType = "tv",
                    title = meta.title,
                    posterPath = meta.posterPath,
                    backdropPath = meta.backdropPath,
                    positionMs = fallbackDurationMs,
                    durationMs = fallbackDurationMs,
                    updatedAtMs = now,
                    percentOnly = false
                )
            }
        } else {
            val key = "$lowerType:${meta.tmdbId}"
            val existing = entries[key]
            val dur = existing?.durationMs?.takeIf { it > 0L } ?: fallbackDurationMs
            entries[key] = WatchProgressEntry(
                tmdbId = meta.tmdbId,
                imdbId = meta.imdbId ?: existing?.imdbId,
                mediaType = lowerType,
                title = meta.title.ifBlank { existing?.title ?: "" },
                posterPath = meta.posterPath ?: existing?.posterPath,
                backdropPath = meta.backdropPath ?: existing?.backdropPath,
                positionMs = dur,
                durationMs = dur,
                updatedAtMs = now,
                percentOnly = false
            )
        }
        persistLocked()
        return true
    }

    /**
     * Returns a map of `episodeNumber -> WatchProgressEntry` for a specific TV show & season.
     */
    @Synchronized
    fun getEpisodeProgressMap(tmdbId: Int, season: Int): Map<Int, WatchProgressEntry> {
        ensureLoaded()
        val result = LinkedHashMap<Int, WatchProgressEntry>()
        for (entry in entries.values) {
            if (entry.mediaType.equals("tv", ignoreCase = true) &&
                entry.tmdbId == tmdbId &&
                entry.season == season
            ) {
                result[entry.episode ?: continue] = entry
            }
        }
        return result
    }

    /**
     * Computes the next unwatched `(seasonNumber, episodeNumber)` across seasons (supporting cross-season S(n+1)E1 advance).
     * Ignores specials (`seasonNumber <= 0`) and returns `null` when all episodes are completed or seasons is empty.
     */
    @Synchronized
    fun getNextUnwatchedEpisode(
        tmdbId: Int,
        seasons: List<TvSeasonSummary>
    ): Pair<Int, Int>? {
        ensureLoaded()
        val regularSeasons = seasons
            .filter { it.seasonNumber > 0 && it.episodeCount > 0 }
            .sortedBy { it.seasonNumber }
        if (regularSeasons.isEmpty()) return null

        for (season in regularSeasons) {
            val epMap = getEpisodeProgressMap(tmdbId, season.seasonNumber)
            for (ep in 1..season.episodeCount) {
                val progress = epMap[ep]
                if (progress == null || !progress.isCompleted) {
                    return season.seasonNumber to ep
                }
            }
        }
        return null
    }

    // --- Watchlist ("My List") Persistence ---

    @Synchronized
    fun addToWatchlist(item: WatchlistItem, expectedProfileId: String? = null, gate: (() -> Unit) -> Boolean = { it(); true }): Boolean {
        if (!profileMatches(expectedProfileId)) return false
        ensureWatchlistLoaded()
        val key = watchlistKey(item.tmdbId, item.mediaType)
        if (!gate { watchlist[key] = item }) return false
        persistWatchlistLocked()
        return true
    }

    @Synchronized
    fun removeFromWatchlist(tmdbId: Int, mediaType: String, expectedProfileId: String? = null, gate: (() -> Unit) -> Boolean = { it(); true }): Boolean {
        if (!profileMatches(expectedProfileId)) return false
        ensureWatchlistLoaded()
        var removed = false
        if (!gate { removed = watchlist.remove(watchlistKey(tmdbId, mediaType)) != null }) return false
        if (removed) persistWatchlistLocked()
        return true
    }

    @Synchronized
    fun isInWatchlist(tmdbId: Int, mediaType: String): Boolean {
        ensureWatchlistLoaded()
        return watchlistKey(tmdbId, mediaType) in watchlist
    }

    @Synchronized
    fun getWatchlist(): List<WatchlistItem> {
        ensureWatchlistLoaded()
        return watchlist.values.sortedByDescending { it.addedAt }
    }

    // --- Quality Radar ("Watch for 4K / Clean HD") Persistence ---

    @Synchronized
    fun addRadarItem(item: QualityRadarItem, expectedProfileId: String? = null): Boolean {
        if (!profileMatches(expectedProfileId)) return false
        ensureRadarLoaded()
        radarItems[watchlistKey(item.tmdbId, item.mediaType)] = item
        persistRadarLocked()
        return true
    }

    @Synchronized
    fun removeRadarItem(tmdbId: Int, mediaType: String, expectedProfileId: String? = null): Boolean {
        if (!profileMatches(expectedProfileId)) return false
        ensureRadarLoaded()
        if (radarItems.remove(watchlistKey(tmdbId, mediaType)) != null) {
            persistRadarLocked()
        }
        return true
    }

    @Synchronized
    fun getRadarItems(): List<QualityRadarItem> {
        ensureRadarLoaded()
        return radarItems.values.sortedWith(
            compareByDescending<QualityRadarItem> { it.isReady }
                .thenByDescending { it.addedAt }
        )
    }

    @Synchronized
    fun isOnRadar(tmdbId: Int, mediaType: String): Boolean {
        ensureRadarLoaded()
        return watchlistKey(tmdbId, mediaType) in radarItems
    }

    @Synchronized
    fun updateRadarStatus(
        tmdbId: Int,
        mediaType: String,
        isReady: Boolean,
        foundBadge: String?,
        checkedAt: Long = System.currentTimeMillis()
    ) {
        ensureRadarLoaded()
        val key = watchlistKey(tmdbId, mediaType)
        val existing = radarItems[key] ?: return
        radarItems[key] = existing.copy(
            isReady = isReady,
            foundQualityBadge = foundBadge,
            lastCheckedAt = checkedAt
        )
        persistRadarLocked()
    }

    // --- Per-Show Track Preference Persistence ---

    @Synchronized
    fun saveShowTrackPreference(pref: ShowTrackPreference, expectedProfileId: String? = null) {
        if (!profileMatches(expectedProfileId)) return
        ensureShowTrackPrefsLoaded()
        val normalized = pref.copy(mediaType = normalizeTrackPrefMediaType(pref.mediaType))
        showTrackPrefs[showTrackPrefKey(normalized.tmdbId, normalized.mediaType)] = normalized
        persistShowTrackPrefsLocked()
    }

    /**
     * Looks up the pref for ([mediaType], [tmdbId]); movie 123 and show 123 are distinct. Falls back to a
     * legacy (pre-mediaType) record for the id so existing preferences are not lost; the next save writes
     * the typed key.
     */
    @Synchronized
    fun getShowTrackPreference(tmdbId: Int, mediaType: String = ""): ShowTrackPreference? {
        ensureShowTrackPrefsLoaded()
        val type = normalizeTrackPrefMediaType(mediaType)
        if (type.isNotEmpty()) {
            showTrackPrefs[showTrackPrefKey(tmdbId, type)]?.let { return it }
        }
        return showTrackPrefs[showTrackPrefKey(tmdbId, "")]
    }

    // --- Per-Movie / Episode Subtitle Sync Offset Memory ---

    @Synchronized
    fun saveSubtitleDelay(mediaKey: String, delaySec: Double, expectedProfileId: String? = null) {
        val cleanKey = mediaKey.trim()
        if (cleanKey.isEmpty()) return
        if (!profileMatches(expectedProfileId)) return
        ensureSubtitleDelaysLoaded()
        if (kotlin.math.abs(delaySec) < 0.0001) {
            subtitleDelays.remove(cleanKey)
        } else {
            subtitleDelays[cleanKey] = delaySec
        }
        persistSubtitleDelaysLocked()
    }

    @Synchronized
    fun getSubtitleDelay(mediaKey: String): Double {
        val cleanKey = mediaKey.trim()
        if (cleanKey.isEmpty()) return 0.0
        ensureSubtitleDelaysLoaded()
        return subtitleDelays[cleanKey] ?: 0.0
    }

    // --- Per-title "Match frame rate" override ("auto" | "on" | "off"; auto is the absent default) ---

    @Synchronized
    fun saveFrameRateOverride(mediaKey: String, value: String, expectedProfileId: String? = null): Boolean {
        val cleanKey = mediaKey.trim()
        if (cleanKey.isEmpty() || !profileMatches(expectedProfileId)) return false
        ensureFrameRateOverridesLoaded()
        if (value == "on" || value == "off") frameRateOverrides[cleanKey] = value else frameRateOverrides.remove(cleanKey)
        runCatching { atomicWriteText(frameRateOverridesFile, encodeFrameRateOverridesJson(frameRateOverrides)) }
        return true
    }

    @Synchronized
    fun getFrameRateOverride(mediaKey: String): String {
        val cleanKey = mediaKey.trim()
        if (cleanKey.isEmpty()) return "auto"
        ensureFrameRateOverridesLoaded()
        return frameRateOverrides[cleanKey] ?: "auto"
    }

    private fun ensureFrameRateOverridesLoaded() {
        if (frameRateOverridesLoaded) return
        frameRateOverridesLoaded = true
        val raw = frameRateOverridesFile.takeIf { it.exists() }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }
        frameRateOverrides.putAll(raw?.let { decodeFrameRateOverridesJson(it) }.orEmpty())
    }

    // --- Hidden / "Not Interested" Items ---

    @Synchronized
    fun hideItem(tmdbId: Int, mediaType: String, expectedProfileId: String? = null): Boolean {
        if (!profileMatches(expectedProfileId)) return false
        ensureHiddenLoaded()
        if (hiddenKeys.add(watchlistKey(tmdbId, mediaType))) {
            persistHiddenLocked()
        }
        return true
    }

    @Synchronized
    fun unhideItem(tmdbId: Int, mediaType: String, expectedProfileId: String? = null): Boolean {
        if (!profileMatches(expectedProfileId)) return false
        ensureHiddenLoaded()
        if (hiddenKeys.remove(watchlistKey(tmdbId, mediaType))) {
            persistHiddenLocked()
        }
        return true
    }

    @Synchronized
    fun getHiddenKeys(): Set<String> {
        ensureHiddenLoaded()
        return hiddenKeys.toSet()
    }

    @Synchronized
    fun isHidden(tmdbId: Int, mediaType: String): Boolean {
        ensureHiddenLoaded()
        return watchlistKey(tmdbId, mediaType) in hiddenKeys
    }

    // --- Lightweight Offline Disk HomeCache (atomic .tmp rename) ---

    @Synchronized
    fun saveHomeCache(json: String) {
        atomicWriteText(homeCacheFile, json)
    }

    @Synchronized
    fun loadHomeCache(): String? {
        val cacheFile = homeCacheFile
        if (!cacheFile.exists()) return null
        return runCatching { cacheFile.readText(Charsets.UTF_8) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
    }

    @Synchronized
    fun clearAll() {
        entries.clear()
        loaded = true
        activeProgressFile().let { if (it.exists()) it.delete() }
        watchlist.clear()
        watchlistLoaded = true
        watchlistFile.let { if (it.exists()) it.delete() }
        radarItems.clear()
        radarLoaded = true
        radarFile.let { if (it.exists()) it.delete() }
        showTrackPrefs.clear()
        showTrackPrefsLoaded = true
        showTrackPrefsFile.let { if (it.exists()) it.delete() }
        subtitleDelays.clear()
        subtitleDelaysLoaded = true
        subtitleDelaysFile.let { if (it.exists()) it.delete() }
        frameRateOverrides.clear()
        frameRateOverridesLoaded = true
        frameRateOverridesFile.let { if (it.exists()) it.delete() }
        hiddenKeys.clear()
        hiddenLoaded = true
        hiddenItemsFile.let { if (it.exists()) it.delete() }
        homeCacheFile.let { if (it.exists()) it.delete() }
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val progressFile = activeProgressFile()
        if (!progressFile.exists()) return
        val raw = runCatching { progressFile.readText(Charsets.UTF_8) }.getOrNull() ?: return
        val parsed = decodeEntriesJson(raw)
        entries.clear()
        for (item in parsed) {
            entries[item.storageKey] = item
        }
    }

    private fun ensureWatchlistLoaded() {
        if (watchlistLoaded) return
        watchlistLoaded = true
        val file = watchlistFile
        if (!file.exists()) return
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return
        val parsed = decodeWatchlistJson(raw)
        watchlist.clear()
        for (item in parsed) {
            watchlist[watchlistKey(item.tmdbId, item.mediaType)] = item
        }
    }

    private fun ensureRadarLoaded() {
        if (radarLoaded) return
        radarLoaded = true
        val file = radarFile
        if (!file.exists()) return
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return
        val parsed = decodeRadarJson(raw)
        radarItems.clear()
        for (item in parsed) {
            radarItems[watchlistKey(item.tmdbId, item.mediaType)] = item
        }
    }

    private fun ensureShowTrackPrefsLoaded() {
        if (showTrackPrefsLoaded) return
        showTrackPrefsLoaded = true
        val file = showTrackPrefsFile
        if (!file.exists()) return
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return
        val parsed = decodeShowTrackPrefsJson(raw)
        showTrackPrefs.clear()
        for (pref in parsed) {
            val normalized = pref.copy(mediaType = normalizeTrackPrefMediaType(pref.mediaType))
            showTrackPrefs[showTrackPrefKey(normalized.tmdbId, normalized.mediaType)] = normalized
        }
    }

    private fun ensureSubtitleDelaysLoaded() {
        if (subtitleDelaysLoaded) return
        subtitleDelaysLoaded = true
        val file = subtitleDelaysFile
        if (!file.exists()) return
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return
        val parsed = decodeSubtitleDelaysJson(raw)
        subtitleDelays.clear()
        subtitleDelays.putAll(parsed)
    }

    private fun ensureHiddenLoaded() {
        if (hiddenLoaded) return
        hiddenLoaded = true
        val file = hiddenItemsFile
        if (!file.exists()) return
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return
        val parsed = decodeHiddenKeysJson(raw)
        hiddenKeys.clear()
        hiddenKeys.addAll(parsed)
    }

    private fun persistLocked() {
        atomicWriteText(activeProgressFile(), encodeEntriesJson(entries.values.toList()))
    }

    private fun persistWatchlistLocked() {
        atomicWriteText(watchlistFile, encodeWatchlistJson(watchlist.values.toList()))
    }

    private fun persistRadarLocked() {
        atomicWriteText(radarFile, encodeRadarJson(radarItems.values.toList()))
    }

    private fun persistShowTrackPrefsLocked() {
        atomicWriteText(showTrackPrefsFile, encodeShowTrackPrefsJson(showTrackPrefs.values.toList()))
    }

    private fun persistSubtitleDelaysLocked() {
        atomicWriteText(subtitleDelaysFile, encodeSubtitleDelaysJson(subtitleDelays))
    }

    private fun persistHiddenLocked() {
        atomicWriteText(hiddenItemsFile, encodeHiddenKeysJson(hiddenKeys))
    }

    private fun sanitizeProfileId(profileId: String): String =
        profileId.trim().ifEmpty { CredentialStore.DEFAULT_PROFILE_ID }
            .replace(Regex("[^A-Za-z0-9_-]"), "_")

    private fun atomicWriteText(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun watchlistKey(tmdbId: Int, mediaType: String): String =
        "${mediaType.lowercase()}:$tmdbId"

    private fun buildKey(tmdbId: Int, mediaType: String, season: Int?, episode: Int?): String =
        if (mediaType.equals("tv", ignoreCase = true) && season != null && episode != null) {
            "tv:$tmdbId:s${season}e${episode}"
        } else {
            "${mediaType.lowercase()}:$tmdbId"
        }

    // --- Trakt OAuth2 Device Flow & Scrobble Sync (delegated to TraktClient) ---

    suspend fun requestTraktDeviceCode(creds: HubCredentials): TraktDeviceCode =
        trakt.requestDeviceCode(creds)

    suspend fun pollTraktDeviceToken(
        creds: HubCredentials,
        deviceCode: String
    ): TraktTokenResponse? = trakt.pollDeviceToken(creds, deviceCode)

    suspend fun refreshTraktToken(creds: HubCredentials): TraktTokenResponse? =
        trakt.refreshToken(creds)

    suspend fun scrobbleToTrakt(
        action: String,
        entry: WatchProgressEntry,
        creds: HubCredentials
    ): Boolean = trakt.scrobble(action, entry, creds)

    suspend fun pullTraktPlaybackProgress(creds: HubCredentials): List<WatchProgressEntry> =
        trakt.pullPlaybackProgress(creds)

    suspend fun pullTraktWatchlist(creds: HubCredentials): List<MediaItemMeta> =
        trakt.pullWatchlist(creds)

    suspend fun requestTraktDeviceCode(clientId: String): TraktDeviceCode =
        trakt.requestDeviceCode(clientId)

    suspend fun pollTraktDeviceToken(
        clientId: String,
        clientSecret: String?,
        deviceCode: String
    ): TraktTokenResponse? = trakt.pollDeviceToken(clientId, clientSecret, deviceCode)

    suspend fun refreshTraktToken(
        clientId: String,
        clientSecret: String?,
        refreshToken: String
    ): TraktTokenResponse? = trakt.refreshTokenOrNull(clientId, clientSecret, refreshToken)

    suspend fun scrobbleToTrakt(
        action: String,
        entry: WatchProgressEntry,
        clientId: String,
        accessToken: String
    ): Boolean = trakt.scrobble(action, entry, clientId, accessToken)

    suspend fun pullTraktPlaybackProgress(
        clientId: String,
        accessToken: String
    ): List<WatchProgressEntry> = trakt.pullPlaybackProgress(clientId, accessToken)

    companion object {
        private const val FILE_NAME = "hub_watch_progress.json"
        private const val WATCHLIST_FILE_NAME = "hub_watchlist.json"
        private const val QUALITY_RADAR_FILE_NAME = "hub_quality_radar.json"
        private const val SHOW_TRACK_PREFS_FILE_NAME = "hub_show_track_prefs.json"
        private const val SUBTITLE_DELAYS_FILE_NAME = "hub_subtitle_delays.json"
        private const val FRAME_RATE_OVERRIDES_FILE_NAME = "hub_frame_rate_overrides.json"
        private const val HIDDEN_ITEMS_FILE_NAME = "hub_hidden_items.json"
        private const val HOME_CACHE_FILE_NAME = "hub_home_cache.json"
        const val MIN_CONTINUE_PERCENT = 3f

        /** Delegates to [isResumableProgress], the one rule shared with the detail Resume label and [planResume]. */
        fun isResumable(entry: WatchProgressEntry): Boolean = isResumableProgress(entry)

        internal fun encodeSubtitleDelaysJson(items: Map<String, Double>): String {
            val sb = StringBuilder()
            sb.append('{')
            var first = true
            for ((k, v) in items) {
                if (!first) sb.append(',')
                first = false
                sb.append(jsonStr(k)).append(':').append(v)
            }
            sb.append('}')
            return sb.toString()
        }

        internal fun decodeSubtitleDelaysJson(raw: String): Map<String, Double> {
            val parser = SimpleJsonReader(raw)
            val root = runCatching { parser.readValue() }.getOrNull() as? Map<*, *> ?: return emptyMap()
            val out = LinkedHashMap<String, Double>()
            for ((k, v) in root) {
                val key = k as? String ?: continue
                val num = (v as? Number)?.toDouble() ?: continue
                out[key] = num
            }
            return out
        }

        internal fun encodeFrameRateOverridesJson(items: Map<String, String>): String =
            items.entries.joinToString(",", "{", "}") { (k, v) -> "${jsonStr(k)}:${jsonStr(v)}" }

        internal fun decodeFrameRateOverridesJson(raw: String): Map<String, String> {
            val root = runCatching { SimpleJsonReader(raw).readValue() }.getOrNull() as? Map<*, *> ?: return emptyMap()
            val out = LinkedHashMap<String, String>()
            for ((k, v) in root) {
                val key = k as? String ?: continue
                val value = v as? String ?: continue
                if (value == "on" || value == "off") out[key] = value
            }
            return out
        }

        internal fun encodeHiddenKeysJson(keys: Set<String>): String {
            val sb = StringBuilder()
            sb.append('[')
            keys.forEachIndexed { idx, k ->
                if (idx > 0) sb.append(',')
                sb.append(jsonStr(k))
            }
            sb.append(']')
            return sb.toString()
        }

        internal fun decodeHiddenKeysJson(raw: String): Set<String> {
            val parser = SimpleJsonReader(raw)
            val root = runCatching { parser.readValue() }.getOrNull() as? List<*> ?: return emptySet()
            return root.mapNotNull { (it as? String)?.takeIf { s -> s.isNotBlank() } }.toCollection(LinkedHashSet())
        }

        internal fun encodeRadarJson(items: List<QualityRadarItem>): String {
            val sb = StringBuilder()
            sb.append('[')
            items.forEachIndexed { idx, r ->
                if (idx > 0) sb.append(',')
                sb.append('{')
                sb.append("\"tmdbId\":").append(r.tmdbId)
                sb.append(",\"mediaType\":").append(jsonStr(r.mediaType))
                sb.append(",\"title\":").append(jsonStr(r.title))
                sb.append(",\"posterPath\":").append(jsonStr(r.posterPath))
                sb.append(",\"year\":").append(r.year?.toString() ?: "null")
                sb.append(",\"imdbId\":").append(jsonStr(r.imdbId))
                sb.append(",\"targetQuality\":").append(jsonStr(r.targetQuality.name))
                sb.append(",\"addedAt\":").append(r.addedAt)
                sb.append(",\"lastCheckedAt\":").append(r.lastCheckedAt)
                sb.append(",\"foundQualityBadge\":").append(jsonStr(r.foundQualityBadge))
                sb.append(",\"isReady\":").append(r.isReady)
                sb.append('}')
            }
            sb.append(']')
            return sb.toString()
        }

        internal fun decodeRadarJson(raw: String): List<QualityRadarItem> {
            val parser = SimpleJsonReader(raw)
            val root = runCatching { parser.readValue() }.getOrNull() as? List<*> ?: return emptyList()
            return root.mapNotNull { elem ->
                val map = elem as? Map<*, *> ?: return@mapNotNull null
                val tmdbId = (map["tmdbId"] as? Number)?.toInt() ?: return@mapNotNull null
                val mediaType = map["mediaType"] as? String ?: "movie"
                val title = map["title"] as? String ?: return@mapNotNull null
                val targetRaw = map["targetQuality"] as? String
                val target = targetRaw?.let {
                    runCatching { RadarTargetQuality.valueOf(it) }.getOrNull()
                } ?: RadarTargetQuality.FOUR_K
                QualityRadarItem(
                    tmdbId = tmdbId,
                    mediaType = mediaType,
                    title = title,
                    posterPath = map["posterPath"] as? String,
                    year = (map["year"] as? Number)?.toInt(),
                    imdbId = map["imdbId"] as? String,
                    targetQuality = target,
                    addedAt = (map["addedAt"] as? Number)?.toLong() ?: 0L,
                    lastCheckedAt = (map["lastCheckedAt"] as? Number)?.toLong() ?: 0L,
                    foundQualityBadge = map["foundQualityBadge"] as? String,
                    isReady = (map["isReady"] as? Boolean) ?: false
                )
            }
        }

        /** "movie" / "tv" (aliases accepted), anything else = "" (legacy / unknown). */
        internal fun normalizeTrackPrefMediaType(raw: String?): String =
            when (raw?.trim()?.lowercase()) {
                "movie", "film" -> "movie"
                "tv", "show", "series" -> "tv"
                else -> ""
            }

        /** Storage key: media type + TMDB id; blank type = legacy key. */
        internal fun showTrackPrefKey(tmdbId: Int, mediaType: String): String =
            "${normalizeTrackPrefMediaType(mediaType)}:$tmdbId"

        internal fun encodeShowTrackPrefsJson(items: List<ShowTrackPreference>): String {
            val sb = StringBuilder()
            sb.append('[')
            items.forEachIndexed { idx, p ->
                if (idx > 0) sb.append(',')
                sb.append('{')
                sb.append("\"tmdbId\":").append(p.tmdbId)
                sb.append(",\"mediaType\":").append(jsonStr(p.mediaType))
                sb.append(",\"audioLang\":").append(jsonStr(p.audioLang))
                sb.append(",\"subtitleLang\":").append(jsonStr(p.subtitleLang))
                sb.append(",\"subtitlesOff\":").append(p.subtitlesOff)
                sb.append('}')
            }
            sb.append(']')
            return sb.toString()
        }

        internal fun decodeShowTrackPrefsJson(raw: String): List<ShowTrackPreference> {
            val parser = SimpleJsonReader(raw)
            val root = runCatching { parser.readValue() }.getOrNull() as? List<*> ?: return emptyList()
            return root.mapNotNull { elem ->
                val map = elem as? Map<*, *> ?: return@mapNotNull null
                val tmdbId = (map["tmdbId"] as? Number)?.toInt() ?: return@mapNotNull null
                ShowTrackPreference(
                    tmdbId = tmdbId,
                    mediaType = (map["mediaType"] as? String).orEmpty(),
                    audioLang = map["audioLang"] as? String,
                    subtitleLang = map["subtitleLang"] as? String,
                    subtitlesOff = (map["subtitlesOff"] as? Boolean) ?: false
                )
            }
        }

        internal fun encodeWatchlistJson(items: List<WatchlistItem>): String {
            val sb = StringBuilder()
            sb.append('[')
            items.forEachIndexed { idx, w ->
                if (idx > 0) sb.append(',')
                sb.append('{')
                sb.append("\"tmdbId\":").append(w.tmdbId)
                sb.append(",\"mediaType\":").append(jsonStr(w.mediaType))
                sb.append(",\"title\":").append(jsonStr(w.title))
                sb.append(",\"posterPath\":").append(jsonStr(w.posterPath))
                sb.append(",\"year\":").append(jsonStr(w.year))
                sb.append(",\"addedAt\":").append(w.addedAt)
                sb.append('}')
            }
            sb.append(']')
            return sb.toString()
        }

        internal fun decodeWatchlistJson(raw: String): List<WatchlistItem> {
            val parser = SimpleJsonReader(raw)
            val root = runCatching { parser.readValue() }.getOrNull() as? List<*> ?: return emptyList()
            return root.mapNotNull { elem ->
                val map = elem as? Map<*, *> ?: return@mapNotNull null
                val tmdbId = (map["tmdbId"] as? Number)?.toInt() ?: return@mapNotNull null
                val mediaType = map["mediaType"] as? String ?: "movie"
                val title = map["title"] as? String ?: return@mapNotNull null
                WatchlistItem(
                    tmdbId = tmdbId,
                    mediaType = mediaType,
                    title = title,
                    posterPath = map["posterPath"] as? String,
                    year = map["year"] as? String,
                    addedAt = (map["addedAt"] as? Number)?.toLong() ?: 0L
                )
            }
        }

        // --- Self-contained pure-Kotlin JSON serializer/parser for WatchProgressEntry ---

        internal fun encodeEntriesJson(items: List<WatchProgressEntry>): String {
            val sb = StringBuilder()
            sb.append('[')
            items.forEachIndexed { idx, e ->
                if (idx > 0) sb.append(',')
                sb.append('{')
                sb.append("\"tmdbId\":").append(e.tmdbId)
                sb.append(",\"imdbId\":").append(jsonStr(e.imdbId))
                sb.append(",\"mediaType\":").append(jsonStr(e.mediaType))
                sb.append(",\"title\":").append(jsonStr(e.title))
                sb.append(",\"posterPath\":").append(jsonStr(e.posterPath))
                sb.append(",\"backdropPath\":").append(jsonStr(e.backdropPath))
                sb.append(",\"season\":").append(e.season?.toString() ?: "null")
                sb.append(",\"episode\":").append(e.episode?.toString() ?: "null")
                sb.append(",\"episodeTitle\":").append(jsonStr(e.episodeTitle))
                sb.append(",\"positionMs\":").append(e.positionMs)
                sb.append(",\"durationMs\":").append(e.durationMs)
                sb.append(",\"updatedAtMs\":").append(e.updatedAtMs)
                e.percentOnly?.let { sb.append(",\"percentOnly\":").append(it) }
                sb.append('}')
            }
            sb.append(']')
            return sb.toString()
        }

        internal fun decodeEntriesJson(raw: String): List<WatchProgressEntry> {
            val parser = SimpleJsonReader(raw)
            val root = runCatching { parser.readValue() }.getOrNull() as? List<*> ?: return emptyList()
            return root.mapNotNull { elem ->
                val map = elem as? Map<*, *> ?: return@mapNotNull null
                val tmdbId = (map["tmdbId"] as? Number)?.toInt() ?: return@mapNotNull null
                val mediaType = map["mediaType"] as? String ?: "movie"
                val title = map["title"] as? String ?: return@mapNotNull null
                WatchProgressEntry(
                    tmdbId = tmdbId,
                    imdbId = map["imdbId"] as? String,
                    mediaType = mediaType,
                    title = title,
                    posterPath = map["posterPath"] as? String,
                    backdropPath = map["backdropPath"] as? String,
                    season = (map["season"] as? Number)?.toInt(),
                    episode = (map["episode"] as? Number)?.toInt(),
                    episodeTitle = map["episodeTitle"] as? String,
                    positionMs = (map["positionMs"] as? Number)?.toLong() ?: 0L,
                    durationMs = (map["durationMs"] as? Number)?.toLong() ?: 0L,
                    updatedAtMs = (map["updatedAtMs"] as? Number)?.toLong() ?: 0L,
                    percentOnly = map["percentOnly"] as? Boolean
                )
            }
        }

        private fun jsonStr(value: String?): String {
            if (value == null) return "null"
            val sb = StringBuilder(value.length + 2)
            sb.append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\b' -> sb.append("\\b")
                    '\u000C' -> sb.append("\\f")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (ch.code < 0x20) {
                        sb.append(String.format("\\u%04x", ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
            sb.append('"')
            return sb.toString()
        }
    }
}

private class SimpleJsonReader(private val src: String) {
    private var pos = 0

    fun readValue(): Any? {
        skipWs()
        if (pos >= src.length) return null
        return when (src[pos]) {
            '[' -> readArray()
            '{' -> readObject()
            '"' -> readString()
            't' -> { pos += 4; true }
            'f' -> { pos += 5; false }
            'n' -> { pos += 4; null }
            else -> readNumber()
        }
    }

    private fun readArray(): List<Any?> {
        pos++ // '['
        val list = mutableListOf<Any?>()
        skipWs()
        if (pos < src.length && src[pos] == ']') {
            pos++
            return list
        }
        while (pos < src.length) {
            list += readValue()
            skipWs()
            if (pos < src.length && src[pos] == ',') {
                pos++
            } else if (pos < src.length && src[pos] == ']') {
                pos++
                break
            } else {
                break
            }
        }
        return list
    }

    private fun readObject(): Map<String, Any?> {
        pos++ // '{'
        val map = LinkedHashMap<String, Any?>()
        skipWs()
        if (pos < src.length && src[pos] == '}') {
            pos++
            return map
        }
        while (pos < src.length) {
            skipWs()
            val key = readString()
            skipWs()
            if (pos < src.length && src[pos] == ':') pos++
            val value = readValue()
            map[key] = value
            skipWs()
            if (pos < src.length && src[pos] == ',') {
                pos++
            } else if (pos < src.length && src[pos] == '}') {
                pos++
                break
            } else {
                break
            }
        }
        return map
    }

    private fun readString(): String {
        pos++ // '"'
        val sb = StringBuilder()
        while (pos < src.length) {
            val ch = src[pos++]
            if (ch == '"') return sb.toString()
            if (ch == '\\' && pos < src.length) {
                when (val esc = src[pos++]) {
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (pos + 4 <= src.length) {
                            val hex = src.substring(pos, pos + 4)
                            sb.append(hex.toInt(16).toChar())
                            pos += 4
                        }
                    }
                    else -> sb.append(esc)
                }
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun readNumber(): Number {
        val start = pos
        while (pos < src.length && src[pos] in "-0123456789.eE+") pos++
        val token = src.substring(start, pos)
        return if ('.' in token || 'e' in token || 'E' in token) {
            token.toDouble()
        } else {
            token.toLong()
        }
    }

    private fun skipWs() {
        while (pos < src.length && src[pos].isWhitespace()) pos++
    }
}
