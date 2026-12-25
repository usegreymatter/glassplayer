package com.glassplayer.tv.hub.ui

import android.os.SystemClock
import android.speech.SpeechRecognizer
import com.glassplayer.tv.MediaChapter
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.*
import com.glassplayer.tv.hub.policy.AdmitSource
import com.glassplayer.tv.hub.policy.admit
import com.glassplayer.tv.hub.versions.LabelLang
import com.glassplayer.tv.hub.versions.joinMeta
import com.glassplayer.tv.hub.versions.listSeparator
import com.glassplayer.tv.hub.voice.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import java.io.File

internal fun HubViewModel.createVoiceHubDelegate(): VoiceHubDelegate = stampedForViewer(object : VoiceHubDelegate {
    override suspend fun searchTitles(
        query: String,
        mediaType: MediaKind,
        yearHint: Int?,
        animatedHint: Boolean?
    ): List<VoiceMediaCandidate> {
        val raw = listable(runCatching { tmdbClient.searchMulti(query, kidsMode = _activeProfile.value.isKids) }.getOrDefault(emptyList()))
        val filtered = when (mediaType) {
            MediaKind.MOVIE -> raw.filter { it.isMovie }.ifEmpty { raw }
            MediaKind.TV -> raw.filter { it.isTv }.ifEmpty { raw }
            MediaKind.ANY -> raw
        }
        return filtered.mapIndexed { idx, item ->
            item.toVoiceCandidate(
                popularityRank = (filtered.size - idx).toDouble(),
                typeLabel = str(if (item.isTv) R.string.home_type_series else R.string.home_type_movie),
                lang = metaLang()
            )
        }
    }

    override suspend fun findSimilar(
        referenceTitle: String,
        filters: RecommendationFilters,
        curatedTitles: List<String>
    ): List<VoiceMediaCandidate> {
        val isKids = _activeProfile.value.isKids
        val collected = gatherSimilar(
            reference = {
                withContext(Dispatchers.IO) {
                    tmdbClient.searchMulti(referenceTitle, kidsMode = isKids).firstOrNull()?.let { refMatch ->
                        val region = keyStore.getWatchRegion()
                        val details = if (refMatch.isTv) tmdbClient.tvDetails(refMatch.tmdbId, region)
                        else tmdbClient.movieDetails(refMatch.tmdbId, region)
                        listable(details.recommendations) to listable(details.similar)
                    }
                }
            },
            curatedTitles = curatedTitles,
            lookup = { listable(tmdbClient.searchMulti(it, kidsMode = isKids)).firstOrNull() },
            id = { it.tmdbId }
        )
        val filtered = collected.filter { item ->
            (filters.minYear == null || (item.year ?: 9999) >= filters.minYear) &&
                (filters.maxYear == null || (item.year ?: 0) <= filters.maxYear) &&
                (filters.maxRuntimeMin == null || (item.runtimeMin ?: 0) <= filters.maxRuntimeMin) &&
                (filters.animatedHint == null || item.genres.any { GenreNames.canonical(it).equals("Animation", true) } == filters.animatedHint) &&
                (filters.genre.isNullOrBlank() || item.genres.any { it.contains(filters.genre, true) || GenreNames.canonical(it).contains(filters.genre, true) })
        }.ifEmpty { collected }

        return filtered.take(20).mapIndexed { idx, item ->
            item.toVoiceCandidate(popularityRank = (20 - idx).toDouble(), typeLabel = str(if (item.isTv) R.string.home_type_series else R.string.home_type_movie))
        }
    }

    override suspend fun resolveCuratedList(
        heading: String,
        titles: List<CuratedTitleQuery>,
        onlyInCloud: Boolean
    ): List<MediaItemMeta> {
        val isKids = _activeProfile.value.isKids; val viewer = viewerStamp()
        val matches = coroutineScope {
            titles.take(16).map { query ->
                async(Dispatchers.IO) {
                    val raw = listable(runCatching {
                        tmdbClient.searchMulti(query.title, kidsMode = isKids)
                    }.getOrDefault(emptyList()))
                    if (raw.isEmpty()) return@async null
                    val byType = when (query.mediaType.lowercase()) {
                        "tv" -> raw.filter { it.isTv }.ifEmpty { raw }
                        "movie" -> raw.filter { it.isMovie }.ifEmpty { raw }
                        else -> raw
                    }
                    val normTarget = normalizeTitleForCloudMatch(query.title)
                    byType.minByOrNull { candidate ->
                        val exactTitlePenalty = if (normalizeTitleForCloudMatch(candidate.title) == normTarget) 0 else 100
                        val yearPenalty = if (query.year != null && candidate.year != null) {
                            kotlin.math.abs(candidate.year!! - query.year).coerceAtMost(50)
                        } else if (query.year != null) {
                            15
                        } else {
                            0
                        }
                        exactTitlePenalty + yearPenalty
                    } ?: byType.firstOrNull()
                }
            }.awaitAll()
        }
        val ordered = LinkedHashMap<String, MediaItemMeta>()
        matches.filterNotNull().forEach { meta ->
            ordered.putIfAbsent("${meta.mediaType}:${meta.tmdbId}", meta)
        }
        val resolvedList = ordered.values.toList()
        if (viewer.isCurrent()) lastCuratedInCloudKeys = emptySet()
        val lookupScope: CoroutineScope = scope
        val shownTitles: suspend () -> List<MediaItemMeta> = { resolvedList }
        val cloudKeyLookup: suspend (List<MediaItemMeta>) -> Set<String> = { items ->
            val torrents = if (viewer.isCurrent() && viewerAllows(KidsFeature.CLOUD_VOICE_MATCH)) {
                withContext(Dispatchers.IO) {
                    if (keyStore.getCredentials().hasAnyDebridAuth) activeDebridProvider.getTorrents(limit = 200) else emptyList()
                }
            } else emptyList()
            matchMediaItemsInCloud(items, torrents)
        }
        val markCloudTiles: (List<MediaItemMeta>, Set<String>) -> Unit = { items, keys ->
            if (viewer.isCurrent()) lastCuratedInCloudKeys = keys
            val shown = _currentRoute.value as? HubRoute.PosterGrid
            if (viewer.isCurrent() && shown != null && shown.items == items) {
                val subtitle = curatedSubtitle(items, keys, onlyInCloud)
                updateCurrentPosterGrid { it.copy(inCloudKeys = keys, subtitle = subtitle) }
            }
        }
        return curatedTitles(
            lookupScope,
            onlyInCloud,
            shownTitles,
            cloudKeyLookup,
            markCloudTiles
        )
    }

    override suspend fun discoverByProvider(
        providerName: String,
        genre: String?,
        maxRuntimeMin: Int?,
        minYear: Int?,
        mediaType: MediaKind
    ): List<VoiceMediaCandidate> = discoverWithConstraints(
        providerName = providerName,
        genre = genre,
        maxRuntimeMin = maxRuntimeMin,
        minYear = minYear,
        maxYear = null,
        originalLanguage = null,
        mediaType = mediaType
    )

    override suspend fun discoverWithConstraints(
        providerName: String,
        genre: String?,
        maxRuntimeMin: Int?,
        minYear: Int?,
        maxYear: Int?,
        originalLanguage: String?,
        mediaType: MediaKind
    ): List<VoiceMediaCandidate> {
        val provider = StreamingProvider.fromName(providerName) ?: StreamingProvider.ALL
        val typeStr = if (mediaType == MediaKind.TV) "tv" else "movie"
        val items = listable(runCatching {
            tmdbClient.discoverByProvider(
                provider = provider,
                mediaType = typeStr,
                watchRegion = keyStore.getWatchRegion(),
                genreName = genre,
                minYear = minYear,
                maxYear = maxYear,
                maxRuntimeMin = maxRuntimeMin,
                withOriginalLanguage = originalLanguage,
                kidsMode = _activeProfile.value.isKids
            )
        }.getOrDefault(emptyList()))
        return items.take(20).mapIndexed { idx, item ->
            item.toVoiceCandidate(popularityRank = (20 - idx).toDouble(), typeLabel = str(if (item.isTv) R.string.home_type_series else R.string.home_type_movie))
        }
    }

    override suspend fun generateRecap(
        title: String,
        mediaType: MediaKind,
        season: Int?,
        episode: Int?
    ): List<String> {
        val match = runCatching { tmdbClient.searchMulti(title, kidsMode = _activeProfile.value.isKids).firstOrNull() }.getOrNull(); if (match == null && _activeProfile.value.isKids) return emptyList(); if (match != null && rated(listOf(match)).none { admitsTitle(it) }) return emptyList(); if (namesRefusedPlayback(title)) return emptyList() // empty = the neutral refusal
        val resolvedType = when (mediaType) {
            MediaKind.TV -> "tv"
            MediaKind.MOVIE -> "movie"
            MediaKind.ANY -> if (match?.isTv == true) "tv" else "movie"
        }
        val result = openAiClient.generateSpoilerFreeRecap(
            title = match?.title ?: title,
            mediaType = resolvedType,
            season = season,
            episode = episode,
            overview = match?.overview
        )
        return result.getOrElse { err ->
            throw IllegalStateException(errorText(err, R.string.home_error_recap))
        }
    }

    override suspend fun resolveSceneInActiveMovie(
        sceneQuery: String,
        activeMovie: ActiveMovieContext
    ): List<SceneCandidate> {
        val boundTo = onScreenSession()?.playbackId
        val durationMs = ((activeMovie.durationSec ?: 0.0) * 1000.0).toLong()
        val srtPath = playerSubtitlePath(boundTo)
        val preferredLang = com.glassplayer.tv.hub.data.providerSubtitleLang(keyStore.getPreferredSubtitleLang())
        return sceneJumpResolver.resolve(
            movieTitle = activeMovie.title,
            year = activeMovie.year,
            tmdbId = activeMovie.tmdbId,
            sceneQuery = sceneQuery,
            durationMs = durationMs,
            chapters = com.glassplayer.tv.shownChapters(_activeProfile.value.isKids, activePlayerChapters) { str(R.string.player_chapter_number, it) },
            season = activeMovie.season,
            episode = activeMovie.episode,
            srtProvider = {
                val existing = srtPath?.let { File(it) }?.takeIf { it.exists() }
                if (existing != null) {
                    runCatching { existing.readText(Charsets.UTF_8) }.getOrNull()
                } else {
                    val downloaded = if (activeMovie.tmdbId == null && _activeProfile.value.isKids) null else runCatching { // no real title to search
                        subtitleClient.searchAndDownloadBestSubtitle(
                            tmdbId = activeMovie.tmdbId,
                            title = activeMovie.title,
                            mediaType = if (activeMovie.mediaType == MediaKind.TV) "tv" else "movie",
                            season = activeMovie.season,
                            episode = activeMovie.episode,
                            preferredLang = preferredLang
                        )
                    }.getOrNull()
                    downloaded?.takeIf { it.exists() }?.let { file ->
                        keepPlayerSubtitle(file.absolutePath, boundTo)
                        runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
                    }
                }
            }
        )
    }

    override suspend fun answerMovieQuestionSoFar(
        question: String,
        activeMovie: ActiveMovieContext?
    ): VoiceSessionState.ResolvedMovieAnswer? {
        val movie = activeMovie?.takeIf { admitsTitle(liveSession()?.meta) } ?: return null // Kids: never name an unadmitted playback
        val cutoffSec = movie.currentPositionSec
            ?: livePlayerBridge?.getPositionMs()?.takeIf { it > 0L }?.let { it / 1000.0 }
            ?: 0.0
        val cutoffLabel = formatSecondsClock(cutoffSec)
        val session = (_currentRoute.value as? HubRoute.Player)?.session
        val dialogueUpToNow = withContext(Dispatchers.IO) {
            val srtFile = ensureActiveSrtFile(movie, session)
            if (srtFile != null && srtFile.exists()) {
                SceneJumpResolver.extractDialogueUpTo(srtFile, cutoffSec)
            } else {
                ""
            }
        }
        val answer = openAiClient.answerMovieQuestionSoFar(
            title = movie.title,
            question = question,
            dialogueUpToNow = dialogueUpToNow,
            cutoffLabel = cutoffLabel
        ).getOrElse { err ->
            throw IllegalStateException(errorText(err, R.string.home_error_answer))
        }
        return VoiceSessionState.ResolvedMovieAnswer(
            title = movie.title,
            question = question,
            answer = answer,
            cutoffLabel = cutoffLabel
        )
    }

    override suspend fun triggerWhatDidTheySay(): Boolean {
        val bridge = livePlayerBridge
        if (bridge != null) {
            withContext(Dispatchers.Main.immediate) {
                bridge.triggerWhatDidTheySay()
            }
            return true
        }
        if (_currentRoute.value is HubRoute.Player) {
            offerReplay()
            return true
        }
        return false
    }
})

internal fun HubViewModel.requestRecapImpl(
    title: String,
    mediaType: String,
    season: Int? = null,
    episode: Int? = null,
    overview: String? = null
) {
    recapJob?.cancel(); val viewer = viewerStamp()
    if (!keyStore.getCredentials().hasOpenAiKey) {
        showToast(str(R.string.home_toast_key_recap))
        return
    }
    recapJob = scope.launch {
        _detailState.update {
            it.copy(isLoadingRecap = true, recapBullets = null, recapError = null)
        }
        val result = openAiClient.generateSpoilerFreeRecap(
            title = title,
            mediaType = mediaType,
            season = season,
            episode = episode,
            overview = overview
        ); if (!viewer.isCurrent()) return@launch
        result.onSuccess { bullets ->
            _detailState.update {
                it.copy(isLoadingRecap = false, recapBullets = bullets, recapError = null)
            }
        }.onFailure { err ->
            _detailState.update {
                it.copy(
                    isLoadingRecap = false,
                    recapBullets = null,
                    recapError = errorText(err, R.string.home_error_recap)
                )
            }
        }
    }
}

internal fun HubViewModel.dismissRecapImpl() {
    recapJob?.cancel()
    recapJob = null
    _detailState.update { it.copy(isLoadingRecap = false, recapBullets = null, recapError = null) }
}

internal fun HubViewModel.requestExplainEndingImpl(
    title: String,
    mediaType: String,
    season: Int? = null,
    episode: Int? = null,
    overview: String? = null
) {
    explainEndingJob?.cancel(); val viewer = viewerStamp()
    if (!keyStore.getCredentials().hasOpenAiKey) {
        val msg = str(R.string.home_toast_key_ending)
        _detailState.update {
            it.copy(isLoadingEnding = false, endingBullets = null, endingError = msg)
        }
        showToast(msg)
        return
    }
    explainEndingJob = scope.launch {
        _detailState.update {
            it.copy(isLoadingEnding = true, endingBullets = null, endingError = null)
        }
        val result = openAiClient.explainEnding(
            title = title,
            mediaType = mediaType,
            season = season,
            episode = episode,
            overview = overview
        ); if (!viewer.isCurrent()) return@launch
        result.onSuccess { bullets ->
            _detailState.update {
                it.copy(isLoadingEnding = false, endingBullets = bullets, endingError = null)
            }
        }.onFailure { err ->
            _detailState.update {
                it.copy(
                    isLoadingEnding = false,
                    endingBullets = null,
                    endingError = errorText(err, R.string.home_error_ending)
                )
            }
        }
    }
}

internal fun HubViewModel.dismissExplainEndingImpl() {
    explainEndingJob?.cancel()
    _detailState.update { it.copy(isLoadingEnding = false, endingBullets = null, endingError = null) }
}

internal fun HubViewModel.generateAiChaptersForActiveSessionImpl() {
    if (!keyStore.getCredentials().hasOpenAiKey) {
        showToast(str(R.string.home_toast_key_chapters))
        return
    }
    val session = (_currentRoute.value as? HubRoute.Player)?.session ?: return
    aiChaptersJob?.cancel()
    val viewer = viewerStamp()
    aiChaptersJob = scope.launch {
        _isGeneratingAiChapters.value = true
        showToast(str(R.string.home_toast_chapters_generating))
        try {
            val chapters = withContext(Dispatchers.IO) {
                val srtFile = ensureActiveSrtFile(null, session)
                    ?: throw IllegalStateException(str(R.string.home_error_no_transcript))
                val durationSec = livePlayerBridge?.getDurationMs()?.takeIf { it > 0L }?.let { it / 1000.0 }
                    ?: 7200.0
                val compactTranscript = SceneJumpResolver.extractDialogueUpTo(srtFile, durationSec, 18_000)
                val title = com.glassplayer.tv.outgoingSessionTitle(session, _activeProfile.value.isKids, str(R.string.player_neutral_video))
                val generated = openAiClient.generateAiChapters(title, compactTranscript, durationSec).getOrThrow()
                generated.mapIndexed { idx, ch ->
                    MediaChapter(
                        index = idx,
                        title = ch.title,
                        timeSec = ch.startSec
                    )
                }
            }
            if (!viewer.isCurrent()) return@launch // a kept player: chapters asked for by someone else
            _aiChapters.value = chapters
            if (chapters.isNotEmpty()) {
                showToast(str(R.string.home_toast_chapters_ready, chapters.size))
            } else {
                showToast(str(R.string.home_toast_chapters_none))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (!isPlaybackReplaced(session.playbackId)) showToastFor(viewer, errorText(e, R.string.home_toast_chapters_failed))
        } finally {
            if (ownsSpinner(aiChaptersJob, coroutineContext[Job])) _isGeneratingAiChapters.value = false
        }
    }
}


internal fun HubViewModel.refreshTasteDnaAsync(creds: HubCredentials) {
    if (!viewerAllows(KidsFeature.TASTE_DNA) || !creds.hasOpenAiKey || !creds.hasTmdbKey) return
    val profileId = _activeProfile.value.id
    if (lastTasteDnaProfileId == profileId && _tasteDnaItems.value.isNotEmpty()) return
    val isKids = _activeProfile.value.isKids
    val gen = profileGeneration.get()
    tasteDnaJob?.cancel()
    tasteDnaJob = scope.launch(Dispatchers.IO) {
        val allEntries = watchProgressStore.getAllEntries()
        val wl = watchProgressStore.getWatchlist()
        val hidden = watchProgressStore.getHiddenKeys()
        val finishedTitles = allEntries
            .filter { it.isCompleted || it.progressPercent >= 85f }
            .map { it.title }
            .filter { it.isNotBlank() }
            .distinct()
            .take(15)
        val abandonedTitles = allEntries
            .filter { !it.isCompleted && it.progressPercent in 5f..40f }
            .map { it.title }
            .filter { it.isNotBlank() }
            .distinct()
            .take(8)
        val watched = com.glassplayer.tv.hub.home.recommendationSeeds(allEntries, Int.MAX_VALUE).map { "${it.mediaType.lowercase()}:${it.tmdbId}" }.toSet()
        val watchlistTitles = wl.filter { "${it.mediaType.lowercase()}:${it.tmdbId}" in watched } // My List alone is not a watch
            .map { it.title }
            .filter { it.isNotBlank() }
            .distinct()
            .take(15)

        if ((finishedTitles + watchlistTitles).distinct().size < 2) return@launch
        val home = _homeState.value
        val cachedHome = runCatching { watchProgressStore.loadHomeCache()?.let { decodeHomeCacheJson(it) } }.getOrNull()
        val hiddenTitleList = HiddenTitles.resolve(
            hidden,
            allEntries.map { Triple(it.mediaType, it.tmdbId, it.title) } +
                wl.map { Triple(it.mediaType, it.tmdbId, it.title) } +
                (home.trendingMovies + home.trendingShows + home.providerPicks +
                    cachedHome?.trending.orEmpty() + cachedHome?.movies.orEmpty() + cachedHome?.shows.orEmpty())
                    .map { Triple(it.mediaType, it.tmdbId, it.title) }
        )
        if (profileGeneration.get() != gen) return@launch // the viewer changed: send nothing
        val dna = openAiClient.generateTasteDnaRecommendations(
            finishedTitles = finishedTitles,
            abandonedTitles = abandonedTitles,
            watchlistTitles = watchlistTitles,
            hiddenTitles = hiddenTitleList
        ).getOrNull() ?: return@launch

        val resolved = coroutineScope {
            dna.titles.map { query ->
                async {
                    val candidates = runCatching {
                        tmdbClient.searchMulti(query.title, kidsMode = isKids)
                    }.getOrDefault(emptyList())
                    candidates.firstOrNull { cand ->
                        val typeOk = when (query.mediaType.lowercase()) {
                            "movie" -> cand.isMovie
                            "tv" -> cand.isTv
                            else -> true
                        }
                        typeOk && (query.year == null || cand.year == null || kotlin.math.abs(cand.year!! - query.year) <= 1)
                    } ?: candidates.firstOrNull()
                }
            }.awaitAll()
        }.filterNotNull()
            .filterNot { isMetaHidden(it, hidden) }
            .distinctBy { "${it.mediaType}:${it.tmdbId}" }.let { rated(it) }

        if (resolved.isNotEmpty() && isActive && profileGeneration.get() == gen) {
            withContext(Dispatchers.Main.immediate) {
                if (profileGeneration.get() != gen) return@withContext
                lastTasteDnaProfileId = profileId
                _tasteDnaTitle.value = dna.rowTitle
                _tasteDnaItems.value = admit(kidsStamped(resolved), activeProfile.value, AdmitSource.RAW)
            }
        }
    }
}


private fun HubViewModel.resolveLiveVoiceContext(
    activeMovie: ActiveMovieContext?,
    chapters: List<MediaChapter>,
    srtPath: String?
): Triple<ActiveMovieContext?, List<MediaChapter>, String?> {
    val playerRoute = _currentRoute.value as? HubRoute.Player
    val bridge = livePlayerBridge
    val resolvedMovie = when {
        activeMovie != null -> {
            val livePos = activeMovie.currentPositionSec
                ?: bridge?.getPositionMs()?.takeIf { it > 0L }?.let { it / 1000.0 }
            val liveDur = activeMovie.durationSec
                ?: bridge?.getDurationMs()?.takeIf { it > 0L }?.let { it / 1000.0 }
            activeMovie.copy(currentPositionSec = livePos, durationSec = liveDur)
        }
        playerRoute != null && bridge != null -> {
            val session = playerRoute.session
            val meta = session.meta
            val title = com.glassplayer.tv.outgoingSessionTitle(session, _activeProfile.value.isKids, str(R.string.player_neutral_video))
            ActiveMovieContext(
                title = title,
                year = meta?.year,
                tmdbId = meta?.tmdbId,
                durationSec = bridge.getDurationMs().takeIf { it > 0L }?.let { it / 1000.0 },
                currentPositionSec = bridge.getPositionMs().takeIf { it > 0L }?.let { it / 1000.0 },
                mediaType = if (meta?.isTv == true || session.season != null) MediaKind.TV else MediaKind.MOVIE,
                season = session.season,
                episode = session.episode
            )
        }
        else -> null
    }
    val resolvedChapters = chapters.ifEmpty {
        if (playerRoute != null) bridge?.getChapters().orEmpty() else emptyList()
    }
    val resolvedSrt = srtPath
        ?: playerSubtitlePath(playerRoute?.session?.playbackId)
        ?: playerRoute?.session?.subtitleSrtFilePath
    return Triple(resolvedMovie, resolvedChapters, resolvedSrt)
}

fun HubViewModel.startVoiceCapture(
    activeMovie: ActiveMovieContext? = null,
    chapters: List<MediaChapter> = emptyList(),
    srtPath: String? = null
) {
    val (resolvedMovie, resolvedChapters, resolvedSrt) = resolveLiveVoiceContext(activeMovie, chapters, srtPath)
    lastVoiceRetry = ForPlayback(onScreenSession()?.playbackId, VoiceRetry(resolvedMovie, resolvedChapters))
    if (resolvedMovie == null) {
        activePlayerChapters = emptyList()
    } else if (resolvedChapters.isNotEmpty()) {
        activePlayerChapters = resolvedChapters
    }
    if (resolvedSrt != null) {
        val boundTo = onScreenSession()?.playbackId
        scope.launch { keepPlayerSubtitle(resolvedSrt, boundTo) }
    }

    supersedeSearchRequest()
    voiceTranscriptJob?.cancel()
    openAiSttFailed = false

    if (!openAiUsable()) {
        launchHeadlessSpeechFallback()
        return
    }

    // Ends the old attempt first, so nothing of its can act on the new cue.
    val attempt = beginVoiceAttempt(VoicePath.OPENAI_CAPTURE)
    showListeningCue()
    // Fresh instance per attempt: a superseded attempt still unwinding keeps its own stop flag.
    val capture = VoiceAudioCapture().apply {
        isTv = appContext.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
    }
    voiceAudioCapture = capture
    voiceAttempts.open(attempt) { CaptureMic(capture) }

    scope.launch(attempt.job) {
        // Both arrive on the capture thread: hop to main inside the attempt's job, so a cancelled one never runs.
        capture.onMicLive = {
            scope.launch(attempt.job) {
                attempt.cueMs = attempt.openForMs(SystemClock.elapsedRealtime())
                voiceController.onMicLive()
            }
        }
        val captureResult = capture.capture { rms ->
            val normalized = ((rms / 4500.0).toFloat()).coerceIn(0.08f, 1f)
            scope.launch(attempt.job) { _voiceAmplitude.value = normalized }
        }
        attempt.stats = capture.lastStats
        if (!voiceAttempts.owns(attempt)) return@launch
        _voiceAmplitude.value = 0f

        when (captureResult) {
            is VoiceAudioCapture.CaptureResult.AudioWav -> {
                attempt.speech = true
                voiceAttempts.micOff(attempt)
                FlightRecorder.system(
                    "voice_stt_openai",
                    "wavBytes=${captureResult.wavBytes.size} durMs=${captureResult.durationMs} peakRms=${captureResult.peakRms.toInt()}"
                )
                val sttKey = keyStore.getCredentials().openAiApiKey.orEmpty()
                val sttStartedMs = SystemClock.elapsedRealtime()
                val outcome = transcribeWithKey(sttKey, openAiKeyRejection) { key ->
                    openAiClient.transcribeAudio(captureResult.wavBytes, apiKey = key)
                }
                attempt.sttMs = SystemClock.elapsedRealtime() - sttStartedMs
                if (!voiceAttempts.owns(attempt)) return@launch
                val transcript = when (outcome) {
                    is SttOutcome.Transcript -> outcome.text
                    is SttOutcome.UseSystemRecognizer -> {
                        FlightRecorder.error(FlightRecorder.Category.NETWORK, "voice_stt_openai_failed", "fallback=system", outcome.cause)
                        showToast(str(R.string.home_toast_openai_voice_fallback))
                        openAiSttFailed = true
                        voiceAttempts.heard(attempt, "stt_failed_fallback")
                        launchHeadlessSpeechFallback()
                        return@launch
                    }
                    is SttOutcome.Failed -> {
                        FlightRecorder.error(FlightRecorder.Category.NETWORK, "voice_stt_openai_failed", "", outcome.cause)
                        showToast(errorText(outcome.cause, R.string.home_toast_transcribe_failed))
                        voiceController.reset()
                        voiceAttempts.finish(attempt, "stt_failed")
                        return@launch
                    }
                }
                voiceAttempts.heard(attempt, if (transcript.isBlank()) "blank_transcript" else null)
                dispatchVoiceTranscript(transcript, resolvedMovie, openAiUsable = true)
                voiceAttempts.finish(attempt)
            }
            is VoiceAudioCapture.CaptureResult.FallbackToSpeechRecognizer -> {
                FlightRecorder.system("voice_stt_fallback", captureResult.reason, FlightRecorder.Level.WARN)
                if (voiceAttempts.finish(attempt, "capture_unavailable")) launchHeadlessSpeechFallback()
            }
            is VoiceAudioCapture.CaptureResult.StoppedBeforeAudio -> {
                // Done was tapped before any audio: the user ended it, so no headless-recognizer fallback.
                if (voiceAttempts.finish(attempt, "stopped")) {
                    showVoiceFailure(VoiceFailureUi.NO_SPEECH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                }
            }
            is VoiceAudioCapture.CaptureResult.Failed -> {
                if (voiceAttempts.finish(attempt, "no_speech")) {
                    showVoiceFailure(VoiceFailureUi.NO_SPEECH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                }
            }
        }
    }
}


fun HubViewModel.retryVoiceCapture() {
    supersedeSearchRequest()
    // A stale context is dropped; the capture then reads movie, chapters and subtitle from the screen.
    val retry = lastVoiceRetry.valueFor(onScreenSession()?.playbackId)
    startVoiceCapture(activeMovie = retry?.movie, chapters = retry?.chapters.orEmpty())
}

/** A new capture overtakes the pending search or Smart Brain request, so it cannot start playback later. */
private fun HubViewModel.supersedeSearchRequest() {
    searchJob = supersede(searchJob)
    // A cancelled search never clears its own spinner
    _searchState.update { it.copy(isSearching = false) }
}

internal fun HubViewModel.stopVoiceCaptureImpl() {
    voiceAudioCapture.stop()
    voiceAttempts.finishListening()
}

fun HubViewModel.handleFallbackSpeechTranscript(
    transcript: String,
    activeMovie: ActiveMovieContext? = null,
    chapters: List<MediaChapter> = emptyList()
) {
    val (resolvedMovie, resolvedChapters, resolvedSrt) = resolveLiveVoiceContext(
        activeMovie ?: lastVoiceRetry.valueFor(onScreenSession()?.playbackId)?.movie,
        chapters,
        null
    )
    if (resolvedChapters.isNotEmpty()) activePlayerChapters = resolvedChapters
    if (resolvedSrt != null) {
        val boundTo = onScreenSession()?.playbackId
        scope.launch { keepPlayerSubtitle(resolvedSrt, boundTo) }
    }
    // The recognizer may be standing in for a failing OpenAI: don't send the command back there.
    val openAiUsable = openAiUsable() && !openAiSttFailed
    openAiSttFailed = false
    voiceTranscriptJob?.cancel()
    voiceTranscriptJob = scope.launch {
        dispatchVoiceTranscript(transcript, resolvedMovie, openAiUsable)
    }
}

private suspend fun HubViewModel.dispatchVoiceTranscript(
    transcript: String,
    activeMovie: ActiveMovieContext?,
    openAiUsable: Boolean
) {
    val currentRoute = _currentRoute.value
    val plan = planTranscriptRoute(
        transcript = transcript,
        hasLivePlayer = livePlayerBridge != null,
        isInPlayer = currentRoute is HubRoute.Player,
        isOnSearchScreen = currentRoute == HubRoute.Search,
        openAiUsable = openAiUsable,
        hasTmdbKey = keyStore.getCredentials().hasTmdbKey,
        lang = metaLang(),
        followUp = voiceController.awaitingFollowUp
    )
    when (plan) {
        is TranscriptRoute.Command -> executeLocalVoiceCommand(plan.command, openAiUsable)
        is TranscriptRoute.Search -> {
            voiceController.reset()
            _activeBrowseHeading.value = null
            if (currentRoute != HubRoute.Search) {
                navigateTo(HubRoute.Search)
            }
            submitSearch(plan.query, allowSmartBrain = openAiUsable, source = SearchSource.VOICE)
            showToast(quoting(R.string.home_toast_searching, R.string.kids_list_searching, plan.toastLabel))
        }
        TranscriptRoute.SmartBrain -> processVoiceTranscript(transcript, activeMovie)
        TranscriptRoute.Drop -> voiceController.reset()
    }
}

private fun HubViewModel.executeLocalVoiceCommand(cmd: LocalVoiceCommand, openAiUsable: Boolean) {
    voiceController.reset()
    when (cmd) {
        LocalVoiceCommand.Pause -> {
            livePlayerBridge?.let { bridge ->
                if (!bridge.isPaused()) bridge.togglePause()
                showToast(str(R.string.home_toast_paused))
            }
        }
        LocalVoiceCommand.Resume -> {
            livePlayerBridge?.let { bridge ->
                if (bridge.isPaused()) bridge.togglePause()
                showToast(str(R.string.home_toast_resumed))
            }
        }
        is LocalVoiceCommand.SeekRelative -> {
            livePlayerBridge?.let { bridge ->
                bridge.seekRelativeMs(cmd.deltaSec * 1000L)
                if (bridge.isPaused()) bridge.togglePause()
                val label = if (cmd.deltaSec >= 0) {
                    str(R.string.home_toast_skipped, cmd.deltaSec)
                } else {
                    str(R.string.home_toast_rewound, -cmd.deltaSec)
                }
                showToast(label)
            }
        }
        is LocalVoiceCommand.SetSubtitles -> {
            livePlayerBridge?.let { bridge ->
                bridge.setSubtitlesEnabled(cmd.enabled)
                if (bridge.isPaused()) bridge.togglePause()
            }
            showToast(str(if (cmd.enabled) R.string.home_toast_subs_on else R.string.home_toast_subs_off))
        }
        LocalVoiceCommand.WhatDidTheySay -> {
            val bridge = livePlayerBridge
            if (bridge != null) {
                bridge.triggerWhatDidTheySay()
                if (bridge.isPaused()) bridge.togglePause()
                showToast(str(R.string.home_toast_rewinding_subs))
            } else if (_currentRoute.value is HubRoute.Player) {
                offerReplay()
                showToast(str(R.string.home_toast_rewinding_subs))
            }
        }
        is LocalVoiceCommand.SetNightMode -> {
            livePlayerBridge?.let { bridge ->
                if (bridge.isNightMode() != cmd.enabled) bridge.toggleNightMode()
                if (bridge.isPaused()) bridge.togglePause()
                showToast(appContext.getString(com.glassplayer.tv.SettingsFocusPolicy.lateNightToastRes(cmd.enabled)))
            }
        }
        LocalVoiceCommand.OpenHome -> {
            navigateTo(HubRoute.Home)
            showToast(str(R.string.home_nav_home))
        }
        LocalVoiceCommand.OpenLibrary -> {
            navigateTo(HubRoute.Library)
            showToast(str(R.string.home_top_library))
        }
        LocalVoiceCommand.OpenSettings -> {
            navigateTo(HubRoute.Settings)
            showToast(str(R.string.settings_title))
        }
        LocalVoiceCommand.OpenSearch -> {
            navigateTo(HubRoute.Search)
            showToast(str(R.string.home_top_search))
        }
        LocalVoiceCommand.UnsupportedInPlayer -> showToast(
            str(if (onScreenSession() != null) R.string.home_toast_command_unsupported else R.string.home_toast_nothing_playing)
        )
        is LocalVoiceCommand.SearchQuery -> {
            val open = {
                _activeBrowseHeading.value = null
                navigateTo(HubRoute.Search)
                submitSearch(cmd.query, allowSmartBrain = openAiUsable, source = SearchSource.VOICE)
                showToast(quoting(R.string.home_toast_searching, R.string.kids_list_searching, cmd.query))
            }
            if (_currentRoute.value is HubRoute.Player) {
                lookUpDuringPlayback(
                    lookup = { true.takeIf { hasCatalogResults(cmd.query) } },
                    open = { open() }
                )
            } else {
                open()
            }
        }
        is LocalVoiceCommand.PlayTitle -> {
            if (_currentRoute.value is HubRoute.Player) {
                lookUpDuringPlayback(
                    lookup = {
                        val results = tmdbClient.searchMulti(cmd.query, kidsMode = _activeProfile.value.isKids)
                        voiceTitleMatch(cmd.query, listable(results))
                    },
                    open = { match ->
                        showToast(str(R.string.home_toast_playing, match.title))
                        smartPlay(match)
                    }
                )
            } else {
                _activeBrowseHeading.value = null
                navigateTo(HubRoute.Search)
                executeVoicePlayTitle(cmd.query)
            }
        }
    }
}

private fun <T : Any> HubViewModel.lookUpDuringPlayback(lookup: suspend () -> T?, open: (T) -> Unit) {
    supersedeSearchRequest() // a text search still pending must not keep its spinner
    val boundTo = onScreenSession()?.playbackId; val viewer = viewerStamp()
    searchJob = scope.launch {
        openOrExplain(
            lookup = lookup,
            stillPlaying = { viewer.isCurrent() && onScreenSession() != null &&!playbackReplaced(boundTo, onScreenSession()) },
            open = open,
            toast = { showToast(str(it)) }
        )
    }
}

private fun HubViewModel.onScreenSession(): HubPlaybackSession? =
    (_currentRoute.value as? HubRoute.Player)?.session

/**
 * Stores a fetched subtitle path only while the playback it was fetched for is still on screen.
 * Returns `true` when the path was stored, `false` when the playback was replaced and the
 * subtitle arrived too late to keep. The check and the store run in one step on Main, so a handoff
 * cannot land between them, whichever thread calls.
 */
internal suspend fun HubViewModel.keepPlayerSubtitle(path: String, playbackId: Long?): Boolean =
    withContext(Dispatchers.Main.immediate) {
        if (playbackId == null || playbackReplaced(playbackId, onScreenSession())) return@withContext false
        activePlayerSrtPath = ForPlayback(playbackId, path)
        true
    }

/** Runs [open], which leaves the player, only once [lookup] has found something. */
internal suspend fun <T : Any> openOnlyOnMatch(
    lookup: suspend () -> T?,
    stillPlaying: () -> Boolean,
    open: (T) -> Unit,
    reject: () -> Unit,
    onError: () -> Unit = reject
) {
    var failed = false
    val match = try {
        lookup()
    } catch (te: TimeoutCancellationException) {
        failed = true
        null
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        failed = true
        null
    }
    if (!stillPlaying()) return
    when {
        failed -> onError()
        match != null -> open(match)
        else -> reject()
    }
}

/** The result whose title is, or starts with, what was asked for. */
internal fun voiceTitleMatch(query: String, results: List<MediaItemMeta>): MediaItemMeta? {
    val wanted = normalizeTitleForCloudMatch(query)
    if (wanted.isEmpty()) return null
    return results.firstOrNull { normalizeTitleForCloudMatch(it.title) == wanted }
        ?: results.firstOrNull()?.takeIf { normalizeTitleForCloudMatch(it.title).startsWith(wanted) }
}

private fun HubViewModel.executeVoicePlayTitle(query: String) {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return
    searchJob?.cancel(); searchSession.replay = { searchManual(trimmed) } // a language reload shows this query, never an older one
    resetSearchPagination() // a late page-2 of the previous query must not append onto this one
    // awaiting() also resets page/hasMore/isLoadingMore: the cancelled page job never clears its own spinner
    _searchState.update { it.awaiting(trimmed) }
    showToast(quoting(R.string.home_toast_finding, R.string.kids_list_finding, trimmed))
    val trace = newVoiceSearch(trimmed); val viewer = viewerStamp()
    searchJob = scope.launch {
        try {
            val results = listable(tmdbClient.searchMulti(trimmed, kidsMode = _activeProfile.value.isKids)); if (!viewer.isCurrent()) return@launch
            _searchState.update { it.copy(results = results, resultsQuery = trimmed, isSearching = false) }
            logSearch(trace, results.size)
            val normQuery = normalizeTitleForCloudMatch(trimmed)
            val clearTopMatch = when {
                results.isEmpty() -> null
                results.size == 1 -> results.first()
                else -> results.firstOrNull { normalizeTitleForCloudMatch(it.title) == normQuery }
                    ?: results.firstOrNull()?.takeIf {
                        normalizeTitleForCloudMatch(it.title).startsWith(normQuery)
                    }
            }
            if (clearTopMatch != null) {
                showToast(str(R.string.home_toast_playing, clearTopMatch.title))
                smartPlay(clearTopMatch)
            } else if (results.isNotEmpty()) {
                showToast(quoting(R.string.home_toast_showing_results, R.string.kids_list_results, trimmed))
            } else {
                showToast(neutralVoiceRefusal() ?: str(R.string.home_toast_no_results, trimmed))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            _searchState.updateFor(viewer) {
                it.copy(isSearching = false, errorMessage = errorText(e, R.string.home_error_search))
            }
        }
    }
}

/** [backgrounded]: we were paused, which Google's recognizer screen does just by opening. */
internal fun HubViewModel.dismissVoiceImpl(backgrounded: Boolean = false) {
    if (backgrounded) {
        // Google's recognizer screen keeps its attempt alive: leave openAiSttFailed and the controller alone
        if (voiceAttempts.current?.screenShown == true) return
        voiceAttempts.endForBackground("cancelled")
    } else {
        voiceAttempts.end("cancelled")
    }
    openAiSttFailed = false
    voiceAudioCapture.stop()
    voiceTranscriptJob?.cancel()
    _voiceAmplitude.value = 0f
    voiceController.reset()
}

/** Drops every voice request still being heard or looked up; answer cards already shown stay. */
internal fun HubViewModel.cancelPendingVoiceLookups() {
    voiceAttempts.end("cancelled") // its job and mic; a system screen result still to come is dropped
    cancelVoiceWork(listOf(searchJob, voiceTranscriptJob), voiceController.state.value) {
        voiceAudioCapture.stop()
        _voiceAmplitude.value = 0f
        voiceController.reset()
    }
    _searchState.update { it.copy(isSearching = false) } // a cancelled search never clears its own spinner
}

internal fun cancelVoiceWork(jobs: List<Job?>, state: VoiceSessionState, abandonSession: () -> Unit) {
    jobs.forEach { it?.cancel() }
    if (state is VoiceSessionState.Listening || state is VoiceSessionState.Processing) abandonSession()
}

/**
 * Hands [answer] to [handle] unless it is out of date. An overtaken request touches nothing; an answer
 * for a playback that is gone only clears its own state.
 */
internal fun deliverVoiceAnswer(
    answer: VoiceSessionState,
    playbackGone: Boolean,
    controller: VoiceSessionController,
    handle: (VoiceSessionState) -> Unit
) {
    if (answer == VoiceSessionState.Superseded) return
    if (playbackGone) {
        if (controller.state.value == answer) controller.reset()
        return
    }
    handle(answer)
}

internal fun HubViewModel.selectDisambiguationCandidateImpl(index: Int) {
    val next = voiceController.selectCandidate(index)
    handleVoiceResolution(next)
}

internal fun HubViewModel.selectSceneCandidateImpl(candidate: SceneCandidate) {
    offerSceneSeek(candidate.timestampSec)
    voiceController.reset()
}

internal fun HubViewModel.consumePendingSceneSeekImpl() {
    _pendingSceneSeekSec.value = null
}

internal fun HubViewModel.triggerPendingSceneJumpIfNeededImpl(
    session: HubPlaybackSession,
    durationSec: Double,
    chapters: List<MediaChapter>
) {
    val query = session.pendingSceneQuery?.takeIf { it.isNotBlank() } ?: return
    val meta = session.meta ?: return
    activePlayerChapters = chapters
    // Main-only and synchronous (composition calls it), so the check and the store cannot be split.
    val ownSrt = playerSubtitlePath(session.playbackId) ?: session.subtitleSrtFilePath
    if (!isPlaybackReplaced(session.playbackId)) activePlayerSrtPath = ownSrt?.let { ForPlayback(session.playbackId, it) }
    sceneJumpJob?.cancel()
    val viewer = viewerStamp()
    sceneJumpJob = scope.launch {
        jumpToPendingScene(
            fetchSubtitle = {
                if (playerSubtitlePath(session.playbackId).isNullOrBlank() &&SceneJumpResolver.filterNamedChapters(chapters).isEmpty()) {
                    try {
                        withTimeoutOrNull(4_500L) {
                            autoFetchPreferredSubtitle(session, "en")
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                }
            },
            findScene = {
                val candidates = voiceDelegate.resolveSceneInActiveMovie(
                    sceneQuery = query,
                    activeMovie = ActiveMovieContext(
                        title = meta.title,
                        year = meta.year,
                        tmdbId = meta.tmdbId,
                        durationSec = durationSec,
                        mediaType = if (meta.isTv) MediaKind.TV else MediaKind.MOVIE,
                        season = session.season,
                        episode = session.episode
                    )
                )
                selectBestSceneCandidate(candidates)
            },
            // The jump and its message belong to whoever asked for the scene.
            stillPlaying = { viewer.isCurrent() && !playbackReplaced(session.playbackId, onScreenSession()) },
            land = { best ->
                offerSceneSeek(best.timestampSec)
                showToast(str(R.string.home_toast_jumped, best.label))
            }
        )
    }
}

internal suspend fun HubViewModel.processVoiceTranscript(transcript: String, activeMovie: ActiveMovieContext?, submitted: SearchTrace? = null) {
    val boundTo = onScreenSession()?.playbackId
    val playerLive = livePlayerBridge != null || onScreenSession() != null
    val startedNs = System.nanoTime(); val viewer = viewerStamp()
    val nextState = answerForAsker({ _activeProfile.value.id }, { voiceController.handleTranscript(transcript, activeMovie, playerLive) }) { asker, answer ->
        if (viewer.isCurrent()) completeSmartBrainSearch(asker, submitted, transcript, startedNs, answer) }
    deliverVoiceAnswer(
        answer = nextState,
        playbackGone = !viewer.isCurrent() || playbackReplaced(boundTo, onScreenSession()),
        controller = voiceController,
        handle = { handleVoiceResolution(it) }
    )
}

private fun HubViewModel.handleVoiceResolution(state: VoiceSessionState) {
    when (state) {
        is VoiceSessionState.ResolvedPlay -> {
            val c = state.candidate
            val meta = MediaItemMeta(
                tmdbId = c.tmdbId,
                mediaType = if (c.mediaType == MediaKind.TV) "tv" else "movie",
                title = c.title,
                year = c.year,
                overview = c.overview,
                posterPath = c.posterUrl
            )
            voiceController.reset()
            smartPlay(
                meta = meta,
                pendingSceneQuery = state.sceneQuery,
                forceInstant = !state.sceneQuery.isNullOrBlank()
            )
        }
        is VoiceSessionState.ResolvedRecommendations -> {
            val items = listed(state.results.map { it.toMediaItemMeta() })
            voiceController.reset()
            navigateTo(
                HubRoute.PosterGrid(
                    title = quoting(R.string.home_similar_to, R.string.viewer_more_like_this, state.referenceTitle),
                    subtitle = buildFilterSummary(state.filters),
                    items = items,
                    referenceTitle = state.referenceTitle.takeUnless { _activeProfile.value.isKids }
                )
            )
        }
        is VoiceSessionState.ResolvedCuratedList -> {
            val inCloud = lastCuratedInCloudKeys
            val items = listed(state.items)
            voiceController.reset()
            navigateTo(
                HubRoute.PosterGrid(
                    title = curatedHeading(state.heading),
                    subtitle = curatedSubtitle(items, inCloud, state.onlyInCloud),
                    items = items,
                    inCloudKeys = inCloud
                )
            )
        }
        is VoiceSessionState.ResolvedDiscovery -> {
            val items = listed(state.results.map { it.toMediaItemMeta() })
            val provider = StreamingProvider.fromName(state.providerName)
            voiceController.reset()
            navigateTo(
                HubRoute.PosterGrid(
                    title = str(R.string.home_provider_picks, provider?.let { providerName(it) } ?: state.providerName),
                    subtitle = joinMeta(
                        listOfNotNull(
                            state.genre,
                            state.minYear?.let { "$it+" },
                            state.maxYear?.let { "≤$it" },
                            state.originalLanguage?.uppercase(),
                            state.maxRuntimeMin?.let { str(R.string.home_filter_under_min, it) }
                        ),
                        metaLang()
                    ).ifBlank { str(R.string.home_press_ok_smart_play) },
                    items = items,
                    providerFilter = provider
                )
            )
        }
        is VoiceSessionState.ResolvedSceneJump -> {
            val top = state.candidates.firstOrNull()
            if (state.candidates.size == 1 && top != null && top.confidence >= 0.80) {
                offerSceneSeek(top.timestampSec)
                showToast(str(R.string.home_toast_jumping, top.label, formatSecondsClock(top.timestampSec)))
                voiceController.reset()
            }
        }
        is VoiceSessionState.ResolvedRecap -> {
            // Rendered directly in VoiceOverlay as a 3-bullet spoiler-free glass card.
        }
        is VoiceSessionState.ResolvedMovieAnswer -> {
            // Rendered directly in VoiceOverlay as a Zero-Spoiler Answer Card.
        }
        else -> Unit
    }
}

private fun HubViewModel.curatedSubtitle(items: List<MediaItemMeta>, inCloud: Set<String>, onlyInCloud: Boolean): String =
    curatedSubtitleText(
        items, inCloud, onlyInCloud, listSeparator(metaLang()),
        titleCount = { plural(R.plurals.home_title_count, it) },
        inCloudCount = { str(R.string.home_in_rd_cloud, it) },
        noneInCloud = { str(R.string.home_none_in_rd_cloud) }
    )

private fun HubViewModel.buildFilterSummary(filters: RecommendationFilters): String =
    joinMeta(
        listOfNotNull(
            filters.genre,
            filters.minYear?.let { "$it+" },
            filters.maxYear?.let { "≤$it" },
            filters.originalLanguage?.uppercase(),
            filters.maxRuntimeMin?.let { str(R.string.home_filter_under_min, it) },
            filters.providerName?.let { name -> StreamingProvider.fromName(name)?.let { providerName(it) } ?: name }
        ),
        metaLang()
    ).ifBlank { str(R.string.home_follow_up_hint) }

internal fun MediaItemMeta.toVoiceCandidate(
    popularityRank: Double,
    typeLabel: String = if (isTv) "TV Series" else "Movie",
    lang: LabelLang = LabelLang.EN
): VoiceMediaCandidate =
    VoiceMediaCandidate(
        tmdbId = tmdbId,
        title = title,
        year = year,
        mediaType = if (isTv) MediaKind.TV else MediaKind.MOVIE,
        isAnimated = genres.any { it.equals("Animation", ignoreCase = true) },
        posterUrl = posterUrl("w342"),
        overview = overview,
        popularity = (rating * 10.0) + popularityRank,
        voteCount = if (rating > 0.0) 100 else 10,
        subtitle = joinMeta(listOfNotNull(year?.toString(), typeLabel), lang)
    )

internal fun VoiceMediaCandidate.toMediaItemMeta(): MediaItemMeta =
    MediaItemMeta(
        tmdbId = tmdbId,
        mediaType = if (mediaType == MediaKind.TV) "tv" else "movie",
        title = title,
        year = year,
        overview = overview,
        posterPath = posterUrl
    )

private val NATURAL_LANGUAGE_PATTERNS: List<Regex> = listOf(
    Regex("^(show me|find me|give me|recommend|suggest|catch me up|explain|jump to|skip to)\\b"),
    Regex("^play\\b.+\\b(and jump|and go|and skip|scene|from|with)\\b"),
    Regex("\\b(all the|parts of|along with|movies like|shows like|films like|similar to|in my cloud|catch me up)\\b"),
    Regex("\\bwhat\\b.+\\bdo i have\\b"),
    Regex("\\bbest\\b.+\\b(from|minute|min|under|movies|shows|thrillers|comedies|sci-fi|action|horror|drama)\\b")
)


/**
 * Deterministically selects the #1 highest-confidence [SceneCandidate] for hands-free auto-jump.
 *
 * Tie-breaking order when confidence scores are equal:
 * 1. Grounded source priority: [SceneSource.CHAPTER] > [SceneSource.SUBTITLE] > [SceneSource.ESTIMATE].
 * 2. Earlier timestamp (`timestampSec` ascending) for deterministic landing.
 */
fun selectBestSceneCandidate(candidates: List<SceneCandidate>): SceneCandidate? {
    if (candidates.isEmpty()) return null
    return candidates.minWithOrNull(
        compareByDescending<SceneCandidate> { it.confidence }
            .thenBy { sceneSourcePriority(it.source) }
            .thenBy { it.timestampSec }
    )
}

/** What to do with one recognized utterance. */
internal sealed interface TranscriptRoute {
    data class Command(val command: LocalVoiceCommand) : TranscriptRoute
    data class Search(val query: String, val toastLabel: String) : TranscriptRoute
    data object SmartBrain : TranscriptRoute
    data object Drop : TranscriptRoute
}

/**
 * On-device commands win, then direct search routing; only what is left goes to OpenAI. With
 * [openAiUsable] false (no key, or it just failed) nothing is ever sent there.
 */
internal fun planTranscriptRoute(
    transcript: String,
    hasLivePlayer: Boolean,
    isInPlayer: Boolean,
    isOnSearchScreen: Boolean,
    openAiUsable: Boolean,
    hasTmdbKey: Boolean = false,
    lang: com.glassplayer.tv.hub.versions.LabelLang = com.glassplayer.tv.hub.versions.LabelLang.EN,
    followUp: Boolean = false
): TranscriptRoute {
    LocalVoiceCommandParser.parse(transcript, hasLivePlayer || isInPlayer, openAiUsable)?.let {
        return TranscriptRoute.Command(it)
    }
    // A plain title is a TMDB search, not an AI call. A follow-up ("the second one") is never a title.
    val overPlayer = hasLivePlayer || isInPlayer
    if (openAiUsable && hasTmdbKey && !followUp && !overPlayer) {
        val clean = transcript.trim()
        if (planCatalogSearch(clean, hasTmdbKey) !is CatalogSearchPlan.Genre) {
            simpleTitleQuery(clean)?.let { title -> return TranscriptRoute.Search(title, title) }
        }
    }
    resolveVoiceSearchRoute(transcript, isOnSearchScreen, isInPlayer, openAiUsable, lang)?.let { (query, label) ->
        return TranscriptRoute.Search(query, label)
    }
    // Discovery can filter this itself, so an OpenAI failure cannot lose it
    val clean = transcript.trim()
    if ((openAiUsable || !overPlayer) && planCatalogSearch(clean, hasTmdbKey) is CatalogSearchPlan.Genre) {
        // Over a player, the search command leaves it only once discovery has found something
        return if (overPlayer) {
            TranscriptRoute.Command(LocalVoiceCommand.SearchQuery(clean))
        } else {
            TranscriptRoute.Search(clean, clean)
        }
    }
    return if (openAiUsable) TranscriptRoute.SmartBrain else TranscriptRoute.Drop
}

/**
 * Pure-Kotlin voice transcript router for Search screen & explicit actor/director filmography queries.
 *
 * Returns `(submitQuery, toastLabel)` when the spoken transcript should route directly through
 * `HubViewModel.submitSearch` (and `TmdbClient.parsePersonQuery`), or `null` when it should continue
 * to the OpenAI Smart Brain (`VoiceSessionController`).
 */
fun resolveVoiceSearchRoute(
    transcript: String,
    isOnSearchScreen: Boolean,
    isInPlayer: Boolean,
    hasOpenAiKey: Boolean,
    lang: com.glassplayer.tv.hub.versions.LabelLang = com.glassplayer.tv.hub.versions.LabelLang.EN
): Pair<String, String>? {
    val clean = transcript.trim()
    if (clean.isEmpty()) return null
    val parsedPerson = TmdbClient.parsePersonQuery(clean)
    if (parsedPerson.isExplicitPersonIntent && !isInPlayer) {
        val toastLabel = listOfNotNull(
            parsedPerson.personName.takeIf { it.isNotBlank() },
            parsedPerson.timeframeLabel
        ).let { joinMeta(it, lang) }.ifBlank { clean }
        return clean to toastLabel
    }
    if (isOnSearchScreen) {
        val query = if (hasOpenAiKey && isNaturalLanguageVoiceQuery(clean)) {
            clean
        } else {
            LocalVoiceCommandParser.extractSearchQuery(clean).ifEmpty { clean }
        }
        return query to query
    }
    return null
}

/**
 * Pure-Kotlin classifier that distinguishes natural-language AI requests
 * (e.g. "show me the hobbit movies along with lord of the rings", "all the parts of dune",
 * "movies like interstellar") from short literal title lookups ("Interstellar", "Dune Part Two").
 */
fun isNaturalLanguageVoiceQuery(query: String): Boolean {
    val normalized = query.trim().lowercase().replace(Regex("\\s+"), " ")
    if (normalized.isEmpty()) return false
    if (NATURAL_LANGUAGE_PATTERNS.any { it.containsMatchIn(normalized) }) return true
    val words = normalized.split(' ')
    return words.size >= 5
}
