package com.glassplayer.tv.hub.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.R
import com.glassplayer.tv.awaitPendingBackgroundStops
import com.glassplayer.tv.hub.data.*
import com.glassplayer.tv.hub.versions.listSeparator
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
    val stamp = viewerStamp()
    addonHealthJob = scope.launch {
        val urls = withContext(Dispatchers.IO) { keyStore.getCredentials().scraperBaseUrls }
        if (urls.isEmpty()) {
            _addonHealth.value = emptyList()
            _isCheckingAddons.value = false
            return@launch
        }
        _isCheckingAddons.value = true
        val statuses = runCatching { scraperClient.checkAddonsHealth(urls) }.getOrDefault(emptyList())
        ensureActive() // runCatching also caught a cancellation: a replaced check publishes nothing
        if (stamp.isCurrent()) _addonHealth.value = statuses
        _isCheckingAddons.value = false
    }
}

internal fun HubViewModel.testOpenAiKeyImpl() {
    openAiKeyTestJob?.cancel()
    val stamp = viewerStamp()
    openAiKeyTestJob = scope.launch {
        _isTestingOpenAiKey.value = true
        _openAiKeyTestStatus.value = KeyTestStatus(str(R.string.home_openai_testing))
        val result = withContext(Dispatchers.IO) {
            openAiClient.testApiKey()
        }
        _isTestingOpenAiKey.value = false
        if (!stamp.isCurrent()) {
            _openAiKeyTestStatus.value = null
            return@launch
        }
        result.onSuccess {
            val verified = str(R.string.openai_key_verified)
            _openAiKeyTestStatus.value = KeyTestStatus(verified, verified = true)
            showToast(verified)
        }.onFailure { err ->
            val detail = errorText(err, R.string.home_openai_verify_failed)
            _openAiKeyTestStatus.value = KeyTestStatus(detail)
            showToast(detail, durationMs = 4_500L)
        }
    }
}

internal fun HubViewModel.testWifiSpeedImpl() {
    if (_isTestingWifiSpeed.value || wifiSpeedTestJob?.isActive == true) return
    val stamp = viewerStamp()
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
                mbps >= 60 -> str(R.string.home_speed_tier_cinema)
                mbps >= 20 -> str(R.string.home_speed_tier_balanced)
                else -> str(R.string.home_speed_tier_hd)
            }
            showToastFor(stamp, str(R.string.home_toast_wifi_speed, mbps, tier))
        }.onFailure {
            showToastFor(stamp, str(R.string.home_toast_wifi_failed))
        }
    }
}

fun HubViewModel.checkForAppUpdate(forceRefresh: Boolean = false) {
    updateCheckJob?.cancel()
    val stamp = viewerStamp()
    updateCheckJob = scope.launch {
        _isCheckingUpdate.value = true
        val result = updateChecker.checkForUpdate(currentAppVersion, forceRefresh = forceRefresh)
        _isCheckingUpdate.value = false
        result.onSuccess { info ->
            _availableUpdate.value = info
            if (info != null) {
                _updateDismissed.value = false
                if (forceRefresh) showToastFor(stamp, str(R.string.home_update_available, info.versionName))
            } else if (forceRefresh) {
                showToastFor(stamp, str(R.string.home_toast_up_to_date, currentAppVersion))
            }
        }.onFailure { err ->
            if (forceRefresh) {
                showToastFor(stamp, errorText(err, R.string.home_toast_update_check_failed))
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
    val stamp = viewerStamp() // only the viewer who tapped Install sees progress, messages and the installer
    updateDownloadJob = scope.launch {
        _updateDownloadProgress.value = 0
        val destFile = File(File(appContext.cacheDir, "updates"), "glassplayer-${info.versionName}.apk")
        val result = updateChecker.downloadApk(info.apkDownloadUrl, destFile) { progress ->
            _updateDownloadProgress.value = (progress * 100f).toInt().coerceIn(0, 100)
            if (!stamp.isCurrent()) _updateDownloadProgress.value = null // asked after the write: no late bar
        }
        _updateDownloadProgress.value = null
        result.onSuccess { apkFile ->
            val signatureOk = withContext(Dispatchers.IO) {
                updateChecker.verifyApkSignatureMatchesInstalled(appContext, apkFile)
            }
            if (!signatureOk) {
                withContext(Dispatchers.IO) { runCatching { apkFile.delete() } }
                showToastFor(stamp, str(R.string.home_toast_update_signature), 5_000L)
                return@onSuccess
            }
            if (!stamp.isCurrent()) return@onSuccess // the downloaded file waits; no installer for someone else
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
                showToastFor(stamp, str(R.string.home_toast_installer_error, errorText(err, R.string.home_allow_unknown_apps)), 5_000L)
            }
        }.onFailure { err ->
            showToastFor(stamp, errorText(err, R.string.home_toast_update_download_failed))
        }
    }
}


internal fun HubViewModel.toggleQualityRadarImpl(
    detail: MediaDetailsResult,
    target: RadarTargetQuality = RadarTargetQuality.FOUR_K
) {
    if (!viewerAllows(KidsFeature.RADAR)) return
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
            if (profileGeneration.get() != gen || !viewerAllows(KidsFeature.RADAR)) return@withContext
            _radarItems.value = updated
            val detailMeta = _detailState.value.meta
            if (detailMeta != null &&
                detailMeta.tmdbId == meta.tmdbId &&
                detailMeta.mediaType.equals(meta.mediaType, ignoreCase = true)
            ) {
                _detailState.update { it.copy(isOnRadar = !exists) }
            }
            showToast(
                if (exists) str(R.string.home_toast_radar_removed)
                else str(R.string.home_toast_radar_watching, target.label)
            )
        }
    }
}

internal fun HubViewModel.removeRadarItemImpl(tmdbId: Int, mediaType: String) {
    if (!viewerAllows(KidsFeature.RADAR)) return
    val writeProfileId = _activeProfile.value.id // captured on the calling thread
    val gen = profileGeneration.get()
    scope.launch(Dispatchers.IO) {
        if (!watchProgressStore.removeRadarItem(tmdbId, mediaType, writeProfileId)) return@launch
        val updated = watchProgressStore.getRadarItems()
        withContext(Dispatchers.Main.immediate) {
            if (profileGeneration.get() != gen || !viewerAllows(KidsFeature.RADAR)) return@withContext
            _radarItems.value = updated
            val detailMeta = _detailState.value.meta
            if (detailMeta != null &&
                detailMeta.tmdbId == tmdbId &&
                detailMeta.mediaType.equals(mediaType, ignoreCase = true)
            ) {
                _detailState.update { it.copy(isOnRadar = false) }
            }
            showToast(str(R.string.home_toast_radar_removed))
        }
    }
}

fun HubViewModel.checkQualityRadar() {
    if (!viewerAllows(KidsFeature.RADAR) || radarCheckJob?.isActive == true) return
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
                    if (profileGeneration.get() != gen || !viewerAllows(KidsFeature.RADAR)) return@withContext
                    _radarItems.value = refreshed
                    showToast(str(R.string.home_toast_now_available, item.title, foundBadge.orEmpty()), 5_000L)
                }
            }
        }
        if (anyChanged && profileGeneration.get() == gen) {
            val refreshed = watchProgressStore.getRadarItems()
            withContext(Dispatchers.Main.immediate) {
                if (profileGeneration.get() != gen || !viewerAllows(KidsFeature.RADAR)) return@withContext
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
    val viewer = viewerStamp()
    val kids = _activeProfile.value.isKids
    newEpisodeCheckJob?.cancel()
    newEpisodeCheckJob = scope.launch(Dispatchers.IO) {
        val tvProgressByShow = LinkedHashMap<Int, Pair<Int, Int>>()
        // Include completed episodes from full watch history so finishing S2E5 still detects newly aired S2E6
        val allHistory = watchProgressStore.getAllEntries()
        if (profileGeneration.get() != gen) return@launch
        // Kids: a show they are not admitted to is neither looked up nor badged.
        if (kids) lookUpRatings((continueWatching + allHistory).map { it.mediaType to it.tmdbId })
        shownToViewerOnMain(viewer, kids, continueWatching + allHistory) { it.mediaType to it.tmdbId }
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
                badges[tvId] = str(R.string.home_badge_new_episode, latestS, latestE)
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
    if (!viewerAllows(KidsFeature.CLOUD)) return
    val owner = cloudOwner // before the first suspension
    scope.launch {
        val hasDebrid = withContext(Dispatchers.IO) { keyStore.getCredentials().hasAnyDebridAuth }
        if (!cloudStillOwned(owner)) return@launch
        if (!hasDebrid) {
            if (!silent) {
                _cloudState.value = RdCloudUiState(
                    errorMessage = str(R.string.home_error_no_debrid)
                )
            }
            return@launch
        }
        if (!silent) _cloudState.update { it.copy(isLoading = true, errorMessage = null) }
        try {
            val mark = deletedCloudIds.size
            val list = activeDebridProvider.getTorrents(limit = 50, forceRefresh = !silent)
                .filterNot { it.id in deletedCloudIds.subList(mark, deletedCloudIds.size) }
            if (!cloudStillOwned(owner)) return@launch
            _cloudState.update { it.copy(torrents = list, isLoading = false, errorMessage = null) }
            val hasActiveDownloads = list.any { isTorrentInProgress(it.status) }
            if (hasActiveDownloads || trackedOrderingIds.isNotEmpty()) {
                startCloudPollingIfNeeded()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (!silent && cloudStillOwned(owner)) {
                _cloudState.update {
                    it.copy(isLoading = false, errorMessage = errorText(e, R.string.home_error_cloud_load))
                }
            }
        }
    }
}

private fun isTorrentInProgress(status: String): Boolean {
    val s = status.lowercase()
    return s == "downloading" || s == "queued" || s == "magnet_conversion" || s == "compressing" || s == "uploading"
}

internal fun HubViewModel.resumeCloudPollingIfPending() {
    if (trackedOrderingIds.isNotEmpty() || _cloudState.value.torrents.any { isTorrentInProgress(it.status) }) {
        startCloudPollingIfNeeded()
    }
}

internal fun HubViewModel.startCloudPollingIfNeeded() {
    if (!viewerAllows(KidsFeature.CLOUD) || appInBackground || cloudOrderPollJob?.isActive == true) return
    cloudOrderPollJob = scope.launch {
        while (isActive) {
            val pollIntervalMs = when {
                _currentRoute.value == HubRoute.Cloud -> 5_000L
                _currentRoute.value is HubRoute.Player && trackedOrderingIds.isEmpty() -> 30_000L
                else -> 20_000L
            }
            delay(pollIntervalMs)
            // This job is the poller's ownership token (only the viewer boundary or a normal stop cancels it):
            // checked on Main after every suspension.
            ensureActive()
            if (!viewerAllows(KidsFeature.CLOUD)) break
            val onCloud = _currentRoute.value == HubRoute.Cloud
            if (_currentRoute.value is HubRoute.Player && trackedOrderingIds.isEmpty()) continue
            val hasDebrid = withContext(offMain.io) { keyStore.getCredentials().hasAnyDebridAuth }
            ensureActive()
            if (!hasDebrid || !viewerAllows(KidsFeature.CLOUD)) break
            val limit = if (onCloud) 50 else 20
            // Only IDs tracked before this request may be retired: the list it returns cannot know a newer order
            val asked = trackedOrderingIds.toSet()
            // Hide only deletes recorded while this request was out; a request started later shows whatever the provider says
            val mark = deletedCloudIds.size
            val answer = runCatching { activeDebridProvider.getTorrents(limit = limit, forceRefresh = true) }
            ensureActive()
            if (!viewerAllows(KidsFeature.CLOUD)) break
            val list = answer.getOrNull()?.filterNot { it.id in deletedCloudIds.subList(mark, deletedCloudIds.size) }
                ?: continue
            _cloudState.update { it.copy(torrents = list) }

            val completedNow = asked.filter { id ->
                list.any { it.id == id && it.status.equals("downloaded", ignoreCase = true) }
            }
            completedNow.forEach { id ->
                trackedOrderingIds.remove(id)
                val torrent = list.firstOrNull { it.id == id }
                val name = torrent?.filename?.takeIf { it.isNotBlank() } ?: str(R.string.home_your_torrent)
                showToast(str(R.string.home_toast_ready_to_play, name), 5_500L)
            }

            // Clean up IDs that disappeared or errored out
            trackedOrderingIds.removeAll { id ->
                val t = list.firstOrNull { it.id == id }
                id in asked && (t == null || com.glassplayer.tv.hub.data.isFailedTorrentStatus(t.status))
            }

            val anyStillActive = list.any { isTorrentInProgress(it.status) } || trackedOrderingIds.isNotEmpty()
            if (!anyStillActive) break
        }
    }
}

internal fun HubViewModel.loadTorrentDetailsImpl(torrent: RdTorrent) {
    if (!viewerAllows(KidsFeature.CLOUD)) return
    val owner = cloudOwner
    scope.launch {
        _cloudState.update {
            it.copy(
                activeDetailsTorrent = torrent,
                activeTorrentDetails = null,
                isLoadingDetails = true
            )
        }
        val result = activeDebridProvider.getTorrentDetails(torrent.id)
        if (!cloudStillOwned(owner)) return@launch
        result.onSuccess { details ->
            _cloudState.update {
                it.copy(activeTorrentDetails = details, isLoadingDetails = false)
            }
        }.onFailure { err ->
            _cloudState.update {
                it.copy(activeDetailsTorrent = null, activeTorrentDetails = null, isLoadingDetails = false)
            }
            showToast(errorText(err, R.string.home_error_torrent_files))
        }
    }
}

internal fun HubViewModel.dismissTorrentDetailsImpl() {
    if (resolveJob?.isActive == true || _cloudState.value.resolvingTorrentId != null) { // Back abandons the resolve.
        startSession.cancel()
        resolveJob?.cancel()
        resolveJob = null
        _cloudState.update { it.copy(resolvingTorrentId = null) }
    }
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
        "${matchedMeta.title}${listSeparator(metaLang())}S${season.toString().padStart(2, '0')}E${episode.toString().padStart(2, '0')}"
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
    if (!viewerAllows(KidsFeature.CLOUD)) return
    val startToken = startSession.begin()
    dropResolve()
    resolveJob = scope.launch {
        _cloudState.update { it.copy(resolvingTorrentId = torrent.id) }
        try {
            val linkIdx = file.linkIndex
            val hosterLink = when {
                linkIdx != null && linkIdx in details.links.indices -> details.links[linkIdx]
                details.links.size == 1 -> details.links.first()
                else -> throw IllegalStateException(str(R.string.home_error_file_not_ready, details.status))
            }
            val directUrl = activeDebridProvider.unrestrictDirectLink(hosterLink).getOrThrow()
            val displayName = file.path.substringAfterLast('/').ifBlank { torrent.filename }
            val session = buildCloudPlaybackSession(
                directUrl = directUrl,
                primaryFilename = displayName,
                fallbackFilename = torrent.filename
            )
            _cloudState.update { it.copy(resolvingTorrentId = null, activeDetailsTorrent = null, activeTorrentDetails = null) }
            if (!startSession.isLive(startToken) || !viewerAllows(KidsFeature.CLOUD)) return@launch
            navigateTo(HubRoute.Player(session))
        } catch (ce: CancellationException) {
            _cloudState.update { state ->
                if (state.resolvingTorrentId == torrent.id) state.copy(resolvingTorrentId = null) else state
            }
            throw ce
        } catch (e: Exception) {
            val msg = errorText(e, R.string.home_error_play_file)
            _cloudState.update { it.copy(resolvingTorrentId = null) }
            showToast(msg)
        }
    }
}

internal fun HubViewModel.playRdTorrentImpl(torrent: RdTorrent) {
    if (!viewerAllows(KidsFeature.CLOUD)) return
    // Multi-file downloaded torrents open the Season-Pack File Picker so the user can pick any episode.
    if (torrent.links.size > 1) {
        loadTorrentDetails(torrent)
        return
    }
    val startToken = startSession.begin()
    dropResolve()
    resolveJob = scope.launch {
        _cloudState.update { it.copy(resolvingTorrentId = torrent.id, errorMessage = null) }
        try {
            var title = torrent.filename
            val firstLink = if (torrent.links.isNotEmpty()) {
                torrent.links.first()
            } else {
                val details = activeDebridProvider.getTorrentDetails(torrent.id).getOrThrow()
                if (!viewerAllows(KidsFeature.CLOUD)) return@launch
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
                    ?: throw IllegalStateException(str(R.string.home_error_no_links, details.status))
            }
            val directUrl = activeDebridProvider.unrestrictDirectLink(firstLink).getOrThrow()
            val session = buildCloudPlaybackSession(
                directUrl = directUrl,
                primaryFilename = title,
                fallbackFilename = torrent.filename
            )
            _cloudState.update { it.copy(resolvingTorrentId = null) }
            if (!startSession.isLive(startToken) || !viewerAllows(KidsFeature.CLOUD)) return@launch
            navigateTo(HubRoute.Player(session))
        } catch (ce: CancellationException) {
            _cloudState.update { state ->
                if (state.resolvingTorrentId == torrent.id) state.copy(resolvingTorrentId = null) else state
            }
            throw ce
        } catch (e: Exception) {
            val msg = errorText(e, R.string.home_error_play_cloud)
            _cloudState.update { it.copy(resolvingTorrentId = null, errorMessage = msg) }
            showToast(msg)
        }
    }
}

internal fun HubViewModel.deleteRdTorrentImpl(torrent: RdTorrent) {
    if (!viewerAllows(KidsFeature.CLOUD)) return
    val owner = cloudOwner
    scope.launch {
        activeDebridProvider.deleteTorrent(torrent.id) // returns Unit and swallows failures, so the id is logged regardless
        if (!cloudStillOwned(owner)) return@launch
        deletedCloudIds.add(torrent.id)
        trackedOrderingIds.remove(torrent.id)
        _cloudState.update { state ->
            state.copy(torrents = state.torrents.filterNot { it.id == torrent.id })
        }
        showToast(str(R.string.home_toast_cloud_deleted))
    }
}

// --- Settings, QR Onboarding & LAN Config ---


internal suspend fun HubViewModel.handleRemotePlayFromPhone(rawQuery: String): Result<String> {
    val query = rawQuery.trim()
    // Refused before any TV search (no query echo), and checked again after each suspension below.
    forPhone(LanAction.REMOTE_PLAY) { Result.success(Unit) }.onFailure { return Result.failure(it) }
    if (query.isBlank()) {
        return Result.failure(IllegalArgumentException(phoneStr(R.string.phone_enter_query)))
    }
    val creds = withContext(Dispatchers.IO) { keyStore.getCredentials() }
    forPhone(LanAction.REMOTE_PLAY) { Result.success(Unit) }.onFailure { return Result.failure(it) }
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

    return forPhone(LanAction.REMOTE_PLAY) {
        if (matchedMeta == null) {
            return@forPhone Result.failure(IllegalStateException(phoneStr(R.string.phone_no_match, query)))
        }
        showToast(str(R.string.home_toast_sent_from_phone, matchedMeta.title), 4_000L)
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
        Result.success(phoneStr(R.string.phone_sent_to_tv, matchedMeta.title))
    }
}

internal fun HubViewModel.startLanConfigServerImpl() {
    if (lanConfigServer?.isRunning == true || lanServerJob?.isActive == true) {
        val running = lanConfigServer ?: return
        scope.launch(Dispatchers.IO) { // localUrl() enumerates network interfaces
            val url = running.localUrl()
            synchronized(lanLock) {
                if (lanConfigServer === running) _settingsState.update { it.copy(lanServerUrl = url, lanServerError = null) }
            }
        }
        return
    }
    _settingsState.update { it.copy(lanServerError = null) }
    lanServerJob = scope.launch(Dispatchers.IO) {
        awaitPendingBackgroundStops() // the external remote server may still hold the port
        ensureActive()
        val server = LanConfigServer(
            keyStore = keyStore,
            onOrderMagnet = { magnet, titleHint ->
                val before = forPhone(LanAction.ORDER) { Result.success(cloudOwner) }
                val owner = before.getOrNull()
                if (owner == null) {
                    Result.failure(before.exceptionOrNull()!!)
                } else if (!keyStore.getCredentials().hasAnyDebridAuth) {
                    Result.failure(IllegalStateException(phoneStr(R.string.phone_connect_debrid)))
                } else {
                    val ordered = activeDebridProvider.orderMagnet(magnet)
                    forPhone(LanAction.ORDER) {
                        ordered.map { torrent ->
                            val label = torrent.filename.ifBlank { titleHint ?: torrent.hash }
                            if (owner === cloudOwner) {
                                if (torrent.status.equals("downloaded", ignoreCase = true)) {
                                    showToast(str(R.string.home_toast_ready_to_play, label), 5_000L)
                                } else {
                                    trackedOrderingIds.add(torrent.id)
                                    showToast(str(R.string.home_toast_ordered, label))
                                    startCloudPollingIfNeeded()
                                }
                                refreshCloudTorrents(silent = true)
                            }
                            phoneStr(R.string.phone_ordered, label, torrent.status)
                        }.recoverCatching { throw IllegalStateException(phoneReplyContext(appContext).errorText(it, R.string.phone_order_failed)) }
                    }
                }
            },
            onConfigSaved = { onPhoneSetupSaved(it) },
            sourceConfigProvider = { cachedSourceConfig() },
            onRdKeySaved = { refreshSourcesAfterRdKeySaved() },
            onRemotePlayRequest = { query -> handleRemotePlayFromPhone(query) },
            nowPlayingProvider = {
                val playerRoute = _currentRoute.value as? HubRoute.Player
                val bridge = livePlayerBridge
                if (playerRoute != null && bridge != null) {
                    val s = playerRoute.session
                    val meta = s.meta
                    val shown = admitsTitle(meta) // asked per reply: a kept player may show a title Kids may not see
                    val subtitle = if (!shown) {
                        ""
                    } else if (meta?.isTv == true && s.season != null && s.episode != null) {
                        val ep = s.episodeTitle?.takeIf { it.isNotBlank() }?.let { listSeparator(metaLang()) + it }.orEmpty()
                        "S${s.season}E${s.episode}$ep"
                    } else {
                        meta?.year?.toString().orEmpty()
                    }
                    val detailCast = _detailState.value
                        .takeIf { meta != null && it.isTitle(meta) }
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
                        title = meta?.title?.takeIf { shown && it.isNotBlank() } ?: s.request.title.takeUnless { activeProfile.value.isKids }.orEmpty(),
                        subtitle = subtitle,
                        positionMs = bridge.getPositionMs(),
                        durationMs = bridge.getDurationMs(),
                        isPaused = bridge.isPaused(),
                        nightMode = bridge.isNightMode(),
                        cast = if (shown) detailCast else emptyList()
                    )
                } else null
            },
            onRemoteCommand = { cmd, value ->
                // Phone remote = someone is there. Runs only inside an accepted turn.
                val wake = { bingeGuard.onUserInput().also { screensaverKeys.wake() }; Unit }
                when (cmd.lowercase()) {
                    "play_pause" -> phonePlayerButton(wake, { bridge -> bridge.togglePause() }) {
                        phoneStr(R.string.phone_toggled_playback)
                    }
                    "seek_rel" -> {
                        val deltaSec = value?.toLongOrNull() ?: 0L
                        phonePlayerButton(wake, { bridge -> bridge.seekRelativeMs(deltaSec * 1000L) }) {
                            val sign = if (deltaSec >= 0) "+" else ""
                            phoneStr(R.string.phone_seeked, "${sign}${deltaSec}s")
                        }
                    }
                    "what_said" -> phonePlayerButton(wake, { bridge -> bridge.triggerWhatDidTheySay() }) {
                        phoneStr(R.string.phone_rewound_temp_subs)
                    }
                    "night_mode" -> phonePlayerButton(wake, { bridge -> bridge.toggleNightMode() }) {
                        phoneStr(R.string.phone_toggled_night)
                    }
                    "ask_ai" -> {
                        val q = value?.trim().orEmpty()
                        if (q.isBlank()) {
                            Result.failure(IllegalArgumentException(phoneStr(R.string.phone_enter_question)))
                        } else {
                            forPhone(LanAction.ASK_AI) {
                                wake()
                                handleFallbackSpeechTranscript(q)
                                Result.success(phoneStr(R.string.phone_sent_to_ai, q))
                            }
                        }
                    }
                    else -> Result.failure(IllegalArgumentException(phoneStr(R.string.phone_unknown_command, cmd)))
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
                    showToast(str(R.string.home_toast_movie_night, picked.title))
                    navigateTo(HubRoute.Detail(picked))
                }
            },
            watchPartyStatusProvider = { _watchPartyState.value },
            onWatchPartyCommand = { action, code ->
                when (action) {
                    "host" -> {
                        val hosted = hostWatchParty(null)
                        if (hosted.isEmpty()) Result.failure(IllegalStateException(phoneStr(R.string.phone_party_unsupported)))
                        else Result.success(phoneStr(R.string.phone_party_hosted, hosted))
                    }
                    "join" -> {
                        val clean = WatchPartyClient.normalizeRoomCode(code)
                        if (clean.isEmpty()) {
                            Result.failure(IllegalArgumentException(phoneStr(R.string.phone_party_bad_code)))
                        } else {
                            val joined = hostWatchParty(clean)
                            if (joined.isEmpty()) Result.failure(IllegalStateException(phoneStr(R.string.phone_party_unsupported)))
                            else Result.success(phoneStr(R.string.phone_party_joined, joined))
                        }
                    }
                    "leave" -> {
                        leaveWatchParty()
                        Result.success(phoneStr(R.string.phone_party_left))
                    }
                    else -> Result.failure(IllegalArgumentException(phoneStr(R.string.phone_party_unsupported)))
                }
            },
            requireSessionToken = true,
            keyExportConfirmation = lanKeyExportConfirmation,
            viewer = lanViewerGate()
        )
        try {
            val url = (com.glassplayer.tv.hub.data.LanExposureHold.startUnlessHeld(this@startLanConfigServerImpl, { server.stop(); stopLanConfigServer() }) { server.start() } ?: return@launch).value
            val published = synchronized(lanLock) {
                isActive.also { live ->
                    if (live) {
                        lanConfigServer = server
                        _settingsState.update { it.copy(lanServerUrl = url, lanServerError = null) }
                    }
                }
            }
            if (!published) {
                server.stop()
                return@launch
            }
            keepPhoneLinkFresh(server)
        } catch (ce: CancellationException) {
            server.stop()
            throw ce
        } catch (e: Throwable) {
            server.stop()
            publishLanServerFailure(e)
        }
    }
}

internal fun HubViewModel.stopLanConfigServerImpl() = synchronized(lanLock) {
    lanServerJob?.cancel()
    lanServerJob = null
    lanConfigServer?.stop()
    lanConfigServer = null; com.glassplayer.tv.hub.data.LanExposureHold.forget(this)
    _settingsState.update { it.copy(lanServerUrl = null, lanServerError = null) }
}


internal fun HubViewModel.startRdDeviceAuthImpl() {
    rdPollJob?.cancel()
    val stamp = viewerStamp()
    // The sign-in itself is device work and finishes; what it says is only for the viewer who started it.
    fun message(res: Int): String? = if (stamp.isCurrent()) str(res) else null
    rdPollJob = scope.launch {
        _settingsState.update { it.copy(isPollingRd = true, rdStatusMessage = str(R.string.home_rd_requesting_code)) }
        try {
            val code = realDebridClient.requestDeviceCode()
            if (!stamp.isCurrent()) { // nobody saw this code, so nobody can enter it
                _settingsState.update { it.copy(isPollingRd = false, rdStatusMessage = null) }
                return@launch
            }
            _settingsState.update {
                it.copy(
                    rdDeviceCode = code,
                    rdStatusMessage = str(R.string.home_auth_scan_qr, code.verificationUrl, code.userCode)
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
                            rdStatusMessage = message(R.string.home_rd_connected)
                        )
                    }
                    showToastFor(stamp, str(R.string.home_rd_connected))
                    return@launch
                }
            }
            _settingsState.update {
                it.copy(isPollingRd = false, rdStatusMessage = message(R.string.home_rd_code_expired))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            _settingsState.update {
                it.copy(isPollingRd = false, rdStatusMessage = errorText(e, R.string.home_rd_auth_failed).takeIf { stamp.isCurrent() })
            }
        }
    }
}

internal fun HubViewModel.disconnectRdImpl() {
    rdPollJob?.cancel()
    cloudOrderPollJob?.cancel()
    cloudOwner = Any()
    _detailState.update { it.copy(isOrderingStream = false) }
    multiDebridRouter.clearAllCaches()
    if (activeDebridProvider !== multiDebridRouter) {
        activeDebridProvider.clearAllCaches()
    }
    keyStore.clearRdAuth()
    refreshCredentials()
    _cloudState.value = RdCloudUiState()
    _settingsState.update {
        it.copy(rdDeviceCode = null, isPollingRd = false, rdStatusMessage = str(R.string.home_disconnected))
    }
}

/** Hosts or joins a room and returns its code; "" when this viewer may not use Watch Party. */
fun HubViewModel.hostWatchParty(customRoomCode: String? = null): String {
    if (!viewerAllows(KidsFeature.WATCH_PARTY)) return ""
    val relay = keyStore.getWatchPartyRelayUrl()
    val room = Any()
    watchPartyRoom = room
    val code = watchPartyClient.startRoom(
        scope = scope,
        roomCode = customRoomCode ?: WatchPartyClient.generateRoomCode(),
        relayBaseUrl = relay,
        onEvent = { ev ->
            scope.launch(Dispatchers.Main.immediate) {
                if (watchPartyRoom !== room || !viewerAllows(KidsFeature.WATCH_PARTY)) return@launch
                suppressWatchPartyBroadcastUntilMs = System.currentTimeMillis() + 1_500L
                if (ev.action == "open" && ev.tmdbId > 0) {
                    showToast(str(R.string.home_party_opening, ev.title.ifBlank { str(R.string.home_party_movie) }))
                    navigateTo(
                        HubRoute.Detail(
                            MediaItemMeta(
                                tmdbId = ev.tmdbId,
                                mediaType = ev.mediaType,
                                title = ev.title.ifBlank { str(R.string.home_party_shared_title) }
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
                    "join" -> showToast(str(R.string.home_party_friend_joined))
                }
            }
        },
        onConnectionChanged = { connected ->
            scope.launch(Dispatchers.Main.immediate) {
                if (watchPartyRoom !== room || !viewerAllows(KidsFeature.WATCH_PARTY)) return@launch
                _watchPartyState.update {
                    it.copy(
                        isConnected = connected,
                        lastStatus = str(if (connected) R.string.home_party_live else R.string.home_party_reconnecting)
                    )
                }
            }
        }
    )
    _watchPartyState.value = WatchPartyState(roomCode = code, isConnected = false, lastStatus = str(R.string.home_party_connecting))
    watchPartyClient.sendEvent(scope, "join")
    showToast(str(R.string.home_party_room, code), 5_000L)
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
    // Smart lights above are not a party feature; only the room send is gated.
    if (!viewerAllows(KidsFeature.WATCH_PARTY) || !_watchPartyState.value.isActive) return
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
    if (!viewerAllows(KidsFeature.WATCH_PARTY)) return // the viewer boundary already stopped any room
    if (_watchPartyState.value.isActive) {
        watchPartyClient.sendEvent(scope, "leave")
    }
    watchPartyRoom = null
    watchPartyClient.stop()
    _watchPartyState.value = WatchPartyState()
    showToast(str(R.string.home_party_left))
}

internal fun HubViewModel.triggerSmartLightsImpl(event: String, title: String = "") {
    SmartHomeWebhook.triggerAsync(scope, keyStore.getSmartLightsWebhookUrl(), event, title)
}

// --- Voice & Scene Jumping ---


internal fun encodeHomeCacheJson(snapshot: HomeCacheSnapshot): String {
    val root = JSONObject()
    root.put("cachedAtMs", snapshot.cachedAtMs)
    root.put("lang", ContentLanguage.tag())
    root.put("movies", encodeMediaList(snapshot.movies))
    root.put("shows", encodeMediaList(snapshot.shows))
    return root.toString()
}

internal fun decodeHomeCacheJson(raw: String): HomeCacheSnapshot? {
    val root = JSONObject(raw)
    if (root.optString("lang") != ContentLanguage.tag()) return null // titles were fetched in another language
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

