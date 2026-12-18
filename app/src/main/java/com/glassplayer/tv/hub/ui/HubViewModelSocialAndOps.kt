package com.glassplayer.tv.hub.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.hub.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

private const val RADAR_CHECK_THROTTLE_MS = 6L * 60L * 60L * 1000L // 6 hours per item
private const val NEW_EPISODE_CHECK_THROTTLE_MS = 30L * 60L * 1000L // 30 min cooldown
private const val MAX_NEW_EPISODE_CHECKS_PER_REFRESH = 6

fun HubViewModel.refreshRdAccountStatus(forceRefresh: Boolean = false) {
    val gen = profileGeneration.get()
    rdAccountJob?.cancel()
    rdAccountJob = scope.launch(Dispatchers.IO) {
        val hasRd = keyStore.getCredentials().hasRdAuth
        if (profileGeneration.get() != gen) return@launch
        if (!hasRd) {
            withContext(Dispatchers.Main.immediate) {
                if (profileGeneration.get() == gen) _rdAccountInfo.value = null
            }
            return@launch
        }
        val result = realDebridClient.getAccountStatus(forceRefresh = forceRefresh)
        if (profileGeneration.get() != gen) return@launch
        result.onSuccess { info ->
            withContext(Dispatchers.Main.immediate) {
                if (profileGeneration.get() == gen) _rdAccountInfo.value = info
            }
        }
    }
}

internal fun HubViewModel.checkAddonsHealthImpl() {
    addonHealthJob?.cancel()
    addonHealthJob = scope.launch {
        val urls = withContext(Dispatchers.IO) { keyStore.getCredentials().scraperBaseUrls }
        if (urls.isEmpty()) {
            _addonHealth.value = emptyList()
            _isCheckingAddons.value = false
            return@launch
        }
        _isCheckingAddons.value = true
        val statuses = runCatching { scraperClient.checkAddonsHealth(urls) }.getOrDefault(emptyList())
        _addonHealth.value = statuses
        _isCheckingAddons.value = false
    }
}

internal fun HubViewModel.testOpenAiKeyImpl() {
    openAiKeyTestJob?.cancel()
    openAiKeyTestJob = scope.launch {
        _isTestingOpenAiKey.value = true
        _openAiKeyTestStatus.value = "Testing OpenAI API key..."
        val result = withContext(Dispatchers.IO) {
            openAiClient.testApiKey()
        }
        _isTestingOpenAiKey.value = false
        result.onSuccess { msg ->
            _openAiKeyTestStatus.value = msg
            showToast(msg)
        }.onFailure { err ->
            val detail = err.message?.takeIf { it.isNotBlank() } ?: "OpenAI key verification failed."
            _openAiKeyTestStatus.value = detail
            showToast(detail, durationMs = 4_500L)
        }
    }
}

internal fun HubViewModel.testWifiSpeedImpl() {
    if (_isTestingWifiSpeed.value || wifiSpeedTestJob?.isActive == true) return
    wifiSpeedTestJob = scope.launch {
        _isTestingWifiSpeed.value = true
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val conn = (URL("https://speed.cloudflare.com/__down?bytes=2000000").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5_000
                    readTimeout = 5_000
                    useCaches = false
                    setRequestProperty("Cache-Control", "no-cache")
                }
                try {
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        throw IllegalStateException("Speed test returned HTTP $code")
                    }
                    val maxBytes = 2 * 1024 * 1024
                    val buffer = ByteArray(16 * 1024)
                    var totalBytes = 0L
                    val startNs = System.nanoTime()
                    conn.inputStream.use { input ->
                        while (totalBytes < maxBytes) {
                            val remaining = (maxBytes - totalBytes).toInt().coerceAtMost(buffer.size)
                            val read = input.read(buffer, 0, remaining)
                            if (read <= 0) break
                            totalBytes += read
                        }
                    }
                    val elapsedSec = ((System.nanoTime() - startNs) / 1_000_000_000.0).coerceAtLeast(0.01)
                    if (totalBytes < 16_384L) {
                        throw IllegalStateException("Speed test sample too small")
                    }
                    ((totalBytes * 8.0) / (elapsedSec * 1_000_000.0)).roundToInt().coerceIn(1, 5000)
                } finally {
                    conn.disconnect()
                }
            }.onFailure { if (it is CancellationException) throw it }
        }
        _isTestingWifiSpeed.value = false
        result.onSuccess { mbps ->
            playerPrefs.measuredWifiMbps = mbps
            _measuredWifiMbps.value = mbps
            val tier = when {
                mbps >= 60 -> "Ready for 4K Cinema"
                mbps >= 20 -> "Best on Balanced 4K"
                else -> "Best on Fast HD"
            }
            showToast("Wi-Fi: $mbps Mbps · $tier")
        }.onFailure {
            showToast("Wi-Fi speed test failed — check internet connection")
        }
    }
}

fun HubViewModel.checkForAppUpdate(forceRefresh: Boolean = false) {
    updateCheckJob?.cancel()
    updateCheckJob = scope.launch {
        _isCheckingUpdate.value = true
        val result = updateChecker.checkForUpdate(currentAppVersion, forceRefresh = forceRefresh)
        _isCheckingUpdate.value = false
        result.onSuccess { info ->
            _availableUpdate.value = info
            if (info != null) {
                _updateDismissed.value = false
                if (forceRefresh) showToast("Update available: v${info.versionName}")
            } else if (forceRefresh) {
                showToast("GlassPlayer v$currentAppVersion is up to date")
            }
        }.onFailure { err ->
            if (forceRefresh) {
                showToast(err.message ?: "Could not check for updates")
            }
        }
    }
}

internal fun HubViewModel.dismissUpdateBannerImpl() {
    _updateDismissed.value = true
}

fun HubViewModel.downloadAndInstallUpdate(context: Context) {
    val info = _availableUpdate.value ?: return
    if (updateDownloadJob?.isActive == true) return
    updateDownloadJob = scope.launch {
        _updateDownloadProgress.value = 0
        val destFile = File(File(appContext.cacheDir, "updates"), "glassplayer-${info.versionName}.apk")
        val result = updateChecker.downloadApk(info.apkDownloadUrl, destFile) { progress ->
            _updateDownloadProgress.value = (progress * 100f).toInt().coerceIn(0, 100)
        }
        _updateDownloadProgress.value = null
        result.onSuccess { apkFile ->
            val signatureOk = withContext(Dispatchers.IO) {
                updateChecker.verifyApkSignatureMatchesInstalled(appContext, apkFile)
            }
            if (!signatureOk) {
                withContext(Dispatchers.IO) { runCatching { apkFile.delete() } }
                showToast("Update verification failed — signature mismatch", 5_000L)
                return@onSuccess
            }
            runCatching {
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    apkFile
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(installIntent)
            }.onFailure { err ->
                showToast("Installer error: ${err.message ?: "Allow unknown apps in Android TV Settings"}", 5_000L)
            }
        }.onFailure { err ->
            showToast(err.message ?: "Update download failed")
        }
    }
}


internal fun HubViewModel.toggleQualityRadarImpl(
    detail: MediaDetailsResult,
    target: RadarTargetQuality = RadarTargetQuality.FOUR_K
) {
    val meta = detail.meta
    val writeProfileId = _activeProfile.value.id // captured on the calling thread
    val gen = profileGeneration.get()
    scope.launch(Dispatchers.IO) {
        val exists = watchProgressStore.isOnRadar(meta.tmdbId, meta.mediaType)
        val applied = if (exists) {
            watchProgressStore.removeRadarItem(meta.tmdbId, meta.mediaType, writeProfileId)
        } else {
            watchProgressStore.addRadarItem(
                QualityRadarItem(
                    tmdbId = meta.tmdbId,
                    mediaType = meta.mediaType,
                    title = meta.title,
                    posterPath = meta.posterPath,
                    year = meta.year,
                    imdbId = meta.imdbId,
                    targetQuality = target
                ),
                writeProfileId
            )
        }
        if (!applied) return@launch // profile switched meanwhile: never publish a stale list
        val updated = watchProgressStore.getRadarItems()
        withContext(Dispatchers.Main.immediate) {
            if (profileGeneration.get() != gen) return@withContext
            _radarItems.value = updated
            val detailMeta = _detailState.value.meta
            if (detailMeta != null &&
                detailMeta.tmdbId == meta.tmdbId &&
                detailMeta.mediaType.equals(meta.mediaType, ignoreCase = true)
            ) {
                _detailState.update { it.copy(isOnRadar = !exists) }
            }
            showToast(
                if (exists) "Removed from Quality Radar"
                else "Watching for ${target.label} on Quality Radar"
            )
        }
    }
}

internal fun HubViewModel.removeRadarItemImpl(tmdbId: Int, mediaType: String) {
    val writeProfileId = _activeProfile.value.id // captured on the calling thread
    val gen = profileGeneration.get()
    scope.launch(Dispatchers.IO) {
        if (!watchProgressStore.removeRadarItem(tmdbId, mediaType, writeProfileId)) return@launch
        val updated = watchProgressStore.getRadarItems()
        withContext(Dispatchers.Main.immediate) {
            if (profileGeneration.get() != gen) return@withContext
            _radarItems.value = updated
            val detailMeta = _detailState.value.meta
            if (detailMeta != null &&
                detailMeta.tmdbId == tmdbId &&
                detailMeta.mediaType.equals(mediaType, ignoreCase = true)
            ) {
                _detailState.update { it.copy(isOnRadar = false) }
            }
            showToast("Removed from Quality Radar")
        }
    }
}

fun HubViewModel.checkQualityRadar() {
    if (radarCheckJob?.isActive == true) return
    val gen = profileGeneration.get()
    radarCheckJob = scope.launch(Dispatchers.IO) {
        val creds = keyStore.getCredentials()
        val now = System.currentTimeMillis()
        val pending = watchProgressStore.getRadarItems().filter { item ->
            !item.isReady && (now - item.lastCheckedAt) >= RADAR_CHECK_THROTTLE_MS
        }
        if (pending.isEmpty() || profileGeneration.get() != gen) return@launch

        var anyChanged = false
        for (item in pending) {
            if (!isActive || profileGeneration.get() != gen) break
            val imdbId = item.imdbId?.takeIf { it.isNotBlank() } ?: run {
                if (!creds.hasTmdbKey) null
                else runCatching { tmdbClient.getImdbId(item.mediaType, item.tmdbId) }.getOrNull()
            }
            if (profileGeneration.get() != gen) return@launch
            val checkedAt = System.currentTimeMillis()
            if (imdbId.isNullOrBlank()) {
                watchProgressStore.updateRadarStatus(
                    tmdbId = item.tmdbId,
                    mediaType = item.mediaType,
                    isReady = false,
                    foundBadge = null,
                    checkedAt = checkedAt
                )
                anyChanged = true
                continue
            }
            val streams = runCatching {
                if (item.mediaType.equals("tv", ignoreCase = true)) {
                    scraperClient.fetchAndRankEpisodeStreams(
                        imdbId = imdbId,
                        season = 1,
                        episode = 1,
                        tvSupportsDolbyVision = effectiveDolbyVisionSupport(creds),
                        tvSupportsHdr10Plus = effectiveHdr10PlusSupport(creds),
                        hideCamStreams = creds.hideCamStreams,
                        preferredAudioLang = creds.preferredAudioLang
                    )
                } else {
                    scraperClient.fetchAndRankMovieStreams(
                        imdbId = imdbId,
                        tvSupportsDolbyVision = effectiveDolbyVisionSupport(creds),
                        tvSupportsHdr10Plus = effectiveHdr10PlusSupport(creds),
                        hideCamStreams = creds.hideCamStreams,
                        preferredAudioLang = creds.preferredAudioLang
                    )
                }
            }.getOrDefault(emptyList())
            if (profileGeneration.get() != gen) return@launch

            val foundBadge = StreamRanker.meetsTargetQuality(streams, item.targetQuality)
            val ready = foundBadge != null
            watchProgressStore.updateRadarStatus(
                tmdbId = item.tmdbId,
                mediaType = item.mediaType,
                isReady = ready,
                foundBadge = foundBadge,
                checkedAt = checkedAt
            )
            anyChanged = true
            if (ready) {
                val refreshed = watchProgressStore.getRadarItems()
                withContext(Dispatchers.Main.immediate) {
                    if (profileGeneration.get() != gen) return@withContext
                    _radarItems.value = refreshed
                    showToast("Now Available: ${item.title} ($foundBadge)", 5_000L)
                }
            }
        }
        if (anyChanged && profileGeneration.get() == gen) {
            val refreshed = watchProgressStore.getRadarItems()
            withContext(Dispatchers.Main.immediate) {
                if (profileGeneration.get() != gen) return@withContext
                _radarItems.value = refreshed
            }
        }
    }
}

internal fun HubViewModel.checkNewEpisodesAsync(
    continueWatching: List<WatchProgressEntry>,
    watchlist: List<WatchlistItem>,
    hasTmdbKey: Boolean
) {
    if (!hasTmdbKey) return
    val gen = profileGeneration.get()
    newEpisodeCheckJob?.cancel()
    newEpisodeCheckJob = scope.launch(Dispatchers.IO) {
        val tvProgressByShow = LinkedHashMap<Int, Pair<Int, Int>>()
        // Include completed episodes from full watch history so finishing S2E5 still detects newly aired S2E6
        val allHistory = watchProgressStore.getAllEntries()
        if (profileGeneration.get() != gen) return@launch
        (continueWatching + allHistory)
            .filter { it.mediaType.equals("tv", ignoreCase = true) && it.season != null && it.episode != null }
            .forEach { entry ->
                val current = tvProgressByShow[entry.tmdbId]
                val candidate = entry.season!! to entry.episode!!
                if (current == null ||
                    candidate.first > current.first ||
                    (candidate.first == current.first && candidate.second > current.second)
                ) {
                    tvProgressByShow[entry.tmdbId] = candidate
                }
            }

        val candidateShowIds = LinkedHashSet<Int>()
        candidateShowIds.addAll(tvProgressByShow.keys)
        watchlist
            .filter { it.mediaType.equals("tv", ignoreCase = true) }
            .forEach { candidateShowIds.add(it.tmdbId) }

        val showsToCheck = candidateShowIds
            .filter { it in tvProgressByShow }
            .take(MAX_NEW_EPISODE_CHECKS_PER_REFRESH)
        if (showsToCheck.isEmpty()) {
            withContext(Dispatchers.Main.immediate) {
                if (profileGeneration.get() == gen) _newEpisodeBadges.value = emptyMap()
            }
            return@launch
        }

        val now = System.currentTimeMillis()
        val checkKey = showsToCheck.joinToString(",") { id ->
            val p = tvProgressByShow[id]
            "$id:${p?.first}x${p?.second}"
        }
        if (checkKey == lastNewEpisodeCheckKey &&
            (now - lastNewEpisodeCheckAtMs) < NEW_EPISODE_CHECK_THROTTLE_MS
        ) {
            return@launch
        }

        val badges = LinkedHashMap<Int, String>()
        for (tvId in showsToCheck) {
            if (!isActive || profileGeneration.get() != gen) break
            val lastWatched = tvProgressByShow[tvId] ?: continue
            val latest = runCatching { tmdbClient.getLatestAiredEpisode(tvId) }.getOrNull() ?: continue
            val (latestS, latestE) = latest
            val (watchedS, watchedE) = lastWatched
            if (latestS > watchedS || (latestS == watchedS && latestE > watchedE)) {
                badges[tvId] = "NEW S${latestS}E${latestE}"
            }
        }
        if (profileGeneration.get() != gen) return@launch
        lastNewEpisodeCheckAtMs = now
        lastNewEpisodeCheckKey = checkKey
        withContext(Dispatchers.Main.immediate) {
            if (profileGeneration.get() != gen) return@withContext
            _newEpisodeBadges.value = badges
        }
    }
}


fun HubViewModel.refreshCloudTorrents(silent: Boolean = false) {
    scope.launch {
        val hasDebrid = withContext(Dispatchers.IO) { keyStore.getCredentials().hasAnyDebridAuth }
        if (!hasDebrid) {
            if (!silent) {
                _cloudState.value = RdCloudUiState(
                    errorMessage = "No debrid provider is connected. Link Real-Debrid, TorBox, AllDebrid, or Premiumize in Settings."
                )
            }
            return@launch
        }
        if (!silent) _cloudState.update { it.copy(isLoading = true, errorMessage = null) }
        try {
            val list = activeDebridProvider.getTorrents(limit = 50, forceRefresh = !silent)
            _cloudState.update { it.copy(torrents = list, isLoading = false, errorMessage = null) }
            val hasActiveDownloads = list.any { isTorrentInProgress(it.status) }
            if (hasActiveDownloads || trackedOrderingIds.isNotEmpty()) {
                startCloudPollingIfNeeded()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (!silent) {
                _cloudState.update {
                    it.copy(isLoading = false, errorMessage = e.message ?: "Failed to load debrid cloud")
                }
            }
        }
    }
}

private fun isTorrentInProgress(status: String): Boolean {
    val s = status.lowercase()
    return s == "downloading" || s == "queued" || s == "magnet_conversion" || s == "compressing" || s == "uploading"
}

internal fun HubViewModel.startCloudPollingIfNeeded() {
    if (cloudOrderPollJob?.isActive == true) return
    cloudOrderPollJob = scope.launch {
        while (isActive) {
            val inPlayer = _currentRoute.value is HubRoute.Player
            val onCloud = _currentRoute.value == HubRoute.Cloud
            val pollIntervalMs = when {
                onCloud -> 5_000L
                inPlayer && trackedOrderingIds.isEmpty() -> 30_000L
                else -> 20_000L
            }
            delay(pollIntervalMs)
            if (inPlayer && trackedOrderingIds.isEmpty()) continue
            if (!withContext(Dispatchers.IO) { keyStore.getCredentials().hasAnyDebridAuth }) break
            val limit = if (onCloud) 50 else 20
            val list = runCatching { activeDebridProvider.getTorrents(limit = limit, forceRefresh = true) }.getOrNull() ?: continue
            _cloudState.update { it.copy(torrents = list) }

            val completedNow = trackedOrderingIds.filter { id ->
                list.any { it.id == id && it.status.equals("downloaded", ignoreCase = true) }
            }
            completedNow.forEach { id ->
                trackedOrderingIds.remove(id)
                val torrent = list.firstOrNull { it.id == id }
                val name = torrent?.filename?.takeIf { it.isNotBlank() } ?: "Your torrent"
                showToast("Ready to Play: $name", 5_500L)
            }

            // Clean up IDs that disappeared or errored out
            trackedOrderingIds.removeAll { id ->
                val t = list.firstOrNull { it.id == id }
                t == null || t.status.equals("error", true) || t.status.equals("dead", true) || t.status.equals("virus", true)
            }

            val anyStillActive = list.any { isTorrentInProgress(it.status) } || trackedOrderingIds.isNotEmpty()
            if (!anyStillActive) break
        }
    }
}

internal fun HubViewModel.loadTorrentDetailsImpl(torrent: RdTorrent) {
    scope.launch {
        _cloudState.update {
            it.copy(
                activeDetailsTorrent = torrent,
                activeTorrentDetails = null,
                isLoadingDetails = true
            )
        }
        val result = activeDebridProvider.getTorrentDetails(torrent.id)
        result.onSuccess { details ->
            _cloudState.update {
                it.copy(activeTorrentDetails = details, isLoadingDetails = false)
            }
        }.onFailure { err ->
            _cloudState.update {
                it.copy(activeDetailsTorrent = null, activeTorrentDetails = null, isLoadingDetails = false)
            }
            showToast(err.message ?: "Failed to load torrent files")
        }
    }
}

internal fun HubViewModel.dismissTorrentDetailsImpl() {
    _cloudState.update {
        it.copy(activeDetailsTorrent = null, activeTorrentDetails = null, isLoadingDetails = false)
    }
}

private const val CLOUD_META_LOOKUP_TIMEOUT_MS = 2_000L

/**
 * Resolves TMDB metadata + saved Continue Watching position for a Debrid Cloud torrent file
 * (bounded to 2s, fail-open to raw filename if no TMDB match exists) so cloud playback shows
 * the clean official title and saves/resumes in Continue Watching.
 */
private suspend fun HubViewModel.buildCloudPlaybackSession(
    directUrl: String,
    primaryFilename: String,
    fallbackFilename: String? = null
): HubPlaybackSession {
    val primaryParsed = parseReleaseFilename(primaryFilename)
    val fallbackParsed = fallbackFilename?.takeIf { it.isNotBlank() && it != primaryFilename }
        ?.let { parseReleaseFilename(it) }
    val effectiveTitle = primaryParsed.title.takeIf { it.length >= 2 }
        ?: fallbackParsed?.title?.takeIf { it.length >= 2 }
        ?: primaryFilename
    val effectiveParsed = primaryParsed.copy(
        title = effectiveTitle,
        year = primaryParsed.year ?: fallbackParsed?.year,
        season = primaryParsed.season ?: fallbackParsed?.season,
        episode = primaryParsed.episode ?: fallbackParsed?.episode
    )

    val cloudHdrTag = com.glassplayer.tv.contentHdrTagOf(
        effectiveParsed.hdrTag, primaryFilename, fallbackFilename
    )

    val matchedMeta = if (effectiveParsed.title.length >= 2) {
        withTimeoutOrNull(CLOUD_META_LOOKUP_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                val results = runCatching { tmdbClient.searchMulti(effectiveParsed.title) }
                    .getOrDefault(emptyList())
                selectBestCloudTmdbMatch(effectiveParsed, results)
            }
        }
    } else {
        null
    }

    if (matchedMeta == null) {
        return HubPlaybackSession(
            request = MediaRequest(
                url = directUrl,
                title = effectiveParsed.title.ifBlank { primaryFilename },
                hdrTag = cloudHdrTag
            )
        )
    }

    val season = if (matchedMeta.isTv) effectiveParsed.season else null
    val episode = if (matchedMeta.isTv) effectiveParsed.episode else null
    val savedEntry = withContext(Dispatchers.IO) {
        watchProgressStore.getEntry(matchedMeta.tmdbId, matchedMeta.mediaType, season, episode)
    }
    val resumePlan = resumePlanFor(savedEntry, startFromBeginning = false, rewindMs = playerPrefs.resumeRewindSec * 1_000L)
    val displayTitle = if (matchedMeta.isTv && season != null && episode != null) {
        "${matchedMeta.title} · S${season.toString().padStart(2, '0')}E${episode.toString().padStart(2, '0')}"
    } else {
        matchedMeta.title
    }
    return HubPlaybackSession(
        request = MediaRequest(
            url = directUrl,
            title = displayTitle,
            hdrTag = cloudHdrTag
        ),
        meta = matchedMeta,
        season = season,
        episode = episode,
        startPosMs = resumePlan.startPosMs,
        resumeFraction = resumePlan.fraction
    )
}

internal fun HubViewModel.playTorrentFileImpl(torrent: RdTorrent, file: RdTorrentFile, details: RdTorrentDetails) {
    resolveJob?.cancel()
    resolveJob = scope.launch {
        _cloudState.update { it.copy(resolvingTorrentId = torrent.id) }
        try {
            val linkIdx = file.linkIndex
            val hosterLink = when {
                linkIdx != null && linkIdx in details.links.indices -> details.links[linkIdx]
                details.links.size == 1 -> details.links.first()
                else -> throw IllegalStateException("File is not downloadable yet (${details.status}).")
            }
            val directUrl = activeDebridProvider.unrestrictDirectLink(hosterLink).getOrThrow()
            val displayName = file.path.substringAfterLast('/').ifBlank { torrent.filename }
            val session = buildCloudPlaybackSession(
                directUrl = directUrl,
                primaryFilename = displayName,
                fallbackFilename = torrent.filename
            )
            _cloudState.update {
                it.copy(
                    resolvingTorrentId = null,
                    activeDetailsTorrent = null,
                    activeTorrentDetails = null
                )
            }
            navigateTo(HubRoute.Player(session))
        } catch (ce: CancellationException) {
            _cloudState.update { state ->
                if (state.resolvingTorrentId == torrent.id) state.copy(resolvingTorrentId = null) else state
            }
            throw ce
        } catch (e: Exception) {
            val msg = e.message ?: "Could not play selected file"
            _cloudState.update { it.copy(resolvingTorrentId = null) }
            showToast(msg)
        }
    }
}

internal fun HubViewModel.playRdTorrentImpl(torrent: RdTorrent) {
    // Multi-file downloaded torrents open the Season-Pack File Picker so the user can pick any episode.
    if (torrent.links.size > 1) {
        loadTorrentDetails(torrent)
        return
    }
    resolveJob?.cancel()
    resolveJob = scope.launch {
        _cloudState.update { it.copy(resolvingTorrentId = torrent.id, errorMessage = null) }
        try {
            var title = torrent.filename
            val firstLink = if (torrent.links.isNotEmpty()) {
                torrent.links.first()
            } else {
                val details = activeDebridProvider.getTorrentDetails(torrent.id).getOrThrow()
                if (details.links.size > 1) {
                    _cloudState.update {
                        it.copy(
                            resolvingTorrentId = null,
                            activeDetailsTorrent = torrent,
                            activeTorrentDetails = details,
                            isLoadingDetails = false
                        )
                    }
                    return@launch
                }
                title = details.files.firstOrNull()?.path?.substringAfterLast('/')?.ifBlank { details.filename }
                    ?: details.filename.ifBlank { torrent.filename }
                details.links.firstOrNull()
                    ?: throw IllegalStateException("Torrent has no downloadable links yet (${details.status}).")
            }
            val directUrl = activeDebridProvider.unrestrictDirectLink(firstLink).getOrThrow()
            val session = buildCloudPlaybackSession(
                directUrl = directUrl,
                primaryFilename = title,
                fallbackFilename = torrent.filename
            )
            _cloudState.update { it.copy(resolvingTorrentId = null) }
            navigateTo(HubRoute.Player(session))
        } catch (ce: CancellationException) {
            _cloudState.update { state ->
                if (state.resolvingTorrentId == torrent.id) state.copy(resolvingTorrentId = null) else state
            }
            throw ce
        } catch (e: Exception) {
            val msg = e.message ?: "Could not play cloud torrent"
            _cloudState.update { it.copy(resolvingTorrentId = null, errorMessage = msg) }
            showToast(msg)
        }
    }
}

internal fun HubViewModel.deleteRdTorrentImpl(torrent: RdTorrent) {
    scope.launch {
        activeDebridProvider.deleteTorrent(torrent.id)
        trackedOrderingIds.remove(torrent.id)
        _cloudState.update { state ->
            state.copy(torrents = state.torrents.filterNot { it.id == torrent.id })
        }
        showToast("Deleted from Debrid Cloud")
    }
}

// --- Settings, QR Onboarding & LAN Config ---


internal suspend fun HubViewModel.handleRemotePlayFromPhone(rawQuery: String): Result<String> {
    val query = rawQuery.trim()
    if (query.isBlank()) {
        return Result.failure(IllegalArgumentException("Enter a movie/show title, IMDb ID, or TMDB link."))
    }
    val creds = withContext(Dispatchers.IO) { keyStore.getCredentials() }
    val region = creds.watchRegion
    val isKids = _activeProfile.value.isKids

    // Support direct TMDB URLs: themoviedb.org/movie/12345 or /tv/12345
    val tmdbUrlMatch = Regex("themoviedb\\.org/(movie|tv)/(\\d+)", RegexOption.IGNORE_CASE).find(query)
    val imdbMatch = Regex("\\b(tt\\d{6,10})\\b", RegexOption.IGNORE_CASE).find(query)

    val matchedMeta: MediaItemMeta? = when {
        tmdbUrlMatch != null -> {
            val type = tmdbUrlMatch.groupValues[1].lowercase()
            val id = tmdbUrlMatch.groupValues[2].toIntOrNull()
            if (id != null) {
                runCatching {
                    if (type == "tv") tmdbClient.tvDetails(id, region).meta
                    else tmdbClient.movieDetails(id, region).meta
                }.getOrNull()
            } else null
        }
        imdbMatch != null -> {
            val imdbId = imdbMatch.groupValues[1].lowercase()
            runCatching { tmdbClient.findByImdbId(imdbId) }.getOrNull()
                ?: runCatching { tmdbClient.searchMulti(imdbId, kidsMode = isKids).firstOrNull() }.getOrNull()
        }
        else -> {
            runCatching {
                tmdbClient.searchMulti(query, kidsMode = isKids).firstOrNull()
            }.getOrNull()
        }
    }

    if (matchedMeta == null) {
        return Result.failure(IllegalStateException("No match found for \"$query\"."))
    }

    withContext(Dispatchers.Main.immediate) {
        showToast("Sent from phone: ${matchedMeta.title}", 4_000L)
        if (!matchedMeta.isTv && creds.hasAnyDebridAuth && creds.scraperBaseUrls.isNotEmpty()) {
            if (creds.alwaysChooseSource) {
                navigateTo(HubRoute.Detail(matchedMeta, focusSourcesOnOpen = true))
            } else {
                navigateTo(HubRoute.Detail(matchedMeta))
                smartPlay(matchedMeta)
            }
        } else {
            navigateTo(HubRoute.Detail(matchedMeta))
        }
    }
    return Result.success("Sent to TV: ${matchedMeta.title}")
}

internal fun HubViewModel.startLanConfigServerImpl() {
    if (lanConfigServer?.isRunning == true || lanServerJob?.isActive == true) {
        lanConfigServer?.localUrl()?.let { url ->
            _settingsState.update { it.copy(lanServerUrl = url, lanServerError = null) }
        }
        return
    }
    _settingsState.update { it.copy(lanServerError = null) }
    lanServerJob = scope.launch(Dispatchers.IO) {
        val server = LanConfigServer(
            keyStore = keyStore,
            onOrderMagnet = { magnet, titleHint ->
                if (!keyStore.getCredentials().hasAnyDebridAuth) {
                    Result.failure(IllegalStateException("Connect a debrid provider on your TV first."))
                } else {
                    val ordered = activeDebridProvider.orderMagnet(magnet)
                    ordered.map { torrent ->
                        val label = torrent.filename.ifBlank { titleHint ?: torrent.hash }
                        scope.launch {
                            if (torrent.status.equals("downloaded", ignoreCase = true)) {
                                showToast("Ready to Play: $label", 5_000L)
                            } else {
                                trackedOrderingIds.add(torrent.id)
                                showToast("Ordered to Debrid Cloud: $label")
                                startCloudPollingIfNeeded()
                            }
                            refreshCloudTorrents(silent = true)
                        }
                        "Ordered: $label (${torrent.status})"
                    }
                }
            },
            onConfigSaved = { updated ->
                scope.launch {
                    _settingsState.update { it.copy(credentials = updated) }
                    _homeState.update { it.copy(credentials = updated) }
                    showToast("Settings saved from phone!")
                    if (updated.hasRdAuth) refreshRdAccountStatus(forceRefresh = true) else _rdAccountInfo.value = null
                    refreshHome()
                    checkAddonsHealth()
                }
            },
            sourceConfigProvider = { cachedSourceConfig() },
            onRdKeySaved = { refreshSourcesAfterRdKeySaved() },
            onRemotePlayRequest = { query -> handleRemotePlayFromPhone(query) },
            nowPlayingProvider = {
                val playerRoute = _currentRoute.value as? HubRoute.Player
                val bridge = livePlayerBridge
                if (playerRoute != null && bridge != null) {
                    val s = playerRoute.session
                    val meta = s.meta
                    val subtitle = if (meta?.isTv == true && s.season != null && s.episode != null) {
                        val ep = s.episodeTitle?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                        "S${s.season}E${s.episode}$ep"
                    } else {
                        meta?.year?.toString().orEmpty()
                    }
                    val detailCast = _detailState.value
                        .takeIf { it.meta?.tmdbId == meta?.tmdbId }
                        ?.details?.cast
                        ?.takeIf { it.isNotEmpty() }
                        ?: s.castMembers.mapIndexed { idx, x ->
                            CastMember(
                                personId = idx,
                                name = x.name,
                                character = x.character,
                                profilePath = x.photoUrl
                            )
                        }
                    NowPlayingSnapshot(
                        title = meta?.title?.takeIf { it.isNotBlank() } ?: s.request.title,
                        subtitle = subtitle,
                        positionMs = bridge.getPositionMs(),
                        durationMs = bridge.getDurationMs(),
                        isPaused = bridge.isPaused(),
                        nightMode = bridge.isNightMode(),
                        cast = detailCast
                    )
                } else null
            },
            onRemoteCommand = { cmd, value ->
                bingeGuard.onUserInput().also { screensaverKeys.wake() } // phone remote = someone is there
                when (cmd.lowercase()) {
                    "play_pause" -> {
                        val bridge = livePlayerBridge
                        if (bridge == null) {
                            Result.failure(IllegalStateException("Nothing is playing on TV"))
                        } else {
                            withContext(Dispatchers.Main.immediate) { bridge.togglePause() }
                            Result.success("Toggled playback")
                        }
                    }
                    "seek_rel" -> {
                        val bridge = livePlayerBridge
                        val deltaSec = value?.toLongOrNull() ?: 0L
                        if (bridge == null) {
                            Result.failure(IllegalStateException("Nothing is playing on TV"))
                        } else {
                            withContext(Dispatchers.Main.immediate) { bridge.seekRelativeMs(deltaSec * 1000L) }
                            val sign = if (deltaSec >= 0) "+" else ""
                            Result.success("Seeked ${sign}${deltaSec}s")
                        }
                    }
                    "what_said" -> {
                        val bridge = livePlayerBridge
                        if (bridge == null) {
                            Result.failure(IllegalStateException("Nothing is playing on TV"))
                        } else {
                            withContext(Dispatchers.Main.immediate) { bridge.triggerWhatDidTheySay() }
                            Result.success("Rewound 10s with temp subtitles")
                        }
                    }
                    "night_mode" -> {
                        val bridge = livePlayerBridge
                        if (bridge == null) {
                            Result.failure(IllegalStateException("Nothing is playing on TV"))
                        } else {
                            withContext(Dispatchers.Main.immediate) { bridge.toggleNightMode() }
                            Result.success("Toggled Night Mode")
                        }
                    }
                    "ask_ai" -> {
                        val q = value?.trim().orEmpty()
                        if (q.isBlank()) {
                            Result.failure(IllegalArgumentException("Enter a question or command"))
                        } else {
                            withContext(Dispatchers.Main.immediate) {
                                handleFallbackSpeechTranscript(q)
                            }
                            Result.success("Sent to GlassPlayer AI: \"$q\"")
                        }
                    }
                    else -> Result.failure(IllegalArgumentException("Unknown command: $cmd"))
                }
            },
            pickCatalogProvider = {
                val wl = _watchlist.value.map {
                    MediaItemMeta(
                        tmdbId = it.tmdbId,
                        mediaType = it.mediaType,
                        title = it.title,
                        year = it.year?.toIntOrNull(),
                        posterPath = it.posterPath
                    )
                }
                (wl + _homeState.value.trendingMovies).distinctBy { it.tmdbId }.take(16)
            },
            onPickPlayOnTv = { picked ->
                scope.launch(Dispatchers.Main.immediate) {
                    showToast("Movie Night Match: ${picked.title}!")
                    navigateTo(HubRoute.Detail(picked))
                }
            },
            watchPartyStatusProvider = { _watchPartyState.value },
            onWatchPartyCommand = { action, code ->
                when (action) {
                    "host" -> {
                        val hosted = hostWatchParty(null)
                        Result.success("Hosted Watch Party: $hosted")
                    }
                    "join" -> {
                        val clean = WatchPartyClient.normalizeRoomCode(code)
                        if (clean.isEmpty()) {
                            Result.failure(IllegalArgumentException("Enter a valid 8-char room code (e.g. GP-ABCD-1234)"))
                        } else {
                            val joined = hostWatchParty(clean)
                            Result.success("Joined Watch Party: $joined")
                        }
                    }
                    "leave" -> {
                        leaveWatchParty()
                        Result.success("Left Watch Party")
                    }
                    else -> Result.failure(IllegalArgumentException("Unsupported Watch Party action"))
                }
            },
            requireSessionToken = true,
            keyExportConfirmation = lanKeyExportConfirmation
        )
        try {
            val url = server.start()
            if (!isActive) {
                server.stop()
                return@launch
            }
            lanConfigServer = server
            _settingsState.update { it.copy(lanServerUrl = url, lanServerError = null) }
        } catch (ce: CancellationException) {
            server.stop()
            throw ce
        } catch (e: Throwable) {
            server.stop()
            _settingsState.update {
                it.copy(
                    lanServerUrl = null,
                    lanServerError = "Unable to start local server on port ${LanConfigServer.DEFAULT_PORT}: ${e.message ?: e.javaClass.simpleName}"
                )
            }
        }
    }
}

internal fun HubViewModel.stopLanConfigServerImpl() {
    lanServerJob?.cancel()
    lanServerJob = null
    lanConfigServer?.stop()
    lanConfigServer = null
    _settingsState.update { it.copy(lanServerUrl = null, lanServerError = null) }
}


internal fun HubViewModel.startRdDeviceAuthImpl() {
    rdPollJob?.cancel()
    rdPollJob = scope.launch {
        _settingsState.update { it.copy(isPollingRd = true, rdStatusMessage = "Requesting Real-Debrid code...") }
        try {
            val code = realDebridClient.requestDeviceCode()
            _settingsState.update {
                it.copy(
                    rdDeviceCode = code,
                    rdStatusMessage = "Scan QR or visit ${code.verificationUrl} and enter ${code.userCode}"
                )
            }
            val deadline = System.currentTimeMillis() + (code.expiresInSec * 1000L)
            while (isActive && System.currentTimeMillis() < deadline) {
                delay(code.intervalSec * 1000L)
                val credsPair = runCatching { realDebridClient.pollCredentials(code.deviceCode) }.getOrNull()
                if (credsPair != null) {
                    realDebridClient.exchangeToken(credsPair.first, credsPair.second, code.deviceCode)
                    refreshCredentials()
                    _settingsState.update {
                        it.copy(
                            rdDeviceCode = null,
                            isPollingRd = false,
                            rdStatusMessage = "Real-Debrid connected!"
                        )
                    }
                    showToast("Real-Debrid connected!")
                    return@launch
                }
            }
            _settingsState.update {
                it.copy(isPollingRd = false, rdStatusMessage = "Code expired. Start again.")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            _settingsState.update {
                it.copy(isPollingRd = false, rdStatusMessage = e.message ?: "Real-Debrid auth failed")
            }
        }
    }
}

internal fun HubViewModel.disconnectRdImpl() {
    rdPollJob?.cancel()
    cloudOrderPollJob?.cancel()
    multiDebridRouter.clearAllCaches()
    if (activeDebridProvider !== multiDebridRouter) {
        activeDebridProvider.clearAllCaches()
    }
    keyStore.clearRdAuth()
    refreshCredentials()
    _cloudState.value = RdCloudUiState()
    _settingsState.update {
        it.copy(rdDeviceCode = null, isPollingRd = false, rdStatusMessage = "Disconnected")
    }
}

internal fun HubViewModel.startTraktDeviceAuthImpl() {
    val creds = keyStore.getCredentials()
    if (!creds.hasTraktClientCreds) {
        _settingsState.update {
            it.copy(traktStatusMessage = "Set Trakt Client ID & Secret first via Phone LAN Config QR.")
        }
        return
    }
    traktPollJob?.cancel()
    traktPollJob = scope.launch {
        _settingsState.update { it.copy(isPollingTrakt = true, traktStatusMessage = "Requesting Trakt code...") }
        try {
            val code = watchProgressStore.requestTraktDeviceCode(creds)
            _settingsState.update {
                it.copy(
                    traktDeviceCode = code,
                    traktStatusMessage = "Scan QR or visit ${code.verificationUrl} and enter ${code.userCode}"
                )
            }
            val deadline = System.currentTimeMillis() + (code.expiresInSec * 1000L)
            while (isActive && System.currentTimeMillis() < deadline) {
                delay(code.intervalSec * 1000L)
                val token = runCatching {
                    watchProgressStore.pollTraktDeviceToken(creds, code.deviceCode)
                }.getOrNull()
                if (token != null) {
                    keyStore.saveTraktTokens(token.accessToken, token.refreshToken, token.expiresInSec)
                    refreshCredentials()
                    _settingsState.update {
                        it.copy(
                            traktDeviceCode = null,
                            isPollingTrakt = false,
                            traktStatusMessage = "Trakt connected!"
                        )
                    }
                    showToast("Trakt connected!")
                    return@launch
                }
            }
            _settingsState.update {
                it.copy(isPollingTrakt = false, traktStatusMessage = "Trakt code expired. Try again.")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            _settingsState.update {
                it.copy(isPollingTrakt = false, traktStatusMessage = e.message ?: "Trakt auth failed")
            }
        }
    }
}

internal suspend fun HubViewModel.syncTraktNowImpl() {
    val gen = profileGeneration.get()
    val syncProfileId = _activeProfile.value.id // captured at call time
    val creds = withContext(Dispatchers.IO) { keyStore.getCredentials() }
    if (!creds.hasTraktAuth) {
        showToast("Connect Trakt first to sync")
        return
    }
    try {
        val (watchlistCount, progressCount) = withContext(Dispatchers.IO) {
            val remoteWatchlist = runCatching { watchProgressStore.pullTraktWatchlist(creds) }
                .getOrDefault(emptyList())
            var addedWatchlist = 0
            for (item in remoteWatchlist) {
                if (!watchProgressStore.isInWatchlist(item.tmdbId, item.mediaType)) {
                    val added = watchProgressStore.addToWatchlist(
                        WatchlistItem(
                            tmdbId = item.tmdbId,
                            mediaType = item.mediaType,
                            title = item.title,
                            posterPath = item.posterPath,
                            year = item.year?.toString()
                        ),
                        syncProfileId
                    )
                    if (!added) break // profile switched mid-sync: stop writing into the wrong list
                    addedWatchlist++
                }
            }
            val remoteProgress = runCatching { watchProgressStore.pullTraktPlaybackProgress(creds) }
                .getOrDefault(emptyList())
            var mergedProgress = 0
            for (entry in remoteProgress) {
                val existing = watchProgressStore.getEntry(
                    entry.tmdbId,
                    entry.mediaType,
                    entry.season,
                    entry.episode
                )
                if (shouldAcceptTraktEntry(existing, entry)) {
                    if (!watchProgressStore.upsertProgress(entry, expectedProfileId = syncProfileId)) break
                    mergedProgress++
                }
            }
            addedWatchlist to mergedProgress
        }
        if (profileGeneration.get() != gen) return
        val updatedCw = withContext(Dispatchers.IO) { watchProgressStore.getContinueWatching() }
        val updatedWl = withContext(Dispatchers.IO) { watchProgressStore.getWatchlist() }
        _watchlist.value = updatedWl
        _homeState.update { it.copy(continueWatching = updatedCw) }
        showToast("Trakt synced ($watchlistCount watchlist · $progressCount continue watching)")
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        showToast(e.message ?: "Trakt sync failed")
    }
}

internal fun HubViewModel.disconnectTraktImpl() {
    traktPollJob?.cancel()
    keyStore.clearTraktAuth()
    refreshCredentials()
    _settingsState.update {
        it.copy(traktDeviceCode = null, isPollingTrakt = false, traktStatusMessage = "Disconnected")
    }
}


fun HubViewModel.hostWatchParty(customRoomCode: String? = null): String {
    val relay = keyStore.getWatchPartyRelayUrl()
    val code = watchPartyClient.startRoom(
        scope = scope,
        roomCode = customRoomCode ?: WatchPartyClient.generateRoomCode(),
        relayBaseUrl = relay,
        onEvent = { ev ->
            scope.launch(Dispatchers.Main.immediate) {
                suppressWatchPartyBroadcastUntilMs = System.currentTimeMillis() + 1_500L
                if (ev.action == "open" && ev.tmdbId > 0) {
                    showToast("Watch Party: Opening ${ev.title.ifBlank { "movie" }}...")
                    navigateTo(
                        HubRoute.Detail(
                            MediaItemMeta(
                                tmdbId = ev.tmdbId,
                                mediaType = ev.mediaType,
                                title = ev.title.ifBlank { "Shared Title" }
                            )
                        )
                    )
                    return@launch
                }
                val bridge = livePlayerBridge ?: return@launch
                val localPosMs = bridge.getPositionMs()
                val localPosSec = localPosMs / 1000.0
                when (ev.action) {
                    "play" -> {
                        if (WatchPartyClient.shouldApplyRemoteSeek(localPosSec, ev.positionSec)) {
                            bridge.seekRelativeMs(((ev.positionSec * 1000.0) - localPosMs).toLong())
                        }
                        if (bridge.isPaused()) bridge.togglePause()
                    }
                    "pause" -> {
                        if (!bridge.isPaused()) bridge.togglePause()
                    }
                    "seek" -> {
                        if (WatchPartyClient.shouldApplyRemoteSeek(localPosSec, ev.positionSec)) {
                            bridge.seekRelativeMs(((ev.positionSec * 1000.0) - localPosMs).toLong())
                        }
                    }
                    "join" -> showToast("Friend joined Watch Party!")
                }
            }
        },
        onConnectionChanged = { connected ->
            _watchPartyState.update {
                it.copy(
                    isConnected = connected,
                    lastStatus = if (connected) "Live" else "Reconnecting..."
                )
            }
        }
    )
    _watchPartyState.value = WatchPartyState(roomCode = code, isConnected = false, lastStatus = "Connecting...")
    watchPartyClient.sendEvent(scope, "join")
    showToast("Watch Party Room: $code", 5_000L)
    return code
}

internal fun HubViewModel.broadcastWatchPartyPlaybackImpl(
    action: String,
    positionSec: Double = 0.0,
    title: String = "",
    tmdbId: Int = 0,
    mediaType: String = "movie"
) {
    if (action == "play" || action == "pause" || action == "stop") {
        triggerSmartLights(action, title)
    }
    if (!_watchPartyState.value.isActive) return
    if (System.currentTimeMillis() < suppressWatchPartyBroadcastUntilMs) return
    watchPartyClient.sendEvent(
        scope = scope,
        action = action,
        positionSec = positionSec,
        title = title,
        tmdbId = tmdbId,
        mediaType = mediaType
    )
}

fun HubViewModel.leaveWatchParty() {
    if (_watchPartyState.value.isActive) {
        watchPartyClient.sendEvent(scope, "leave")
    }
    watchPartyClient.stop()
    _watchPartyState.value = WatchPartyState()
    showToast("Left Watch Party")
}

internal fun HubViewModel.triggerSmartLightsImpl(event: String, title: String = "") {
    SmartHomeWebhook.triggerAsync(scope, keyStore.getSmartLightsWebhookUrl(), event, title)
}

// --- Voice & Scene Jumping ---


internal fun encodeHomeCacheJson(snapshot: HomeCacheSnapshot): String {
    val root = JSONObject()
    root.put("cachedAtMs", snapshot.cachedAtMs)
    root.put("movies", encodeMediaList(snapshot.movies))
    root.put("shows", encodeMediaList(snapshot.shows))
    return root.toString()
}

internal fun decodeHomeCacheJson(raw: String): HomeCacheSnapshot? {
    val root = JSONObject(raw)
    val movies = decodeMediaList(root.optJSONArray("movies"))
    val shows = decodeMediaList(root.optJSONArray("shows"))
    return HomeCacheSnapshot(
        movies = movies,
        shows = shows,
        cachedAtMs = root.optLong("cachedAtMs", 0L)
    )
}

private fun encodeMediaList(items: List<MediaItemMeta>): JSONArray {
    val arr = JSONArray()
    items.take(24).forEach { item ->
        arr.put(
            JSONObject()
                .put("tmdbId", item.tmdbId)
                .put("mediaType", item.mediaType)
                .put("title", item.title)
                .put("year", item.year ?: JSONObject.NULL)
                .put("overview", item.overview)
                .put("rating", item.rating)
                .put("runtimeMin", item.runtimeMin ?: JSONObject.NULL)
                .put("posterPath", item.posterPath ?: JSONObject.NULL)
                .put("backdropPath", item.backdropPath ?: JSONObject.NULL)
        )
    }
    return arr
}

private fun decodeMediaList(arr: JSONArray?): List<MediaItemMeta> {
    if (arr == null) return emptyList()
    return buildList(arr.length()) {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            add(
                MediaItemMeta(
                    tmdbId = obj.optInt("tmdbId"),
                    mediaType = obj.optString("mediaType", "movie"),
                    title = obj.optString("title", ""),
                    year = if (obj.isNull("year")) null else obj.optInt("year"),
                    overview = obj.optString("overview", ""),
                    rating = obj.optDouble("rating", 0.0),
                    runtimeMin = if (obj.isNull("runtimeMin")) null else obj.optInt("runtimeMin"),
                    posterPath = obj.optString("posterPath").takeIf { it.isNotBlank() && it != "null" },
                    backdropPath = obj.optString("backdropPath").takeIf { it.isNotBlank() && it != "null" }
                )
            )
        }
    }
}

