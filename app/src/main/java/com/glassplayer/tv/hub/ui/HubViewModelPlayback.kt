package com.glassplayer.tv.hub.ui

import android.net.Uri
import com.glassplayer.tv.GPStartup
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.OnlineSubtitleOption
import com.glassplayer.tv.R
import com.glassplayer.tv.SkipSegmentKind
import com.glassplayer.tv.SkippableSegment
import com.glassplayer.tv.SwitchableSource
import com.glassplayer.tv.XRayCastMember
import com.glassplayer.tv.hub.data.*
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import com.glassplayer.tv.hub.voice.MediaKind
import com.glassplayer.tv.hub.voice.SceneJumpResolver
import com.glassplayer.tv.hub.versions.SwitchableMapping
import com.glassplayer.tv.hub.versions.listSeparator
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import java.io.File

private const val WARMED_SUBTITLE_TTL_MS = 5L * 60L * 1000L // 5 minutes
private const val WARMED_STREAM_TTL_MS = 4L * 60L * 1000L // 4 minutes
private const val PLAY_FOCUS_DWELL_MS = 800L
private const val HOME_CACHE_LOOKUP_TIMEOUT_MS = 1_500L
internal const val LOCAL_CACHE_SOURCE_LABEL = "Home server"
private const val SUBTITLE_WAIT_MS = 1_500L

private fun warmMediaKey(meta: MediaItemMeta, season: Int?, episode: Int?): String =
    "${meta.mediaType}:${meta.tmdbId}:${season ?: 0}:${episode ?: 0}"

/** Warmed-subtitle cache key; includes language so an EN->AR switch never serves the old file. */
private fun warmSubKey(meta: MediaItemMeta, season: Int?, episode: Int?, lang: String): String =
    warmedSubtitleKey(meta.mediaType, meta.tmdbId, season, episode, lang)

/**
 * The single read path for prefetch/launch subtitle language: the hub key store preference plus
 * the auto-download toggle. Null means "do not fetch" (off, invalid, or auto-download disabled).
 */
private fun HubViewModel.subtitleFetchLangOrNull(mediaType: String, tmdbId: Int): String? {
    val showPref = watchProgressStore.getShowTrackPreference(tmdbId, mediaType)
    return resolveSubtitleFetchLang(
        showLang = showPref?.subtitleLang,
        showSubtitlesOff = showPref?.subtitlesOff == true,
        globalPref = keyStore.getPreferredSubtitleLang(),
        autoDownload = playerPrefs.autoDownloadSubtitles
    )
}

private fun streamCandidateKey(ranked: RankedStream?): String? =
    ranked?.stream?.let { it.infoHash.lowercase().ifBlank { it.directUrl.orEmpty() } }?.takeIf { it.isNotBlank() }

internal fun HubViewModel.cancelWarmedStreamResolve() {
    inFlightWarmResolve?.cancel()
    inFlightWarmResolve = null
    warmedStreamKey = null
    warmedStreamTopHash = null
    warmedStreamStartedAtMs = 0L
}

internal fun HubViewModel.cancelDetailWarmUp() {
    warmDetailReadOnlyJob?.cancel()
    warmDetailReadOnlyJob = null
    playFocusDwellJob?.cancel()
    playFocusDwellJob = null
    cancelWarmedStreamResolve()
}

/**
 * Zero-write background warm-up on Detail open:
 * 1. Fetches IMDb ID via lightweight 200-byte TMDB external_ids if missing.
 * 2. Pre-downloads the best subtitle into [warmedSubtitleCache] (5-min TTL).
 * Performs ZERO Real-Debrid writes.
 */
internal fun HubViewModel.warmDetailReadOnly(meta: MediaItemMeta, season: Int?, episode: Int?) {
    warmDetailReadOnlyJob?.cancel(); val viewer = viewerStamp()
    warmDetailReadOnlyJob = scope.launch(Dispatchers.IO) {
        val effectiveImdbId = if (!meta.imdbId.isNullOrBlank()) {
            meta.imdbId
        } else {
            val fetched = runCatching { tmdbClient.getImdbId(meta.mediaType, meta.tmdbId) }.getOrNull()
            if (!fetched.isNullOrBlank()) {
                withContext(Dispatchers.Main.immediate) {
                    if (!viewer.isCurrent()) return@withContext; val current = _detailState.value
                    val currentMeta = current.meta
                    if (currentMeta != null && current.isTitle(meta) && currentMeta.imdbId.isNullOrBlank()) {
                        val updatedMeta = currentMeta.copy(imdbId = fetched)
                        _detailState.update {
                            it.copy(
                                meta = updatedMeta,
                                details = it.details?.copy(meta = updatedMeta)
                            )
                        }
                        if (updatedMeta.isTv && season != null && episode != null && current.rankedStreams.isEmpty() && !current.isLoadingStreams) {
                            loadStreamsForEpisode(fetched, season, episode)
                        } else if (!updatedMeta.isTv && current.rankedStreams.isEmpty() && !current.isLoadingStreams) {
                            loadStreamsForMovie(updatedMeta)
                        }
                    }
                }
            }
            fetched
        }

        val preferredLang = subtitleFetchLangOrNull(meta.mediaType, meta.tmdbId) ?: return@launch
        val subKey = warmSubKey(meta, season, episode, preferredLang)
        val nowMs = System.currentTimeMillis()
        val cached = warmedSubtitleCache[subKey]
        if (cached != null && nowMs - cached.first < WARMED_SUBTITLE_TTL_MS && cached.second.exists()) {
            return@launch
        }
        val downloaded = runCatching {
            subtitleClient.searchAndDownloadBestSubtitle(
                imdbId = effectiveImdbId,
                tmdbId = meta.tmdbId,
                title = meta.title,
                mediaType = meta.mediaType,
                season = season,
                episode = episode,
                preferredLang = preferredLang
            )
        }.getOrNull()
        if (downloaded != null && downloaded.exists()) {
            warmedSubtitleCache[subKey] = System.currentTimeMillis() to downloaded
        }
    }
}

/**
 * Play-button dwell pre-warm: after 800ms of focus on Play, starts a single shared
 * Real-Debrid resolve for the top 2 ranked streams so clicking Play launches near-instantly.
 */
fun HubViewModel.onPlayButtonFocused(focused: Boolean, meta: MediaItemMeta, season: Int?, episode: Int?) {
    if (!focused) {
        playFocusDwellJob?.cancel()
        playFocusDwellJob = null
        return
    }
    playFocusDwellJob?.cancel(); val viewer = viewerStamp()
    playFocusDwellJob = scope.launch {
        // If Play auto-focused on Detail open before addons returned streams, wait cleanly for
        // streams to arrive first; cancelled automatically if focus leaves Play.
        withTimeoutOrNull(12_000L) {
            _detailState.first {
                it.isTitle(meta) && it.rankedStreams.isNotEmpty()
            }
        } ?: return@launch
        delay(PLAY_FOCUS_DWELL_MS)
        val creds = withContext(Dispatchers.IO) { keyStore.getCredentials() }
        if (!creds.hasAnyDebridAuth || !viewer.isCurrent()) return@launch
        val detail = _detailState.value
        if (detail.rankedStreams.isEmpty() || detail.isResolvingStream) return@launch
        val effectiveSeason = if (meta.isTv) season ?: detail.selectedSeason else null
        val effectiveEpisode = if (meta.isTv) episode ?: detail.selectedEpisode?.episodeNumber else null
        if (!detail.holdsStreamsFor(meta, effectiveSeason, effectiveEpisode)) return@launch
        val key = warmMediaKey(meta, effectiveSeason, effectiveEpisode)
        val topCandidates = detail.rankedStreams.take(2)
        val topHash = streamCandidateKey(topCandidates.firstOrNull()) ?: return@launch
        val existing = inFlightWarmResolve
        val isFresh = warmedStreamKey == key &&
            warmedStreamTopHash == topHash &&
            (System.currentTimeMillis() - warmedStreamStartedAtMs) < WARMED_STREAM_TTL_MS
        if (isFresh && existing != null && !existing.isCancelled) return@launch

        inFlightWarmResolve?.cancel()
        warmedStreamKey = key
        warmedStreamTopHash = topHash
        warmedStreamStartedAtMs = System.currentTimeMillis()
        inFlightWarmResolve = scope.async(Dispatchers.IO) {
            runCatching {
                activeDebridProvider.resolveBestCachedStream(
                    rankedStreams = topCandidates,
                    maxAttempts = 2,
                    season = effectiveSeason,
                    episode = effectiveEpisode
                )
            }.getOrNull()
        }
    }
}

internal fun HubViewModel.loadStreamsForMovie(meta: MediaItemMeta) {
    streamsJob?.cancel(); val viewer = viewerStamp()
    streamsJob = scope.launch {
        _detailState.update { it.copy(isLoadingStreams = true, uncachedOrderAvailable = false) }
        val resolvedMeta = ensureImdbId(meta)
        val imdbId = resolvedMeta.imdbId
        if (imdbId.isNullOrBlank()) {
            _detailState.updateFor(viewer) { it.copy(isLoadingStreams = false) }
            return@launch
        }
        val (dvSupported, hideCam, audioLang) = withContext(Dispatchers.IO) {
            val creds = keyStore.getCredentials()
            Triple(
                effectiveDolbyVisionSupport(creds),
                creds.hideCamStreams,
                creds.preferredAudioLang
            )
        }
        val hdr10PlusSupported = withContext(Dispatchers.IO) { effectiveHdr10PlusSupport() }
        val ranked = runCatching {
            scraperClient.fetchAndRankMovieStreams(
                imdbId,
                tvSupportsHdr10Plus = hdr10PlusSupported,
                tvSupportsDolbyVision = dvSupported,
                hideCamStreams = hideCam,
                preferredAudioLang = audioLang
            )
        }.getOrDefault(emptyList()); if (!isActive || !viewer.isCurrent()) return@launch
        _currentAvailableStreams.value = ranked.map { it.stream }
        _detailState.update {
            it.copy(
                meta = if (it.isTitle(resolvedMeta) && it.meta?.imdbId.isNullOrBlank()) resolvedMeta else it.meta,
                rankedStreams = ranked,
                isLoadingStreams = false,
                uncachedOrderAvailable = ranked.any { r -> r.stream.infoHash.isNotBlank() }
            )
        }
    }
}

internal fun HubViewModel.loadStreamsForEpisode(imdbId: String, season: Int, episode: Int) {
    episodeStreamJob?.cancel()
    episodeStreamJob = scope.launch {
        loadStreamsForEpisodeInternal(imdbId, season, episode)
    }
}

internal suspend fun HubViewModel.loadStreamsForEpisodeInternal(imdbId: String, season: Int, episode: Int) {
    val viewer = viewerStamp()
    val (dvSupported, hideCam, audioLang) = withContext(Dispatchers.IO) {
        val creds = keyStore.getCredentials()
        Triple(
            effectiveDolbyVisionSupport(creds),
            creds.hideCamStreams,
            creds.preferredAudioLang
        )
    }
    val hdr10PlusSupported = withContext(Dispatchers.IO) { effectiveHdr10PlusSupport() }
    _detailState.updateFor(viewer) { it.copy(isLoadingStreams = true, uncachedOrderAvailable = false) }
    val ranked = runCatching {
        scraperClient.fetchAndRankEpisodeStreams(
            imdbId,
            season,
            episode,
            tvSupportsHdr10Plus = hdr10PlusSupported,
            tvSupportsDolbyVision = dvSupported,
            hideCamStreams = hideCam,
            preferredAudioLang = audioLang
        )
    }.getOrDefault(emptyList()); if (!currentCoroutineContext().isActive || !viewer.isCurrent()) return
    _currentAvailableStreams.value = ranked.map { it.stream }
    _detailState.update {
        it.copy(
            rankedStreams = ranked,
            isLoadingStreams = false,
            uncachedOrderAvailable = ranked.any { r -> r.stream.infoHash.isNotBlank() }
        )
    }
}

// --- Smart Play, Cancelable Resolve & In-Player Source Hot-Swap ---

internal fun HubViewModel.cancelSmartPlayImpl() {
    resolveJob?.cancel()
    resolveJob = null
    startSession.cancel()
    playerActions.cancelSwitch()
    _detailState.update {
        it.copy(isResolvingStream = false, resolvingStatus = null)
    }
    showToast(str(R.string.home_toast_cancelled))
}

/**
 * 1-click Smart Play: resolves IMDb ID -> ranks streams for TV HDR profile ->
 * unrestricts best cached Real-Debrid stream -> downloads preferred subtitle -> launches Player.
 */
internal fun HubViewModel.smartPlay(
    meta: MediaItemMeta,
    season: Int? = null,
    episode: Int? = null,
    episodeTitle: String? = null,
    pendingSceneQuery: String? = null,
    forceInstant: Boolean = false,
    onFailure: (() -> Unit)? = null,
    deadline: ResolveDeadline? = null,
    preferLastGood: Boolean = false,
    startFromBeginning: Boolean = false, // "Start over": 0:00 for this launch only, the store is never touched
    continuation: Boolean = false, // Next Episode: more of what the live playback shows
    pressId: Int? = null // a timing the caller already started for this press
) {
    val press = pressId ?: GPStartup.begin("play", meta.title, 0L)
    if (refusedForViewer(meta, if (continuation) liveSession() else null, press)) { onFailure?.invoke(); return }
    supersedeResolve(); val viewer = viewerStamp().takeIf { _currentRoute.value !is HubRoute.Player } // Next Episode stays bound to playback
    // Pending from the press, so Back cancels the key read too
    _detailState.update { it.copy(isResolvingStream = true, resolvingStatus = null, errorMessage = null) }
    resolveJob = scope.launch(start = CoroutineStart.LAZY) { // held before it can finish
        val job = currentCoroutineContext()[Job]
        try {
            val creds = readWhileHere { keyStore.getCredentials() }
                ?: return@launch GPStartup.finishPress(press, "aborted", "why" to "left")
            val homeCacheBaseUrl = HomeCacheClient.normalizeServerUrl(creds.homeCacheServerUrl)
            val checkLocalCache = homeCacheBaseUrl.isNotEmpty() && !meta.isTv && meta.tmdbId > 0
                && viewerAllows(KidsFeature.HOME_CACHE)
            if (!creds.hasAnyDebridAuth && !checkLocalCache) {
                GPStartup.finishPress(press, "aborted", "why" to "no_debrid")
                showToast(str(R.string.home_toast_debrid_stream))
                navigateTo(HubRoute.Settings)
                return@launch
            }
            if (!shouldAutoChooseBestStream(creds.alwaysChooseSource, forceInstant, pendingSceneQuery) &&
                _currentRoute.value !is HubRoute.Detail && _currentRoute.value !is HubRoute.Player
            ) {
                GPStartup.finishPress(press, "aborted", "why" to "choose_source")
                navigateTo(HubRoute.Detail(meta, focusSourcesOnOpen = true))
                return@launch
            }
            val hdrLabel = com.glassplayer.tv.ResolvedFormatLabel.planned(appContext, HdrMode.fromKey(creds.hdrMode)).loadingQuality
            _detailState.update {
                it.copy(
                    isResolvingStream = true,
                    resolvingStatus = if (checkLocalCache) str(R.string.home_status_checking_cache) else str(R.string.home_status_finding, hdrLabel),
                    errorMessage = null
                )
            }
            if (!checkLocalCache) {
                showToast(str(R.string.home_toast_finding_for, hdrLabel, meta.title))
            }
            if (checkLocalCache) {
                val cachedStreamUrl = try {
                    withTimeoutOrNull(HOME_CACHE_LOOKUP_TIMEOUT_MS) {
                        homeCacheClient.findReadyStreamUrl(homeCacheBaseUrl, meta.tmdbId)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                if (!cachedStreamUrl.isNullOrBlank()) {
                    val localStream = ScraperStream(
                        infoHash = "local-cache-${meta.tmdbId}",
                        title = "$LOCAL_CACHE_SOURCE_LABEL${listSeparator(metaLang())}${meta.title}",
                        source = LOCAL_CACHE_SOURCE_LABEL,
                        directUrl = cachedStreamUrl
                    )
                    val localRanked = RankedStream(
                        stream = localStream,
                        score = Int.MAX_VALUE,
                        badges = listOf(LOCAL_CACHE_SOURCE_LABEL)
                    )
                    val localResolved = ResolvedStreamResult(
                        rankedStream = localRanked,
                        unrestrictedLink = RdUnrestrictedLink(
                            id = "local-cache-${meta.tmdbId}",
                            filename = meta.title,
                            downloadUrl = cachedStreamUrl
                        )
                    )
                    val existingRanked = _detailState.value.streamsFor(meta, null, null)
                    showToast(str(R.string.home_toast_playing_from, str(R.string.home_local_cache)))
                    resolveAndLaunch(
                        meta = meta,
                        candidates = listOf(localRanked),
                        allRankedForSwitching = listOf(localRanked) + existingRanked,
                        season = null,
                        episode = null,
                        episodeTitle = null,
                        pendingSceneQuery = pendingSceneQuery,
                        preResolvedStream = localResolved,
                        startFromBeginning = startFromBeginning,
                        press = press, viewer = viewer
                    )
                    return@launch
                }
                if (!creds.hasAnyDebridAuth) {
                    GPStartup.finishPress(press, "aborted", "why" to "no_debrid")
                    showToast(str(R.string.home_toast_debrid_stream))
                    navigateTo(HubRoute.Settings)
                    return@launch
                }
                _detailState.update {
                    it.copy(resolvingStatus = str(R.string.home_status_finding, hdrLabel))
                }
                showToast(str(R.string.home_toast_finding_for, hdrLabel, meta.title))
            }

            val resolvedMeta = deadline.bound { ensureImdbId(meta) }
            val imdbId = resolvedMeta.imdbId
                ?: throw IllegalStateException(str(R.string.home_error_no_imdb, resolvedMeta.title))
            GPStartup.mark("imdb_ok")

            val targetSeason = if (resolvedMeta.isTv) season ?: 1 else null
            val targetEpisode = if (resolvedMeta.isTv) episode ?: 1 else null

            val currentDetail = _detailState.value
            val canReuseDetailStreams = currentDetail.streamsFor(resolvedMeta, targetSeason, targetEpisode).isNotEmpty()

            val ranked = if (canReuseDetailStreams) {
                currentDetail.rankedStreams
            } else if (resolvedMeta.isTv && targetSeason != null && targetEpisode != null) deadline.bound {
                scraperClient.fetchAndRankEpisodeStreams(
                    imdbId,
                    targetSeason,
                    targetEpisode,
                    tvSupportsDolbyVision = effectiveDolbyVisionSupport(creds),
                    tvSupportsHdr10Plus = effectiveHdr10PlusSupport(creds),
                    hideCamStreams = creds.hideCamStreams,
                    preferredAudioLang = creds.preferredAudioLang
                )
            } else deadline.bound {
                scraperClient.fetchAndRankMovieStreams(
                    imdbId,
                    tvSupportsDolbyVision = effectiveDolbyVisionSupport(creds),
                    tvSupportsHdr10Plus = effectiveHdr10PlusSupport(creds),
                    hideCamStreams = creds.hideCamStreams,
                    preferredAudioLang = creds.preferredAudioLang
                )
            }
            GPStartup.mark("scrape_done", "n" to ranked.size, "detailReuse" to canReuseDetailStreams)
            if (ranked.isEmpty()) {
                val cloudFallback = deadline.bound {
                    tryResolveFromDebridCloudFallback(resolvedMeta, targetSeason, targetEpisode)
                }
                if (cloudFallback != null) {
                    showToast(str(R.string.home_toast_cloud_copy))
                    resolveAndLaunch(
                        meta = resolvedMeta,
                        candidates = listOf(cloudFallback.rankedStream),
                        allRankedForSwitching = listOf(cloudFallback.rankedStream),
                        season = targetSeason,
                        episode = targetEpisode,
                        episodeTitle = episodeTitle,
                        pendingSceneQuery = pendingSceneQuery,
                        preResolvedStream = cloudFallback,
                        deadline = deadline,
                        startFromBeginning = startFromBeginning,
                        press = press, viewer = viewer
                    )
                    return@launch
                }
                val emptyMsg = if (creds.scraperBaseUrls.isEmpty()) {
                    str(R.string.home_error_no_addons)
                } else {
                    str(R.string.home_error_no_streams)
                }
                throw IllegalStateException(emptyMsg)
            }
            if (!canReuseDetailStreams && _detailState.value.holdsStreamsFor(resolvedMeta, targetSeason, targetEpisode)) {
                _currentAvailableStreams.value = ranked.map { it.stream }
                _detailState.update {
                    it.copy(
                        meta = if (it.meta?.imdbId.isNullOrBlank()) resolvedMeta else it.meta,
                        rankedStreams = ranked,
                        isLoadingStreams = false,
                        uncachedOrderAvailable = ranked.any { r -> r.stream.infoHash.isNotBlank() }
                    )
                }
            }

            val releaseOrdered = sameReleaseFirst(ranked, resolvedMeta)
            // Resume: the version that played fine last time goes first when the fresh scrape still has it
            val lastGoodKey = LastGoodStreams.key(resolvedMeta.mediaType, resolvedMeta.tmdbId, targetSeason, targetEpisode)
            val (promoted, lastGoodHit) = if (preferLastGood) {
                val identity = withContext(Dispatchers.IO) { lastGoodStreamStore.get(lastGoodKey) }
                LastGoodStreams.promoteReporting(releaseOrdered, identity, System.currentTimeMillis())
            } else {
                releaseOrdered to false
            }
            GPStartup.mark("lastgood", "tried" to preferLastGood, "hit" to lastGoodHit)
            // Prove the top versions are not placeholder clips before the player opens
            val orderedRanked = proveTopCandidates(resolvedMeta, promoted, deadline)
            resolveAndLaunch(
                meta = resolvedMeta,
                candidates = orderedRanked,
                allRankedForSwitching = ranked,
                season = targetSeason,
                episode = targetEpisode,
                episodeTitle = episodeTitle,
                pendingSceneQuery = pendingSceneQuery,
                deadline = deadline,
                startFromBeginning = startFromBeginning,
                press = press, viewer = viewer
            )
        } catch (ce: CancellationException) {
            GPStartup.finishPress(press, "cancelled")
            throw ce
        } catch (e: Exception) {
            GPStartup.finishPress(press, "failed", "err" to e.javaClass.simpleName)
            if (viewer?.isCurrent() == false) return@launch
            val msg = errorText(e, R.string.home_error_resolve)
            _detailState.update {
                it.copy(
                    isResolvingStream = false,
                    resolvingStatus = null,
                    uncachedOrderAvailable = it.rankedStreams.any { r -> r.stream.infoHash.isNotBlank() },
                    errorMessage = msg
                )
            }
            val toastDuration = if (
                (e is RealDebridException && e.isSingleIpError) ||
                (e is DebridException && e.isSingleIpViolation)
            ) 7_500L else 3_200L
            showToast(msg, toastDuration)
            onFailure?.invoke()
        } finally {
            clearResolving(job)
        }
    }
    resolveJob?.start()
}

fun HubViewModel.playManualStream(
    meta: MediaItemMeta,
    rankedStream: RankedStream,
    season: Int? = null,
    episode: Int? = null,
    episodeTitle: String? = null
) {
    if (!keyStore.getCredentials().hasAnyDebridAuth) {
        showToast(str(R.string.home_toast_debrid_stream))
        navigateTo(HubRoute.Settings)
        return
    }
    if (refusedForViewer(meta, null, null)) return
    startSession.begin(); val viewer = viewerStamp()
    dropResolve()
    resolveJob = scope.launch {
        val job = currentCoroutineContext()[Job]
        _detailState.update {
            it.copy(isResolvingStream = true, resolvingStatus = str(R.string.home_status_unrestricting), errorMessage = null)
        }
        try {
            val allRanked = _detailState.value.streamsFor(meta, season, episode).ifEmpty { listOf(rankedStream) }
            resolveAndLaunch(
                meta = meta,
                candidates = listOf(rankedStream),
                allRankedForSwitching = allRanked,
                season = season,
                episode = episode,
                episodeTitle = episodeTitle,
                pendingSceneQuery = null,
                viewer = viewer
            )
        } catch (ce: CancellationException) {
            clearResolving(job)
            throw ce
        } catch (e: Exception) {
            if (!viewer.isCurrent()) return@launch
            val msg = errorText(e, R.string.home_error_resolve_failed)
            _detailState.update { it.copy(isResolvingStream = false, resolvingStatus = null, errorMessage = msg) }
            val toastDuration = if (
                (e is RealDebridException && e.isSingleIpError) ||
                (e is DebridException && e.isSingleIpViolation)
            ) 7_500L else 3_200L
            showToast(msg, toastDuration)
        }
    }
}

fun HubViewModel.preloadBestToHomeServer(meta: MediaItemMeta) {
    if (!viewerAllows(KidsFeature.HOME_CACHE)) return
    val creds = keyStore.getCredentials()
    val baseUrl = HomeCacheClient.normalizeServerUrl(creds.homeCacheServerUrl)
    if (baseUrl.isEmpty()) {
        showToast(str(R.string.home_toast_configure_cache))
        return
    }
    preloadJob?.cancel(); val viewer = viewerStamp()
    preloadJob = scope.launch {
        showToast(str(R.string.home_toast_preloading, meta.title))
        try {
            val resolvedMeta = ensureImdbId(meta)
            val imdbId = resolvedMeta.imdbId
                ?: throw IllegalStateException(str(R.string.home_error_no_imdb, resolvedMeta.title))

            val currentDetail = _detailState.value
            val matchingDetail = currentDetail.takeIf { it.isTitle(resolvedMeta) }
            val targetSeason = if (resolvedMeta.isTv) matchingDetail?.selectedSeason ?: 1 else null
            val targetEpisode = if (resolvedMeta.isTv) {
                matchingDetail?.selectedEpisode?.episodeNumber ?: 1
            } else null

            val reusable = currentDetail.streamsFor(resolvedMeta, targetSeason, targetEpisode)

            val ranked = if (reusable.isNotEmpty()) {
                reusable
            } else if (resolvedMeta.isTv && targetSeason != null && targetEpisode != null) {
                scraperClient.fetchAndRankEpisodeStreams(
                    imdbId = imdbId,
                    season = targetSeason,
                    episode = targetEpisode,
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
            if (ranked.isEmpty()) {
                throw IllegalStateException(str(R.string.home_error_no_preload, resolvedMeta.title))
            }

            val streamUrl = if (creds.hasAnyDebridAuth) {
                activeDebridProvider.resolveBestCachedStream(
                    rankedStreams = ranked,
                    season = targetSeason,
                    episode = targetEpisode
                ).unrestrictedLink.downloadUrl
            } else {
                ranked.firstNotNullOfOrNull { it.stream.directUrl?.takeIf { url -> url.isNotBlank() } }
                    ?: throw IllegalStateException(str(R.string.home_error_debrid_resolve))
            }

            val displayTitle = if (resolvedMeta.isTv && targetSeason != null && targetEpisode != null) {
                "${resolvedMeta.title} S${targetSeason}E${targetEpisode}"
            } else {
                resolvedMeta.title
            }

            if (!viewer.isCurrent() || !viewerAllows(KidsFeature.HOME_CACHE)) return@launch
            val result = homeCacheClient.startPreload(
                baseUrl = baseUrl,
                streamUrl = streamUrl,
                title = displayTitle,
                mediaType = resolvedMeta.mediaType, season = targetSeason, episode = targetEpisode,
                tmdbId = resolvedMeta.tmdbId
            ); if (!viewer.isCurrent()) return@launch
            result.onSuccess { job ->
                val statusLower = job.status.lowercase()
                if (statusLower in setOf("ready", "completed", "complete", "done") || job.progress >= 99.0) {
                    showToast(str(R.string.home_toast_cache_ready))
                } else {
                    showToast(str(R.string.home_toast_preloading, meta.title))
                }
            }.onFailure { err ->
                showToast(str(R.string.home_toast_preload_failed, errorText(err, R.string.home_unreachable)))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            showToastFor(viewer, str(R.string.home_toast_preload_failed, errorText(e, R.string.home_error_resolve)))
        }
    }
}

internal suspend fun HubViewModel.ensureActiveSrtFile(
    activeMovie: ActiveMovieContext?,
    session: HubPlaybackSession?
): File? {
    if (isPlaybackReplaced(session?.playbackId)) return null
    val existing = (playerSubtitlePath(session?.playbackId) ?: session?.subtitleSrtFilePath)
        ?.let { File(it) }
        ?.takeIf { it.exists() }
    if (existing != null) return existing

    val meta = session?.meta
    val title = activeMovie?.title?.takeIf { it.isNotBlank() }
        ?: meta?.title?.takeIf { it.isNotBlank() }
        ?: session?.request?.title
        ?: return null
    val tmdbId = activeMovie?.tmdbId ?: meta?.tmdbId
    val imdbId = meta?.imdbId
    val mediaType = when {
        activeMovie != null -> if (activeMovie.mediaType == MediaKind.TV) "tv" else "movie"
        meta != null -> meta.mediaType
        session?.season != null -> "tv"
        else -> "movie"
    }
    val season = activeMovie?.season ?: session?.season
    val episode = activeMovie?.episode ?: session?.episode
    // Explicit source-subtitle request: never send "off" to a provider.
    val preferredLang = providerSubtitleLang(keyStore.getPreferredSubtitleLang())

    val downloaded = runCatching {
        subtitleClient.searchAndDownloadBestSubtitle(
            imdbId = imdbId,
            tmdbId = tmdbId,
            title = title,
            mediaType = mediaType,
            season = season,
            episode = episode,
            preferredLang = preferredLang
        )
    }.getOrNull()
    // Outside the player there is no playback to store it for; a late one for a replaced session is dropped.
    return downloaded?.takeIf { it.exists() }?.takeIf {
        session == null || keepPlayerSubtitle(it.absolutePath, session.playbackId)
    }
}

internal fun HubViewModel.translateSubtitlesForActiveSessionImpl(
    targetLang: String,
    onLoaded: (uri: String, label: String, lang: String) -> Unit
) {
    if (!keyStore.getCredentials().hasOpenAiKey) {
        showToast(str(R.string.home_toast_key_translate))
        return
    }
    val session = (_currentRoute.value as? HubRoute.Player)?.session ?: return
    translateSubtitlesJob?.cancel(); val viewer = viewerStamp()
    translateSubtitlesJob = scope.launch {
        _isTranslatingSubtitles.value = true
        showToast(str(R.string.player_translating, targetLang))
        try {
            val langCode = mapLanguageNameToCode(targetLang)
            val translated = withContext(Dispatchers.IO) {
                val sourceSrt = ensureActiveSrtFile(null, session)
                    ?: throw IllegalStateException(str(R.string.home_error_no_source_subs))
                val outDir = File(appContext.cacheDir, "ai_subtitles").apply { mkdirs() }
                val outputFile = File(outDir, "${sourceSrt.nameWithoutExtension}_ai_${langCode}.srt")
                openAiClient.translateSrtFile(sourceSrt, targetLang, outputFile).getOrThrow()
            }
            if (translated.exists()) {
                if (!keepPlayerSubtitle(translated.absolutePath, session.playbackId)) return@launch
                onLoaded(Uri.fromFile(translated).toString(), "AI${listSeparator(metaLang())}$targetLang", langCode)
                showToastFor(viewer, str(R.string.home_toast_ai_subs_loaded, targetLang))
            } else {
                showToastFor(viewer, str(R.string.home_toast_translate_no_file))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (isActive && !isPlaybackReplaced(session.playbackId)) showToastFor(viewer, errorText(e, R.string.home_toast_translate_failed))
        } finally {
            if (ownsSpinner(translateSubtitlesJob, currentCoroutineContext()[Job])) _isTranslatingSubtitles.value = false
        }
    }
}

internal fun HubViewModel.findNextSrtCueForActiveSessionImpl(positionSec: Double): Pair<Double, String>? {
    val session = (_currentRoute.value as? HubRoute.Player)?.session
    val srtFile = (playerSubtitlePath(session?.playbackId) ?: session?.subtitleSrtFilePath)
        ?.let { File(it) }
        ?.takeIf { it.exists() }
        ?: return null
    return runCatching { SceneJumpResolver.findNextCueAfter(srtFile, positionSec) }.getOrNull()
}

/**
 * Searches and downloads the top-ranked `.srt` subtitle for [langCode] (e.g. `"ar"` or `"en"`)
 * using [subtitleClient]. Returns the cached local [File] cleanly with zero crash if offline or no match.
 */
internal suspend fun HubViewModel.autoFetchPreferredSubtitleImpl(
    session: HubPlaybackSession,
    langCode: String
): File? {
    val cleanLang = langCode.trim().lowercase()
    if (cleanLang.isBlank() || cleanLang == "off") return null
    val title = session.meta?.title?.takeIf { it.isNotBlank() } ?: session.request.title
    val imdbId = session.meta?.imdbId?.takeIf { it.isNotBlank() }
    val tmdbId = session.meta?.tmdbId?.takeIf { it > 0 }
    if (imdbId == null && tmdbId == null && title.isBlank()) return null

    val file = withContext(Dispatchers.IO) {
        runCatching {
            subtitleClient.searchAndDownloadBestSubtitle(
                imdbId = imdbId,
                tmdbId = tmdbId,
                title = title.takeIf { it.isNotBlank() },
                mediaType = session.meta?.mediaType ?: if (session.season != null) "tv" else "movie",
                season = session.season,
                episode = session.episode,
                language = cleanLang,
                preferredLang = cleanLang
            )
        }.getOrNull()
    }
    if (file != null && file.exists() && file.length() > 0L) {
        if (!keepPlayerSubtitle(file.absolutePath, session.playbackId)) return null
        FlightRecorder.subtitle("auto_fetch_ok", "lang=$cleanLang bytes=${file.length()} title=${title.take(36)}")
        return file
    }
    FlightRecorder.subtitle("auto_fetch_miss", "lang=$cleanLang title=${title.take(36)}", FlightRecorder.Level.WARN)
    return null
}

internal fun HubViewModel.autoRescueMissingSubtitlesImpl(
    preferredLang: String,
    onLoaded: (uri: String, label: String, lang: String?) -> Unit
) {
    val cleanLang = preferredLang.trim().lowercase()
    if (cleanLang.isBlank() || cleanLang == "off") return
    val session = (_currentRoute.value as? HubRoute.Player)?.session ?: return
    val title = session.meta?.title?.takeIf { it.isNotBlank() } ?: session.request.title
    if (title.isBlank()) return
    autoRescueSubJob?.cancel(); val viewer = viewerStamp()
    autoRescueSubJob = scope.launch {
        val file = withContext(Dispatchers.IO) {
            runCatching {
                subtitleClient.searchAndDownloadBestSubtitle(
                    imdbId = session.meta?.imdbId,
                    tmdbId = session.meta?.tmdbId,
                    title = title,
                    mediaType = session.meta?.mediaType ?: if (session.season != null) "tv" else "movie",
                    season = session.season,
                    episode = session.episode,
                    preferredLang = preferredLang
                )
            }.getOrNull()
        }
        if (file != null && file.exists()) {
            if (!keepPlayerSubtitle(file.absolutePath, session.playbackId)) return@launch
            FlightRecorder.subtitle("auto_rescue_ok", "lang=$cleanLang bytes=${file.length()} title=${title.take(36)}")
            onLoaded(Uri.fromFile(file).toString(), str(R.string.player_track_auto, spokenOrCode(preferredLang)), preferredLang)
            showToastFor(viewer, str(R.string.player_toast_subs_auto_loaded, spokenOrCode(preferredLang)))
        } else {
            FlightRecorder.subtitle("auto_rescue_miss", "lang=$cleanLang title=${title.take(36)}", FlightRecorder.Level.WARN)
        }
    }
}

private fun HubViewModel.spokenOrCode(code: String): String =
    com.glassplayer.tv.languageDisplayName(code, appContext.resources.configuration.locales[0]).ifBlank { code.uppercase() }
private fun HubViewModel.fetchExternalSkipSegmentsAsync(imdbId: String?, season: Int?, episode: Int?) {
    introDbJob?.cancel()
    _externalSkipSegments.value = emptyList()
    if (imdbId.isNullOrBlank() || season == null || episode == null) return
    introDbJob = scope.launch { // stores on Main, so a cancelled fetch cannot write after the handoff
        val intro = withContext(Dispatchers.IO) { runCatching { introDbClient.getIntroSegment(imdbId, season, episode) }.getOrNull() }
        if (intro != null && isActive) {
            _externalSkipSegments.value = listOf(
                SkippableSegment(
                    chapterIndex = -1,
                    title = "Intro",
                    kind = SkipSegmentKind.INTRO,
                    startMs = intro.startMs,
                    endMs = intro.endMs
                )
            )
        }
    }
}

fun HubViewModel.searchOnlineSubtitlesForActiveSession(languageOverride: String? = null) {
    val session = (_currentRoute.value as? HubRoute.Player)?.session ?: return
    onlineSubtitlesJob?.cancel(); val viewer = viewerStamp()
    onlineSubtitlesJob = scope.launch {
        _isSearchingOnlineSubtitles.value = true
        try {
            val (displayLang, isAllLanguages, candidates) = withContext(offMain.io) {
                val requested = (languageOverride ?: keyStore.getPreferredSubtitleLang()).trim().lowercase()
                    .let { if (it == SUBTITLE_PREF_OFF) providerSubtitleLang(it) else it }
                val allLangs = requested.isBlank() || requested == "all"
                val queryLang = if (allLangs) "en,ar,es,fr,de,tr,pt,it" else requested
                val labelLang = if (allLangs) "ALL" else requested
                val title = session.meta?.title?.takeIf { it.isNotBlank() } ?: session.request.title
                val found = subtitleClient.searchSubtitlesList(
                    imdbId = session.meta?.imdbId,
                    title = title,
                    year = session.meta?.year,
                    season = session.season,
                    episode = session.episode,
                    language = queryLang,
                    limit = if (allLangs) 15 else 10,
                    streamUrl = session.request.url
                )
                Triple(labelLang, allLangs, found)
            }
            if (!viewer.isCurrent()) return@launch
            if (!keepOnlineSubtitles(session.playbackId, candidates)) return@launch
            _onlineSubtitles.value = candidates.map { c ->
                OnlineSubtitleOption(
                    id = c.id,
                    label = c.releaseName.ifBlank { "${spokenOrCode(c.language)} (${c.source})" },
                    language = c.language.ifBlank { if (isAllLanguages) "" else displayLang },
                    source = c.source,
                    isHearingImpaired = c.isHearingImpaired
                )
            }
            if (candidates.isEmpty()) {
                val toastMsg = if (isAllLanguages) {
                    str(R.string.home_toast_no_online_subs)
                } else {
                    str(R.string.player_no_online_subs, spokenOrCode(displayLang))
                }
                showToast(toastMsg)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (isActive && !isPlaybackReplaced(session.playbackId)) showToastFor(viewer, errorText(e, R.string.home_toast_sub_search_failed))
        } finally {
            if (ownsSpinner(onlineSubtitlesJob, currentCoroutineContext()[Job])) _isSearchingOnlineSubtitles.value = false
        }
    }
}

internal fun HubViewModel.downloadOnlineSubtitleImpl(
    option: OnlineSubtitleOption,
    onLoaded: (uri: String, label: String, lang: String?) -> Unit
) {
    val session = (_currentRoute.value as? HubRoute.Player)?.session
    val candidate = onlineSubtitleCandidates.valueFor(session?.playbackId)
        ?.firstOrNull { it.id == option.id && it.source == option.source }
    if (candidate == null) {
        showToast(str(R.string.home_toast_sub_expired))
        return
    }
    val viewer = viewerStamp()
    scope.launch {
        showToast(str(R.string.home_toast_sub_downloading, spokenOrCode(option.language)))
        val file = withContext(Dispatchers.IO) {
            val cacheKey = subtitleCacheKey(
                imdbId = session?.meta?.imdbId,
                tmdbId = session?.meta?.tmdbId,
                title = session?.meta?.title?.takeIf { it.isNotBlank() } ?: session?.request?.title,
                mediaType = session?.meta?.mediaType ?: if (session?.season != null) "tv" else "movie",
                season = session?.season,
                episode = session?.episode,
                fallbackUrl = session?.request?.url
            )
            runCatching {
                subtitleClient.downloadCandidate(candidate, cacheKey, session?.season, session?.episode)
            }.getOrNull()
        }
        if (file != null && file.exists()) {
            if (!keepPlayerSubtitle(file.absolutePath, session?.playbackId)) return@launch
            onLoaded(Uri.fromFile(file).toString(), option.label, option.language)
            showToastFor(viewer, str(R.string.home_toast_sub_loaded, spokenOrCode(option.language)))
        } else if (!isPlaybackReplaced(session?.playbackId)) {
            showToastFor(viewer, str(R.string.home_toast_sub_download_failed))
        }
    }
}

/**
 * Resolves an alternative [ScraperStream] to a direct playable HTTP(S) URL for dual-stream
 * external audio merge without mutating active playback state or disrupting video playback.
 */
internal suspend fun HubViewModel.resolveExternalAudioUrlImpl(stream: ScraperStream): String? {
    val direct = stream.directUrl?.trim()
    if (!direct.isNullOrBlank()) return direct
    if (stream.infoHash.isBlank()) return null
    if (!keyStore.getCredentials().hasAnyDebridAuth) return null

    val playerSession = (_currentRoute.value as? HubRoute.Player)?.session
    val detail = _detailState.value
    val season = playerSession?.season
        ?: detail.selectedSeason.takeIf { detail.meta?.isTv == true }
    val episode = playerSession?.episode
        ?: detail.selectedEpisode?.episodeNumber?.takeIf { detail.meta?.isTv == true }

    return try {
        val resolved = activeDebridProvider.resolveBestCachedStream(
            rankedStreams = listOf(RankedStream(stream = stream, score = 0)),
            maxAttempts = 1,
            season = season,
            episode = episode,
            onProgress = null
        )
        resolved.unrestrictedLink.downloadUrl.takeIf { it.isNotBlank() }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        null
    }
}

fun HubViewModel.switchPlaybackSource(
    source: SwitchableSource,
    currentPositionMs: Long,
    statusToastOverride: String? = null
) {
    val currentSession = (_currentRoute.value as? HubRoute.Player)?.session ?: return
    val targetRanked = SwitchableMapping.rankedForSwitch(currentSession.rankedCandidates, source)
    if (targetRanked == null) {
        showToast(str(R.string.home_toast_source_gone))
        return
    }
    val deadline = ResolveDeadline()
    dropResolve()
    resolveJob = scope.launch {
        showToast(
            statusToastOverride ?: str(R.string.home_toast_switching, source.qualityBadge, kidsSourceName(activeProfile.value.isKids, source.label.take(28), str(R.string.home_neutral_version))),
            if (statusToastOverride != null) 4_000L else 3_200L
        )
        try {
            val localDirectUrl = targetRanked.stream.directUrl?.takeIf {
                targetRanked.stream.source == LOCAL_CACHE_SOURCE_LABEL && it.isNotBlank()
            }
            val resolved = if (localDirectUrl != null) {
                ResolvedStreamResult(
                    rankedStream = targetRanked,
                    unrestrictedLink = RdUnrestrictedLink(
                        id = targetRanked.stream.infoHash,
                        filename = currentSession.request.title,
                        downloadUrl = localDirectUrl
                    )
                )
            } else {
                deadline.run {
                    activeDebridProvider.resolveBestCachedStream(
                        rankedStreams = listOf(targetRanked),
                        season = currentSession.season,
                        episode = currentSession.episode
                    )
                }
            }
            if (refusesContinuation(currentSession.meta, currentSession)) return@launch
            // Read live playback state AFTER stream resolution completes so position/speed/subDelay never jump backward
            val liveHandoff = engineHandoffProvider?.invoke()
            val livePositionMs = if (statusToastOverride != null) {
                currentSession.startPosMs.coerceAtLeast(0L)
            } else {
                (liveHandoff?.positionMs ?: currentPositionMs).coerceAtLeast(0L)
            }
            val updatedSession = currentSession.copy(
                request = currentSession.request.copy(
                    url = resolved.unrestrictedLink.downloadUrl,
                    mimeType = resolved.unrestrictedLink.mimeType,
                    hdrTag = resolved.contentHdrTag()
                ),
                startPosMs = livePositionMs,
                resumeFraction = com.glassplayer.tv.resumeFractionForReplacement(currentSession.resumeFraction, livePositionMs),
                activeSourceId = source.id,
                rankedCandidates = SwitchableMapping.withCandidate(currentSession.rankedCandidates, targetRanked),
                resolvedProvider = resolved.providerName,
                initialPlaybackSpeed = liveHandoff?.playbackSpeed ?: currentSession.initialPlaybackSpeed,
                initialSubDelaySec = liveHandoff?.subDelaySec ?: currentSession.initialSubDelaySec,
                initialFrameRateOverride = liveHandoff?.frameRateOverride ?: currentSession.initialFrameRateOverride
            )
            navigateTo(HubRoute.Player(updatedSession))
            showToast(str(R.string.home_toast_switched_source, source.qualityBadge))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            playerActions.cancelSwitch()
            showToast(errorText(e, R.string.home_toast_switch_failed))
        }
    }
}

/**
 * Automatically skips ElfHosted / debrid-proxy short placeholder clips (e.g. 10-second
 * "Not ready yet / caching" videos returned for a full-length movie or episode) by advancing
 * through untried ranked sources (preferring instant/cached sources and skipping uncached proxies
 * first) within the [MAX_PLACEHOLDER_AUTO_SKIPS] cap per playback launch so a resolution failure
 * on one candidate never leaves the player stuck on the ended 10s clip.
 */
internal fun HubViewModel.onSuspectedPlaceholderClipImpl(streamUrl: String, durationSec: Double) {
    val currentSession = (_currentRoute.value as? HubRoute.Player)?.session ?: return
    if (streamUrl.isNotBlank() && currentSession.request.url != streamUrl) return
    if (refusesContinuation(currentSession.meta, currentSession)) return
    GPStartup.mark("placeholder_detect", "durSec" to "%.0f".format(durationSec))
    if (placeholderSkipStartNs == 0L) placeholderSkipStartNs = System.nanoTime()
    val skipStartNs = placeholderSkipStartNs
    fun skipElapsedMs(): Long = ((System.nanoTime() - skipStartNs) / 1_000_000L).coerceAtLeast(0L)
    if (placeholderAutoSkipCount >= MAX_PLACEHOLDER_AUTO_SKIPS) {
        askViewerToChooseVersion()
        return
    }

    currentSession.activeSourceId?.let { triedPlaceholderSourceIds.add(it) }

    val untriedOrdered = currentSession.rankedCandidates
        .filter { candidate ->
            val id = rankedSourceId(candidate)
            id !in triedPlaceholderSourceIds && id != currentSession.activeSourceId
        }
        .sortedBy { candidate ->
            when {
                isLikelyCachedOrDirect(candidate) && !StreamRanker.isExplicitlyUncachedProxy(candidate.stream) -> 0
                !StreamRanker.isExplicitlyUncachedProxy(candidate.stream) -> 1
                else -> 2
            }
        }
    if (decidePlaceholderSkip(placeholderAutoSkipCount, skipElapsedMs(), untriedOrdered.size) == SkipDecision.ASK_VIEWER) {
        askViewerToChooseVersion()
        return
    }

    val remainingBudget = (MAX_PLACEHOLDER_AUTO_SKIPS - placeholderAutoSkipCount).coerceAtLeast(0)
    if (remainingBudget == 0) return

    val candidatesToTry = untriedOrdered.take(remainingBudget)
    val tvSupportsDv = effectiveDolbyVisionSupport()

    dropResolve()
    resolveJob = scope.launch {
        FlightRecorder.stream(
            "placeholder_skip",
            "title=${currentSession.request.title.take(36)} durSec=${"%.1f".format(durationSec)} attempt=${placeholderAutoSkipCount + 1}/${MAX_PLACEHOLDER_AUTO_SKIPS}",
            FlightRecorder.Level.WARN
        )
        showToast(str(R.string.home_toast_still_caching), 4_000L)
        var lastError: Exception? = null
        for (candidate in candidatesToTry) {
            if (decidePlaceholderSkip(placeholderAutoSkipCount, skipElapsedMs(), 1) == SkipDecision.ASK_VIEWER) break
            val candidateId = rankedSourceId(candidate)
            val candidateSwitchable = currentSession.availableSources.firstOrNull { it.id == candidateId }
                ?: candidate.toSwitchableSource(tvSupportsDv)

            placeholderAutoSkipCount += 1
            triedPlaceholderSourceIds.add(candidateId)

            try {
                val localDirectUrl = candidate.stream.directUrl?.takeIf {
                    candidate.stream.source == LOCAL_CACHE_SOURCE_LABEL && it.isNotBlank()
                }
                val skipStartedMs = skipElapsedMs()
                // Whatever is left of the 15 s skip budget bounds this one attempt
                val resolved = resolveWithDeadline(remainingSkipMs(skipStartedMs).coerceAtLeast(1L)) {
                    if (localDirectUrl != null) {
                        ResolvedStreamResult(
                            rankedStream = candidate,
                            unrestrictedLink = RdUnrestrictedLink(
                                id = candidate.stream.infoHash,
                                filename = currentSession.request.title,
                                downloadUrl = localDirectUrl
                            )
                        )
                    } else {
                        activeDebridProvider.resolveBestCachedStream(
                            rankedStreams = listOf(candidate),
                            season = currentSession.season,
                            episode = currentSession.episode
                        )
                    }
                }
                GPStartup.mark("skip_try", "n" to placeholderAutoSkipCount, "outcome" to "ok", "ms" to (skipElapsedMs() - skipStartedMs))
                if (_currentRoute.value !is HubRoute.Player) return@launch
                if (refusesContinuation(currentSession.meta, currentSession)) return@launch
                val liveHandoff = engineHandoffProvider?.invoke()
                val updatedSession = currentSession.copy(
                    request = currentSession.request.copy(
                        url = resolved.unrestrictedLink.downloadUrl,
                        mimeType = resolved.unrestrictedLink.mimeType,
                        hdrTag = resolved.contentHdrTag()
                    ),
                    startPosMs = currentSession.startPosMs.coerceAtLeast(0L),
                    activeSourceId = candidateId,
                    resolvedProvider = resolved.providerName,
                    initialPlaybackSpeed = liveHandoff?.playbackSpeed ?: currentSession.initialPlaybackSpeed,
                    initialSubDelaySec = liveHandoff?.subDelaySec ?: currentSession.initialSubDelaySec,
                    initialFrameRateOverride = liveHandoff?.frameRateOverride ?: currentSession.initialFrameRateOverride
                )
                navigateTo(HubRoute.Player(updatedSession))
                showToast(str(R.string.home_toast_switched_source, candidateSwitchable.qualityBadge))
                return@launch
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastError = e
                GPStartup.mark("skip_try", "n" to placeholderAutoSkipCount, "outcome" to "fail")
            }
        }
        FlightRecorder.stream(
            "placeholder_skip_exhausted",
            "title=${currentSession.request.title.take(36)} skips=$placeholderAutoSkipCount elapsedMs=${skipElapsedMs()} err=${lastError?.javaClass?.simpleName}",
            FlightRecorder.Level.WARN
        )
        askViewerToChooseVersion()
    }
}

/** The auto-skip is spent (cap, deadline or nothing left to try): hand the choice to the viewer. */
private fun HubViewModel.askViewerToChooseVersion() {
    GPStartup.mark("placeholder_choice", "skips" to placeholderAutoSkipCount)
    showToast(str(R.string.home_toast_no_ready_version), 8_000L)
}

/**
 * The player lost the stream to a network error: forget the cached link and re-resolve once,
 * preferring a different provider, then resume where playback stopped. With nothing else to switch
 * to, the same URL gets one more try.
 */
internal fun HubViewModel.onPlaybackNetworkErrorImpl(
    playbackId: Long, // of the playback the failing player was bound to
    streamUrl: String,
    errorCode: Int,
    positionMs: Long
) {
    // The session still on screen for the playback that failed, if it has not been replaced
    fun failedPlayback(): HubPlaybackSession? =
        failedPlaybackFor((_currentRoute.value as? HubRoute.Player)?.session, playbackId, streamUrl)

    val currentSession = failedPlayback() ?: return
    val plan = planNetworkRetry(
        errorCode = errorCode,
        alreadyRetried = playbackGeneration.retryUsed,
        failedProvider = currentSession.resolvedProvider,
        configuredProviders = multiDebridRouter.activeProviderNames()
    ) ?: return
    // The active source goes first so a healthy provider serves the same version
    val candidates = currentSession.rankedCandidates
        .sortedByDescending { rankedSourceId(it) == currentSession.activeSourceId }

    activeDebridProvider.invalidateResolvedLink(streamUrl)
    networkRecovery.schedule(
        scope = scope,
        viewerAction = resolveJob,
        stillFailing = { failedPlayback() != null }
    ) {
        FlightRecorder.stream("network_retry", "code=$errorCode skip=${plan.skipProvider}", FlightRecorder.Level.WARN)
        showToast(str(R.string.home_toast_reconnecting), 4_000L)
        reconnect(
            playback = playbackGeneration,
            live = ::failedPlayback,
            replay = { live, resolved: ResolvedStreamResult? ->
                val retryStartMs = positionMs.takeIf { it > 0L } ?: live.startPosMs
                val retried = live.copy(
                    request = live.request.copy(retryAttempt = live.request.retryAttempt + 1),
                    startPosMs = retryStartMs,
                    resumeFraction = com.glassplayer.tv.resumeFractionForReplacement(live.resumeFraction, retryStartMs),
                    initialFrameRateOverride = engineHandoffProvider?.invoke()?.frameRateOverride ?: live.initialFrameRateOverride
                )
                val next = if (resolved == null) {
                    retried
                } else {
                    retried.copy(
                        request = retried.request.copy(
                            url = resolved.unrestrictedLink.downloadUrl,
                            mimeType = resolved.unrestrictedLink.mimeType,
                            hdrTag = resolved.contentHdrTag()
                        ),
                        activeSourceId = rankedSourceId(resolved.rankedStream),
                        resolvedProvider = resolved.providerName
                    )
                }
                navigateTo(HubRoute.Player(next))
            }
        ) {
            val provider = if (activeDebridProvider === multiDebridRouter) {
                multiDebridRouter.excluding(plan.skipProvider)
            } else {
                activeDebridProvider
            }
            resolveWithDeadline {
                resolveReplacement(candidates, failedUrl = streamUrl) { remaining ->
                    provider.resolveBestCachedStream(
                        rankedStreams = remaining,
                        maxAttempts = INTERACTIVE_MAX_ATTEMPTS,
                        season = currentSession.season,
                        episode = currentSession.episode
                    )
                }
            }
        }
    }
}

internal fun HubViewModel.resumeContinueWatchingImpl(entry: WatchProgressEntry) {
    val meta = MediaItemMeta(
        tmdbId = entry.tmdbId,
        imdbId = entry.imdbId,
        mediaType = entry.mediaType,
        title = entry.title,
        posterPath = entry.posterPath,
        backdropPath = entry.backdropPath
    )
    val press = GPStartup.begin("cw", entry.title, entry.positionMs)
    smartPlay(
        meta = meta,
        season = entry.season,
        episode = entry.episode,
        episodeTitle = entry.episodeTitle,
        preferLastGood = true,
        pressId = press
    )
}

private fun nextEpisodePrefetchKey(meta: MediaItemMeta, next: TvEpisodeMeta): String =
    "${meta.tmdbId}:s${next.seasonNumber}e${next.episodeNumber}"

internal fun HubViewModel.clearNextEpisodePrefetchCaches() {
    prefetchedNextStreamJobs.values.forEach { it.cancel() }
    prefetchedNextStreamJobs.clear()
    prefetchedNextResolved.values.forEach { it.cancel() }
    prefetchedNextResolved.clear()
    prefetchedNextStreams.clear()
}

/**
 * 2-Stage Next-Episode Prefetch — Stage 1 (Read-Only):
 * At >= 88% playback of a >60s episode with a known [HubPlaybackSession.nextEpisode],
 * scrapes & ranks streams (and warms subtitles) once per episode key with ZERO Real-Debrid writes.
 */
fun HubViewModel.onPlaybackProgressTick(session: HubPlaybackSession, posMs: Long, durMs: Long) {
    if (!isViewerPlayback(session)) return
    maybeSaveLastGood(session, posMs, durMs)
    val meta = session.meta ?: return
    val next = session.nextEpisode ?: return
    // Start read-only Stage 1 at 78% so streams are already scraped before the 82% credits-chapter Up Next trigger
    if (durMs <= 60_000L || posMs < (durMs * 0.78).toLong()) return
    // Sources and subtitles are fetched for a title: only while this viewer may continue with it (as stage 2 asks).
    if (!mayContinue(session) || !admitsTitle(meta)) return
    val key = nextEpisodePrefetchKey(meta, next)
    if (prefetchedNextStreams.containsKey(key) || prefetchedNextStreamJobs[key]?.isActive == true) return
    // Store empty sentinel immediately so failed/empty scrapes never retry on every progress tick
    prefetchedNextStreams.putIfAbsent(key, emptyList())

    prefetchedNextStreamJobs[key] = scope.launch(Dispatchers.IO) {
        val self = coroutineContext.job
        try {
            val resolvedMeta = ensureImdbId(meta)
            val imdbId = resolvedMeta.imdbId ?: return@launch
            val creds = keyStore.getCredentials()
            val ranked = runCatching {
                scraperClient.fetchAndRankEpisodeStreams(
                    imdbId = imdbId,
                    season = next.seasonNumber,
                    episode = next.episodeNumber,
                    tvSupportsDolbyVision = effectiveDolbyVisionSupport(creds),
                    tvSupportsHdr10Plus = effectiveHdr10PlusSupport(creds),
                    hideCamStreams = creds.hideCamStreams,
                    preferredAudioLang = creds.preferredAudioLang
                )
            }.getOrDefault(emptyList())
            val wanted = keepPrefetched(session, key) {
                if (ranked.isNotEmpty()) prefetchedNextStreams[key] = sameReleaseFirst(ranked, meta)
            }
            if (!wanted) return@launch

            val preferredSubLang = subtitleFetchLangOrNull(resolvedMeta.mediaType, resolvedMeta.tmdbId)
            if (preferredSubLang != null) {
                val subKey = warmSubKey(resolvedMeta, next.seasonNumber, next.episodeNumber, preferredSubLang)
                val existingSub = warmedSubtitleCache[subKey]
                val nowMs = System.currentTimeMillis()
                if (existingSub == null || nowMs - existingSub.first >= WARMED_SUBTITLE_TTL_MS || !existingSub.second.exists()) {
                    val subFile = runCatching {
                        subtitleClient.searchAndDownloadBestSubtitle(
                            imdbId = imdbId,
                            tmdbId = resolvedMeta.tmdbId,
                            title = resolvedMeta.title,
                            mediaType = resolvedMeta.mediaType,
                            season = next.seasonNumber,
                            episode = next.episodeNumber,
                            preferredLang = preferredSubLang
                        )
                    }.getOrNull()
                    if (subFile != null && subFile.exists()) {
                        keepPrefetched(session, key) { warmedSubtitleCache[subKey] = System.currentTimeMillis() to subFile }
                    }
                }
            }
        } finally {
            prefetchedNextStreamJobs.remove(key, self) // never the job a later tick put there
        }
    }
}

/**
 * 2-Stage Next-Episode Prefetch — Stage 2 (Up Next card visible):
 * If Stage 1 already ranked streams for [HubPlaybackSession.nextEpisode] and no resolve is
 * in flight yet, pre-resolves the top cached stream (`maxAttempts = 2`) into [prefetchedNextResolved].
 */
fun HubViewModel.warmUpNextEpisodeStream(session: HubPlaybackSession) {
    if (!mayContinue(session) || !admitsTitle(session.meta)) return
    val meta = session.meta ?: return
    val next = session.nextEpisode ?: return
    val key = nextEpisodePrefetchKey(meta, next)
    val existing = prefetchedNextResolved[key]
    if (existing != null && !existing.isCancelled) return
    val ranked = prefetchedNextStreams[key]
    if (ranked.isNullOrEmpty()) return
    if (!keyStore.getCredentials().hasAnyDebridAuth) return

    prefetchedNextResolved[key] = scope.async(Dispatchers.IO) {
        runCatching {
            activeDebridProvider.resolveBestCachedStream(
                rankedStreams = ranked.take(2),
                maxAttempts = 2,
                season = next.seasonNumber,
                episode = next.episodeNumber
            )
        }.getOrNull()
    }
}

/** Holds the leaving episode's progress until the next episode resolves (see [commitStagedNextProgress]). */
internal fun HubViewModel.stageNextProgress(
    session: HubPlaybackSession,
    positionMs: Long,
    durationMs: Long,
    markComplete: Boolean
) {
    if (!isViewerPlayback(session)) return
    val meta = session.meta
    val next = session.nextEpisode
    stagedNextProgress = if (meta == null || next == null || durationMs <= 0L) null else
        com.glassplayer.tv.StagedNextProgress(
            tmdbId = meta.tmdbId,
            season = session.season,
            episode = session.episode,
            nextSeason = next.seasonNumber,
            nextEpisode = next.episodeNumber,
            positionMs = positionMs,
            durationMs = durationMs,
            markComplete = markComplete,
            stagedAtMs = System.currentTimeMillis()
        )
}

/** Called when a replacement player session is launched; saves the staged progress only for the staged next episode. */
internal fun HubViewModel.commitStagedNextProgress(previous: HubPlaybackSession?, target: HubPlaybackSession) {
    val staged = stagedNextProgress ?: return
    val ok = previous != null &&
        previous.meta?.tmdbId == staged.tmdbId &&
        previous.season == staged.season &&
        previous.episode == staged.episode &&
        com.glassplayer.tv.shouldCommitStagedNext(
            staged, target.meta?.tmdbId, target.season, target.episode, System.currentTimeMillis()
        )
    if (ok) {
        stagedNextProgress = null
        recordPlaybackProgress(previous!!, staged.positionMs, staged.durationMs, staged.markComplete, staged.stagedAtMs, playbackWatchClock.watchedMs())
    }
}

fun HubViewModel.playNextEpisode(currentSession: HubPlaybackSession, exitOnFailure: Boolean = false) {
    val meta = currentSession.meta ?: return
    val next = currentSession.nextEpisode ?: return
    if (refusesContinuation(meta, currentSession)) { if (exitOnFailure && mayContinue(currentSession)) navigateBack(); return }
    // Newer than any voice request still being looked up, so that one must not start over it
    cancelPendingVoiceLookups()
    val key = nextEpisodePrefetchKey(meta, next)
    val preResolvedDeferred = prefetchedNextResolved.remove(key)
    val preScraped = prefetchedNextStreams.remove(key)

    if (preResolvedDeferred != null || !preScraped.isNullOrEmpty()) {
        val creds = keyStore.getCredentials()
        if (!creds.hasAnyDebridAuth) {
            showToast(str(R.string.home_toast_debrid_stream))
            navigateTo(HubRoute.Settings)
            return
        }
        // One budget from the button press: waiting on the prefetch counts against it
        val deadline = ResolveDeadline()
        startSession.begin()
        dropResolve()
        resolveJob = scope.launch {
            try {
                val resolvedMeta = deadline.bound { ensureImdbId(meta) }
                val preResolved = preResolvedDeferred?.let { deadline.reuse(it) }
                val ranked = when {
                    !preScraped.isNullOrEmpty() -> sameReleaseFirst(preScraped, meta)
                    preResolved != null -> listOf(preResolved.rankedStream)
                    else -> emptyList()
                }
                if (preResolved != null) {
                    resolveAndLaunch(
                        meta = resolvedMeta,
                        candidates = ranked,
                        allRankedForSwitching = ranked,
                        season = next.seasonNumber,
                        episode = next.episodeNumber,
                        episodeTitle = next.title,
                        pendingSceneQuery = null,
                        preResolvedStream = preResolved,
                        deadline = deadline
                    )
                    return@launch
                }
                if (ranked.isNotEmpty()) {
                    // The rating can run out while resolving; resolveAndLaunch then refuses, and this must not name it
                    if (admitsTitle(meta)) showToast(str(R.string.home_toast_next_episode, next.seasonNumber, next.episodeNumber))
                    resolveAndLaunch(
                        meta = resolvedMeta,
                        candidates = ranked,
                        allRankedForSwitching = ranked,
                        season = next.seasonNumber,
                        episode = next.episodeNumber,
                        episodeTitle = next.title,
                        pendingSceneQuery = null,
                        deadline = deadline
                    )
                    return@launch
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                stagedNextProgress = null // resolution failed: stored progress stays untouched
                val msg = errorText(e, R.string.home_error_next_episode)
                val toastDuration = if (
                    (e is RealDebridException && e.isSingleIpError) ||
                    (e is DebridException && e.isSingleIpViolation)
                ) 7_500L else 3_200L
                showToast(msg, toastDuration)
                if (exitOnFailure) navigateBack()
                return@launch
            }
            // Fallback to full smartPlay if prefetched data was empty/expired
            smartPlay(
                meta = meta,
                season = next.seasonNumber,
                episode = next.episodeNumber,
                episodeTitle = next.title,
                continuation = true,
                forceInstant = true,
                onFailure = { stagedNextProgress = null; if (exitOnFailure) navigateBack() },
                deadline = deadline
            )
        }
        return
    }

    smartPlay(
        meta = meta,
        season = next.seasonNumber,
        episode = next.episodeNumber,
        episodeTitle = next.title,
        continuation = true,
        forceInstant = true,
        onFailure = { stagedNextProgress = null; if (exitOnFailure) navigateBack() },
        deadline = ResolveDeadline()
    )
}

private suspend fun HubViewModel.ensureImdbId(meta: MediaItemMeta): MediaItemMeta {
    if (!meta.imdbId.isNullOrBlank()) return meta
    val imdbId = tmdbClient.getImdbId(meta.mediaType, meta.tmdbId)
    return if (!imdbId.isNullOrBlank()) meta.copy(imdbId = imdbId) else meta
}

private suspend fun HubViewModel.computeNextEpisode(
    meta: MediaItemMeta,
    season: Int,
    episode: Int
): TvEpisodeMeta? {
    val detail = _detailState.value
    val cachedEps = detail.seasonEpisodes.takeIf {
        it.isNotEmpty() && detail.isTitle(meta) && detail.selectedSeason == season
    }
    val eps = cachedEps
        ?: runCatching { tmdbClient.seasonEpisodes(meta.tmdbId, season) }.getOrDefault(emptyList())
    val sameSeasonNext = eps.firstOrNull { it.episodeNumber == episode + 1 }
    if (sameSeasonNext != null) return sameSeasonNext

    // Cross-season advance: check if season + 1 exists via TmdbDetail.seasons
    val seasons = detail.details?.takeIf { detail.isTitle(meta) }?.seasons
        ?: runCatching { tmdbClient.tvDetails(meta.tmdbId, keyStore.getWatchRegion()).seasons }
            .getOrDefault(emptyList())
    val nextSeasonSummary = seasons
        .filter { it.seasonNumber > season && it.episodeCount > 0 }
        .minByOrNull { it.seasonNumber }
        ?: return null
    val nextSeasonEps = runCatching {
        tmdbClient.seasonEpisodes(meta.tmdbId, nextSeasonSummary.seasonNumber)
    }.getOrDefault(emptyList())
    return nextSeasonEps.firstOrNull { it.episodeNumber == 1 } ?: nextSeasonEps.firstOrNull()
}

/** Same-release continuity (TV only): float last episode's release to the front; no match = unchanged. */
internal fun HubViewModel.sameReleaseFirst(ranked: List<RankedStream>, meta: MediaItemMeta): List<RankedStream> {
    if (!meta.isTv) return ranked
    val hint = ReleaseContinuity.find(ReleaseContinuity.decode(playerPrefs.releaseHints), meta.tmdbId)
    return ReleaseContinuity.preferSameRelease(ranked, hint, meta.tmdbId)
}

private fun HubViewModel.rememberRelease(meta: MediaItemMeta, stream: ScraperStream) {
    if (!meta.isTv) return
    val hint = ReleaseContinuity.hintFrom(meta.tmdbId, stream) ?: return
    playerPrefs.releaseHints = ReleaseContinuity.encode(
        ReleaseContinuity.upsert(ReleaseContinuity.decode(playerPrefs.releaseHints), hint)
    )
}

internal suspend fun HubViewModel.resolveAndLaunch(
    meta: MediaItemMeta,
    candidates: List<RankedStream>,
    allRankedForSwitching: List<RankedStream>,
    season: Int?,
    episode: Int?,
    episodeTitle: String?,
    pendingSceneQuery: String?,
    preResolvedStream: ResolvedStreamResult? = null,
    deadline: ResolveDeadline? = null, // already running when the request had earlier steps
    startFromBeginning: Boolean = false,
    press: Int? = null,
    viewer: ViewerStamp? = null // null: the launch belongs to the playback
) {
    val startToken = startSession.current(); val asker = viewer ?: viewerStamp()
    val origin = liveSession()
    if (refusedForViewer(meta, origin, press)) return
    playFocusDwellJob?.cancel()
    playFocusDwellJob = null

    val mediaKey = warmMediaKey(meta, season, episode)
    // Read the subtitle preference once; off / auto-download disabled => no cache hit, no fetch.
    val subFetchLang = subtitleFetchLangOrNull(meta.mediaType, meta.tmdbId)
    val subCacheKey = subFetchLang?.let { warmSubKey(meta, season, episode, it) }
    val cachedSub = subCacheKey?.let { warmedSubtitleCache[it] }
        ?.takeIf { System.currentTimeMillis() - it.first < WARMED_SUBTITLE_TTL_MS && it.second.exists() }
        ?.second

    // Launch subtitle search on viewModel scope (NOT a child of coroutineScope) so a slow
    // blocking OkHttp call never stalls player launch, Cancel, or error reporting beyond
    // SUBTITLE_WAIT_MS, nor past the resolve deadline.
    val subDeferred = if (cachedSub != null || subFetchLang == null || subCacheKey == null) {
        null
    } else {
        scope.async(Dispatchers.IO) {
            val preferredLang = subFetchLang
            runCatching {
                subtitleClient.searchAndDownloadBestSubtitle(
                    imdbId = meta.imdbId,
                    tmdbId = meta.tmdbId,
                    title = meta.title,
                    mediaType = meta.mediaType,
                    season = season,
                    episode = episode,
                    preferredLang = preferredLang
                )
            }.getOrNull()?.also { file ->
                if (file.exists()) {
                    warmedSubtitleCache[subCacheKey] = System.currentTimeMillis() to file
                }
            }
        }
    }
    val resolveStartNs = System.nanoTime()
    // One budget for the resolve and the subtitle wait that follows it
    val budget = deadline ?: if (preResolvedStream == null) ResolveDeadline() else null
    val (resolved, subFile) = try {
        val rdResult = if (preResolvedStream != null) {
            preResolvedStream
        } else {
            val topHash = streamCandidateKey(candidates.firstOrNull())
            val warmDeferred = inFlightWarmResolve
            val canReuseWarm = warmDeferred != null &&
                !warmDeferred.isCancelled &&
                warmedStreamKey == mediaKey &&
                topHash != null &&
                warmedStreamTopHash == topHash &&
                (System.currentTimeMillis() - warmedStreamStartedAtMs) < WARMED_STREAM_TTL_MS
            val reusable = if (canReuseWarm) {
                inFlightWarmResolve = null
                warmedStreamKey = null
                warmedStreamTopHash = null
                warmedStreamStartedAtMs = 0L
                warmDeferred
            } else {
                null
            }
            checkNotNull(budget).run {
                val reused = reusable?.let { warm ->
                    runCatching { warm.await() }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                }
                reused ?: try {
                    activeDebridProvider.resolveBestCachedStream(
                        rankedStreams = candidates,
                        maxAttempts = INTERACTIVE_MAX_ATTEMPTS,
                        season = season,
                        episode = episode,
                        onProgress = { status ->
                            // Comes on an IO thread, maybe after cancel. Asked inside update: a viewer change in between retries it.
                            _detailState.update { if (asker.isCurrent()) it.copy(resolvingStatus = appContext.providerProgressText(status)) else it }
                        }
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (resolveErr: Exception) {
                    tryResolveFromDebridCloudFallback(meta, season, episode)?.also {
                        FlightRecorder.stream(
                            "cloud_fallback_used",
                            "title=${meta.title.take(36)} candidates=${candidates.size}",
                            FlightRecorder.Level.WARN
                        )
                        showToast(str(R.string.home_toast_cloud_copy))
                    } ?: run {
                        FlightRecorder.error(
                            FlightRecorder.Category.STREAM,
                            "resolve_failed",
                            "title=${meta.title.take(36)} candidates=${candidates.size}",
                            resolveErr
                        )
                        throw resolveErr
                    }
                }
            }
        }
        val resolveMs = ((System.nanoTime() - resolveStartNs) / 1_000_000L).coerceAtLeast(0L)
        FlightRecorder.stream(
            "resolve_ok",
            "title=${meta.title.take(36)} source=${rdResult.rankedStream.stream.source} badges=${rdResult.rankedStream.badges.take(3).joinToString(",")} candidates=${candidates.size} ms=$resolveMs"
        )
        rememberRelease(meta, rdResult.rankedStream.stream)
        GPStartup.mark("resolve_ok", "ms" to resolveMs, "provider" to rdResult.providerName)
        val subWaitStartNs = System.nanoTime()
        val downloadedSub = cachedSub ?: subDeferred?.let { awaitWithinBudget(it, budget, SUBTITLE_WAIT_MS) }
        GPStartup.mark("sub_wait", "ms" to ((System.nanoTime() - subWaitStartNs) / 1_000_000L))
        rdResult to downloadedSub
    } catch (t: Throwable) {
        subDeferred?.cancel()
        throw t
    }

    val subDelayKey = subtitleDelayMediaKey(meta, season, episode)
    val (ioTriple, savedPrefs) = withContext(Dispatchers.IO) {
        val creds = keyStore.getCredentials()
        val triple = Triple(
            watchProgressStore.getEntry(meta.tmdbId, meta.mediaType, season, episode),
            watchProgressStore.getShowTrackPreference(meta.tmdbId, meta.mediaType),
            effectiveDolbyVisionSupport(creds)
        )
        val delaySec = subDelayKey?.let { watchProgressStore.getSubtitleDelay(it) } ?: 0.0
        val rateOverride = com.glassplayer.tv.TitleFrameRateOverride.fromKey(
            subDelayKey?.let { watchProgressStore.getFrameRateOverride(it) }
        )
        triple to (delaySec to rateOverride)
    }
    val (savedSubDelaySec, savedFrameRateOverride) = savedPrefs
    val (saved, showTrackPref, tvSupportsDv) = ioTriple
    val resumePlan = resumePlanFor(saved, startFromBeginning, playerPrefs.resumeRewindSec * 1_000L)
    val resumeMs = resumePlan.startPosMs

    val detailSnapshot = _detailState.value
    val cachedNextEp = if (meta.isTv && season != null && episode != null) {
        detailSnapshot.seasonEpisodes
            .takeIf { it.isNotEmpty() && detailSnapshot.isTitle(meta) && detailSnapshot.selectedSeason == season }
            ?.firstOrNull { it.episodeNumber == episode + 1 }
    } else null

    val cachedCast = detailSnapshot
        .takeIf { it.isTitle(meta) }
        ?.details?.cast
        ?.takeIf { it.isNotEmpty() }
        .orEmpty()
    val xRayCast = cachedCast.take(12).map { member ->
        XRayCastMember(
            name = member.name,
            character = member.character,
            photoUrl = member.profileUrl("w185")
        )
    }

    val displayTitle = if (meta.isTv && season != null && episode != null) {
        val epSuffix = episodeTitle?.takeIf { it.isNotBlank() }?.let { listSeparator(metaLang()) + it }.orEmpty()
        "${meta.title} S${season}E${episode}$epSuffix"
    } else {
        meta.title
    }

    _currentAvailableStreams.value = allRankedForSwitching.map { it.stream }
    val topRanked = allRankedForSwitching.take(10)
    val switchableSources = SwitchableMapping.fromRankedList(allRankedForSwitching, meta.runtimeMin)
    val activeSourceId = rankedSourceId(resolved.rankedStream)
    placeholderAutoSkipCount = 0
    placeholderSkipStartNs = 0L
    triedPlaceholderSourceIds.clear()
    triedPlaceholderSourceIds.add(activeSourceId)

    val externalSubs = subFile?.takeIf { it.exists() }?.let { listOf(Uri.fromFile(it).toString()) }.orEmpty()
    onlineSubtitleCandidates = null
    _onlineSubtitles.value = emptyList()
    _isSearchingOnlineSubtitles.value = false
    aiChaptersJob?.cancel()
    _aiChapters.value = emptyList()
    _isGeneratingAiChapters.value = false
    translateSubtitlesJob?.cancel()
    _isTranslatingSubtitles.value = false
    autoRescueSubJob?.cancel()
    val session = HubPlaybackSession(
        request = MediaRequest(
            url = resolved.unrestrictedLink.downloadUrl,
            title = displayTitle,
            mimeType = resolved.unrestrictedLink.mimeType,
            externalSubtitles = externalSubs,
            hdrTag = resolved.contentHdrTag()
        ),
        startPosMs = resumeMs,
        resumeFraction = resumePlan.fraction,
        meta = meta,
        season = season,
        episode = episode,
        episodeTitle = episodeTitle,
        nextEpisode = cachedNextEp,
        pendingSceneQuery = pendingSceneQuery,
        subtitleSrtFilePath = subFile?.absolutePath,
        availableSources = switchableSources,
        activeSourceId = activeSourceId,
        rankedCandidates = topRanked,
        launchedRanked = resolved.rankedStream,
        initialSubDelaySec = savedSubDelaySec,
        initialFrameRateOverride = savedFrameRateOverride,
        castMembers = xRayCast,
        preferredShowAudioLang = showTrackPref?.audioLang,
        preferredShowSubLang = showTrackPref?.subtitleLang,
        preferredShowSubsOff = showTrackPref?.subtitlesOff ?: false,
        resolvedProvider = resolved.providerName
    )

    _detailState.update { it.copy(isResolvingStream = false, resolvingStatus = null) }
    if (viewer?.isCurrent() == false) {
        press?.let { GPStartup.finishPress(it, "aborted", "why" to "cancelled") }
        return
    }
    if (!startSession.isLive(startToken)) { // the viewer backed out while this was resolving
        press?.let { GPStartup.finishPress(it, "aborted", "why" to "cancelled") }
        return
    }
    if (origin != null && !mayContinue(origin) || refusedForViewer(meta, origin, press)) return
    activePlayerSrtPath = null // navigateTo stores this session's own subtitle once it has a playback id
    GPStartup.mark("nav_player", "resumeMs" to resumeMs)
    navigateTo(HubRoute.Player(session))
    // After navigateTo: the handoff drops the replaced playback's fetch, never this one
    fetchExternalSkipSegmentsAsync(meta.imdbId, season, episode)

    // Non-blocking next-episode & X-Ray cast enrichment after launch (0ms startup delay)
    fetchPlayerMetadataAsync(
        session = session,
        needNextEpisode = meta.isTv && season != null && episode != null && cachedNextEp == null,
        needCast = xRayCast.isEmpty()
    )
}

private fun HubViewModel.fetchPlayerMetadataAsync(
    session: HubPlaybackSession,
    needNextEpisode: Boolean,
    needCast: Boolean
) {
    playerMetadataJob?.cancel()
    if (!needNextEpisode && !needCast) return
    val meta = session.meta ?: return
    val season = session.season
    val episode = session.episode
    val sessionUrl = session.request.url
    playerMetadataJob = scope.launch(Dispatchers.IO) {
        val nextEpDeferred = if (needNextEpisode && meta.isTv && season != null && episode != null) {
            async {
                runCatching { computeNextEpisode(meta, season, episode) }.getOrNull()
            }
        } else null
        val castDeferred = if (needCast) {
            async<List<XRayCastMember>> {
                val creds = keyStore.getCredentials()
                if (!creds.hasTmdbKey) emptyList()
                else runCatching {
                    val castList = if (meta.isTv) {
                        tmdbClient.tvDetails(meta.tmdbId, creds.watchRegion).cast
                    } else {
                        tmdbClient.movieDetails(meta.tmdbId, creds.watchRegion).cast
                    }
                    castList.take(12).map { member ->
                        XRayCastMember(
                            name = member.name,
                            character = member.character,
                            photoUrl = member.profileUrl("w185")
                        )
                    }
                }.getOrDefault(emptyList())
            }
        } else null

        val fetchedNextEp = nextEpDeferred?.await()
        val fetchedCast = castDeferred?.await().orEmpty()
        if (!isActive || (fetchedNextEp == null && fetchedCast.isEmpty())) return@launch

        withContext(Dispatchers.Main.immediate) {
            val currentRoute = _currentRoute.value as? HubRoute.Player ?: return@withContext
            val currentSession = currentRoute.session
            if (currentSession.meta?.tmdbId != meta.tmdbId ||
                currentSession.season != season ||
                currentSession.episode != episode
            ) return@withContext

            val updatedSession = currentSession.copy(
                nextEpisode = fetchedNextEp ?: currentSession.nextEpisode,
                castMembers = if (fetchedCast.isNotEmpty()) fetchedCast else currentSession.castMembers
            )
            if (updatedSession != currentSession) {
                val updatedRoute = HubRoute.Player(updatedSession)
                if (backStack.lastOrNull() is HubRoute.Player) {
                    backStack[backStack.lastIndex] = updatedRoute
                }
                _currentRoute.value = updatedRoute
            }
        }
    }
}

fun HubViewModel.recordPlaybackProgress(
    session: HubPlaybackSession,
    positionMs: Long,
    durationMs: Long,
    ended: Boolean,
    capturedAtMs: Long = System.currentTimeMillis(),
    /** Real played time this session (PlaybackWatchClock), never the position; see [shouldWriteProgress]. */
    watchedMs: Long = 0L
) {
    if (!isViewerPlayback(session)) return // a replaced viewer's player must not write into the new profile
    val meta = session.meta?.takeIf { durationMs > 0L } ?: return // invalid duration never writes: skip the store read/IO
    val effectivePos = if (ended) durationMs else positionMs
    val entry = WatchProgressEntry(
        tmdbId = meta.tmdbId,
        imdbId = meta.imdbId,
        mediaType = meta.mediaType,
        title = meta.title,
        posterPath = meta.posterPath,
        backdropPath = meta.backdropPath,
        season = session.season,
        episode = session.episode,
        episodeTitle = session.episodeTitle,
        positionMs = effectivePos,
        durationMs = durationMs,
        updatedAtMs = capturedAtMs,
        percentOnly = false
    )
    val gen = profileGeneration.get()
    val watchNextProfileId = _activeProfile.value.id // captured at call time, never re-read later
    val stillCurrent = { profileGeneration.get() == gen && _activeProfile.value.id == watchNextProfileId }
    val launcher = admitsTitle(meta) // asked on Main: Kids get a launcher row only for an admitted title
    scope.launch(Dispatchers.IO) {
        if (profileGeneration.get() != gen) return@launch
        val stored = watchProgressStore.getEntry(meta.tmdbId, meta.mediaType, session.season, session.episode)
        if (!com.glassplayer.tv.hub.data.shouldWriteProgress(stored, positionMs, durationMs, watchedMs, ended, meta.isMovie, meta.runtimeMin)) return@launch
        // A paused TV re-saving the same place keeps the stored time so newer remote progress wins
        val timed = com.glassplayer.tv.hub.data.keepTimeIfUnmoved(stored, entry)
        // Dropped inside the store's lock if the active profile changed since this call.
        if (!watchProgressStore.upsertProgress(timed, expectedProfileId = watchNextProfileId)) return@launch
        if (profileGeneration.get() != gen) return@launch // the boundary already cleared the throttles below
        lastProgressEntry = timed
        if (entry.isCompleted || ended) {
            lastWatchNextPosMs = null
            WatchNextPublisher.removeWatchNext(appContext, watchNextProfileId, entry.tmdbId, entry.mediaType, stillCurrent)
        } else if (launcher && !continueRequiresPin() && com.glassplayer.tv.shouldPublishWatchNext(lastWatchNextPosMs, entry.positionMs)) {
            lastWatchNextPosMs = entry.positionMs
            WatchNextPublisher.publishWatchNext(appContext, watchNextProfileId, entry) { stillCurrent() && !continueRequiresPin() && admitsTitle(meta) }
        }
        val cw = watchProgressStore.getContinueWatching()
        val watched = computeWatchedKeys()
        val creds = keyStore.getCredentials()
        withContext(Dispatchers.Main.immediate) {
            if (profileGeneration.get() != gen) return@withContext
            _watchedKeys.value = watched
            _homeState.update { it.copy(continueWatching = cw, credentials = traktLogin.overlay(creds)) }
            refreshDetailWatchlistAndProgress() // Resume label follows the saved position, no remount needed
        }
    }
}

/**
 * Trakt scrobble lifecycle: `start` on play/resume, `pause` on a real pause, `stop` on end/exit
 * (Trakt marks watched >= 80 % on stop). Driven by player state changes, never by the 15 s tick.
 * [posMs]/[durMs] <= 0 fall back to the last saved entry for start/pause only; ENDED/EXIT without a
 * real position are skipped. Requests are sent in event order via [scrobbleQueue].
 */
internal fun HubViewModel.scrobbleLifecycle(
    session: HubPlaybackSession,
    event: com.glassplayer.tv.ScrobbleEvent,
    posMs: Long,
    durMs: Long
): Boolean {
    if (!isViewerPlayback(session)) return true // handled: nothing to send, nothing to retry
    val meta = session.meta ?: return true
    val key = "${meta.mediaType}:${meta.tmdbId}:${session.season}:${session.episode}"
    if (lastScrobbleKey != key) {
        lastScrobbleKey = key
        lastScrobbleAction = null
    }
    val action = com.glassplayer.tv.decideScrobbleAction(event, lastScrobbleAction) ?: return true
    // A placeholder live duration must not be masked by a saved real duration: retry later
    if (com.glassplayer.tv.liveDurationIsPlaceholder(meta.isMovie, meta.runtimeMin, durMs)) return false
    val saved = lastProgressEntry?.takeIf { it.tmdbId == meta.tmdbId && it.season == session.season && it.episode == session.episode }
    // ENDED/EXIT never use a stale saved entry; without a real position they send nothing
    val (pos, dur) = com.glassplayer.tv.scrobblePositionFor(
        event, posMs, durMs, saved?.positionMs, saved?.durationMs
    ) ?: return false
    // Rejected placeholder clips (same predicate as progress saving) never start/stop a scrobble
    if (com.glassplayer.tv.isSuspectedDebridPlaceholderClip(
            isMovie = meta.isMovie,
            expectedRuntimeMin = meta.runtimeMin,
            loadedDurationSec = dur / 1000.0,
            videoWidth = 1280
        )
    ) return false
    lastScrobbleAction = action // recorded even when not sent, so the next play sends a fresh start
    if (!com.glassplayer.tv.shouldSendScrobble(action, pos, dur)) return true
    val entry = WatchProgressEntry(
        tmdbId = meta.tmdbId,
        imdbId = meta.imdbId,
        mediaType = meta.mediaType,
        title = meta.title,
        season = session.season,
        episode = session.episode,
        positionMs = pos,
        durationMs = dur,
        percentOnly = false
    )
    val gen = profileGeneration.get()
    val login = traktLogin.generation // a scrobble queued under one login is never sent to the next
    scrobbleQueue.submit {
        if (profileGeneration.get() == gen) {
            scrobbleSender.send(action, pos, dur) {
                traktSession.callOrNull(login) {
                    watchProgressStore.scrobbleToTrakt(action = action.wire, entry = entry, creds = it)
                } == true
            }
        }
    }
    return true
}

private fun subtitleDelayMediaKey(meta: MediaItemMeta?, season: Int?, episode: Int?): String? {
    if (meta == null) return null
    return if (meta.isTv && season != null && episode != null) {
        "tv_${meta.tmdbId}_s${season}e${episode}"
    } else {
        "${meta.mediaType.lowercase()}_${meta.tmdbId}"
    }
}

fun HubViewModel.saveSubtitleDelay(session: HubPlaybackSession, delaySec: Double) {
    if (!isViewerPlayback(session)) return
    val key = subtitleDelayMediaKey(session.meta, session.season, session.episode) ?: return
    val profileId = watchProgressStore.getActiveProfileId() // captured now, checked inside the write
    scope.launch(Dispatchers.IO) {
        watchProgressStore.saveSubtitleDelay(key, delaySec, expectedProfileId = profileId)
    }
}

fun HubViewModel.saveFrameRateOverride(session: HubPlaybackSession, choice: com.glassplayer.tv.TitleFrameRateOverride) {
    if (!isViewerPlayback(session)) return
    val key = subtitleDelayMediaKey(session.meta, session.season, session.episode) ?: return
    val profileId = watchProgressStore.getActiveProfileId()
    // Single-lane dispatcher: launches start in call order, so rapid presses persist in press order (last wins).
    scope.launch(frameRateOverrideWriter) {
        watchProgressStore.saveFrameRateOverride(key, choice.key, expectedProfileId = profileId)
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val frameRateOverrideWriter = Dispatchers.IO.limitedParallelism(1)

fun HubViewModel.saveShowTrackPreference(
    tmdbId: Int,
    audioLang: String?,
    subLang: String?,
    subsOff: Boolean,
    mediaType: String = ""
) {
    val profileId = watchProgressStore.getActiveProfileId() // captured now, checked inside the write
    scope.launch(Dispatchers.IO) {
        watchProgressStore.saveShowTrackPreference(
            ShowTrackPreference(
                tmdbId = tmdbId,
                mediaType = mediaType,
                audioLang = audioLang,
                subtitleLang = subLang,
                subtitlesOff = subsOff
            ), expectedProfileId = profileId
        )
    }
}

/** Null without listing anything for a viewer with no Cloud; callers go on to the normal no-source result. */
private suspend fun HubViewModel.tryResolveFromDebridCloudFallback(
    meta: MediaItemMeta,
    season: Int?,
    episode: Int?
): ResolvedStreamResult? {
    if (!viewerAllows(KidsFeature.CLOUD_PLAYBACK_FALLBACK)) return null
    val viewer = viewerStamp()
    return findCloudCopy(meta, season, episode, viewer)
        ?.takeIf { viewer.isCurrent() && viewerAllows(KidsFeature.CLOUD_PLAYBACK_FALLBACK) }
}

private suspend fun HubViewModel.findCloudCopy(
    meta: MediaItemMeta,
    season: Int?,
    episode: Int?,
    viewer: ViewerStamp
): ResolvedStreamResult? = withContext(Dispatchers.IO) {
    val torrents = runCatching { activeDebridProvider.getTorrents(limit = 50) }
        .onFailure { if (it is CancellationException) throw it }
        .getOrNull()
        .orEmpty()
    if (!viewer.isCurrent()) return@withContext null
    var match: RdTorrent? = null
    var hosterLink: String? = null
    for (candidate in findReadyCloudTorrentCandidates(meta, torrents, season, episode)) {
        if (!EpisodeFileMatcher.isEpisodeRequest(season, episode)) {
            match = candidate
            hosterLink = selectCloudLinkForRequest(candidate.files, candidate.links, season, episode)
            break
        }
        // TV episode: the list response rarely carries files, so fetch them and verify the episode
        // before anything is unrestricted. Unverifiable packs are skipped, never guessed.
        val files = candidate.files.ifEmpty {
            runCatching { activeDebridProvider.getTorrentDetails(candidate.id).getOrNull() }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()?.files.orEmpty()
        }
        val link = selectCloudLinkForRequest(files, candidate.links, season, episode)
        if (link != null) {
            match = candidate
            hosterLink = link
            break
        }
    }
    if (match == null || hosterLink == null || !viewer.isCurrent()) return@withContext null
    val directUrl = runCatching { activeDebridProvider.unrestrictDirectLink(hosterLink).getOrNull() }
        .onFailure { if (it is CancellationException) throw it }
        .getOrNull()
        ?: return@withContext null
    val parsed = parseReleaseFilename(match.filename)
    val cloudStream = ScraperStream(
        infoHash = match.hash.ifBlank { "cloud-${match.id}" },
        title = match.filename.ifBlank { meta.title },
        resolution = parsed.resolution,
        hdrTag = parsed.hdrTag,
        audioTag = parsed.audioTag,
        sizeBytes = match.bytes.takeIf { it > 0L },
        source = "Your library",
        filename = match.filename,
        directUrl = directUrl
    )
    ResolvedStreamResult(
        rankedStream = RankedStream(
            stream = cloudStream,
            score = 150,
            badges = listOfNotNull(parsed.resolution, "Your library")
        ),
        unrestrictedLink = RdUnrestrictedLink(
            id = "cloud_${match.id}",
            filename = match.filename.ifBlank { meta.title },
            fileSize = match.bytes,
            downloadUrl = directUrl
        ),
        torrentId = match.id
    )
}

/** Single hub-owned derivation of the HDR10+ knowledge Media3/MPV cannot read from the stream itself. */
internal fun ResolvedStreamResult.contentHdrTag(): com.glassplayer.tv.ContentHdrTag {
    val s = rankedStream.stream
    return com.glassplayer.tv.contentHdrTagOf(s.hdrTag, s.title, s.filename, unrestrictedLink.filename)
}

internal fun rankedSourceId(ranked: RankedStream): String {
    val s = ranked.stream
    val primary = s.infoHash.trim().lowercase().ifEmpty {
        s.directUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: "${s.title}|${s.filename.orEmpty()}|${s.sizeBytes ?: 0L}"
    }
    return "$primary:${s.fileIdx ?: -1}:${s.source}"
}

@Suppress("UNUSED_PARAMETER")
internal fun RankedStream.toSwitchableSource(tvSupportsDv: Boolean): SwitchableSource = SwitchableMapping.fromRanked(this)

