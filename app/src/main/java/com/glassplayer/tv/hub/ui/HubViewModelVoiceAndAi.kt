package com.glassplayer.tv.hub.ui

import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.glassplayer.tv.MediaChapter
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.*
import com.glassplayer.tv.hub.voice.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import java.io.File

internal fun HubViewModel.createVoiceHubDelegate(): VoiceHubDelegate = object : VoiceHubDelegate {
    override suspend fun searchTitles(
        query: String,
        mediaType: MediaKind,
        yearHint: Int?,
        animatedHint: Boolean?
    ): List<VoiceMediaCandidate> {
        val raw = runCatching { tmdbClient.searchMulti(query, kidsMode = _activeProfile.value.isKids) }.getOrDefault(emptyList())
        val filtered = when (mediaType) {
            MediaKind.MOVIE -> raw.filter { it.isMovie }.ifEmpty { raw }
            MediaKind.TV -> raw.filter { it.isTv }.ifEmpty { raw }
            MediaKind.ANY -> raw
        }
        return filtered.mapIndexed { idx, item ->
            item.toVoiceCandidate(popularityRank = (filtered.size - idx).toDouble(), typeLabel = str(if (item.isTv) R.string.home_type_series else R.string.home_type_movie))
        }
    }

    override suspend fun findSimilar(
        referenceTitle: String,
        filters: RecommendationFilters,
        curatedTitles: List<String>
    ): List<VoiceMediaCandidate> {
        val collected = LinkedHashMap<Int, MediaItemMeta>()
        val refMatch = runCatching { tmdbClient.searchMulti(referenceTitle).firstOrNull() }.getOrNull()
        if (refMatch != null) {
            val details = runCatching {
                if (refMatch.isTv) tmdbClient.tvDetails(refMatch.tmdbId, keyStore.getWatchRegion())
                else tmdbClient.movieDetails(refMatch.tmdbId, keyStore.getWatchRegion())
            }.getOrNull()
            details?.recommendations?.forEach { collected[it.tmdbId] = it }
            details?.similar?.forEach { collected.putIfAbsent(it.tmdbId, it) }
        }
        val curatedHits = coroutineScope {
            curatedTitles.take(8).map { title ->
                async(Dispatchers.IO) {
                    runCatching { tmdbClient.searchMulti(title).firstOrNull() }.getOrNull()
                }
            }.awaitAll()
        }
        curatedHits.filterNotNull().forEach { hit ->
            collected.putIfAbsent(hit.tmdbId, hit)
        }
        val filtered = collected.values.filter { item ->
            (filters.minYear == null || (item.year ?: 9999) >= filters.minYear) &&
                (filters.maxYear == null || (item.year ?: 0) <= filters.maxYear) &&
                (filters.maxRuntimeMin == null || (item.runtimeMin ?: 0) <= filters.maxRuntimeMin) &&
                (filters.animatedHint == null || item.genres.any { GenreNames.canonical(it).equals("Animation", true) } == filters.animatedHint) &&
                (filters.genre.isNullOrBlank() || item.genres.any { it.contains(filters.genre, true) || GenreNames.canonical(it).contains(filters.genre, true) })
        }.ifEmpty { collected.values.toList() }

        return filtered.take(20).mapIndexed { idx, item ->
            item.toVoiceCandidate(popularityRank = (20 - idx).toDouble(), typeLabel = str(if (item.isTv) R.string.home_type_series else R.string.home_type_movie))
        }
    }

    override suspend fun resolveCuratedList(
        heading: String,
        titles: List<CuratedTitleQuery>,
        onlyInCloud: Boolean
    ): List<MediaItemMeta> = coroutineScope {
        val isKids = _activeProfile.value.isKids
        val torrentsDeferred = async(Dispatchers.IO) {
            if (keyStore.getCredentials().hasAnyDebridAuth) {
                runCatching { activeDebridProvider.getTorrents(limit = 200) }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
        }
        val resolvedDeferreds = titles.take(16).map { query ->
            async(Dispatchers.IO) {
                val raw = runCatching {
                    tmdbClient.searchMulti(query.title, kidsMode = isKids)
                }.getOrDefault(emptyList())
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
        }
        val ordered = LinkedHashMap<String, MediaItemMeta>()
        resolvedDeferreds.awaitAll().filterNotNull().forEach { meta ->
            ordered.putIfAbsent("${meta.mediaType}:${meta.tmdbId}", meta)
        }
        val resolvedList = ordered.values.toList()
        val torrents = torrentsDeferred.await()
        val cloudKeys = matchMediaItemsInCloud(resolvedList, torrents)
        lastCuratedInCloudKeys = cloudKeys
        if (onlyInCloud && cloudKeys.isNotEmpty()) {
            resolvedList.filter { "${it.mediaType}:${it.tmdbId}" in cloudKeys }
        } else {
            resolvedList
        }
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
        val items = runCatching {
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
        }.getOrDefault(emptyList())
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
        val match = runCatching { tmdbClient.searchMulti(title).firstOrNull() }.getOrNull()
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
        val durationMs = ((activeMovie.durationSec ?: 0.0) * 1000.0).toLong()
        val srtPath = activePlayerSrtPath
        val preferredLang = com.glassplayer.tv.hub.data.providerSubtitleLang(keyStore.getPreferredSubtitleLang())
        return sceneJumpResolver.resolve(
            movieTitle = activeMovie.title,
            year = activeMovie.year,
            tmdbId = activeMovie.tmdbId,
            sceneQuery = sceneQuery,
            durationMs = durationMs,
            chapters = activePlayerChapters,
            season = activeMovie.season,
            episode = activeMovie.episode,
            srtProvider = {
                val existing = srtPath?.let { File(it) }?.takeIf { it.exists() }
                if (existing != null) {
                    runCatching { existing.readText(Charsets.UTF_8) }.getOrNull()
                } else {
                    val downloaded = runCatching {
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
                        activePlayerSrtPath = file.absolutePath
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
        val movie = activeMovie ?: return null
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
            _whatDidTheySayNonce.update { it + 1 }
            return true
        }
        return false
    }
}

internal fun HubViewModel.requestRecapImpl(
    title: String,
    mediaType: String,
    season: Int? = null,
    episode: Int? = null,
    overview: String? = null
) {
    recapJob?.cancel()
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
        )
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
    explainEndingJob?.cancel()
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
        )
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
                val title = session.meta?.title?.takeIf { it.isNotBlank() } ?: session.request.title
                val generated = openAiClient.generateAiChapters(title, compactTranscript, durationSec).getOrThrow()
                generated.mapIndexed { idx, ch ->
                    MediaChapter(
                        index = idx,
                        title = ch.title,
                        timeSec = ch.startSec
                    )
                }
            }
            _aiChapters.value = chapters
            if (chapters.isNotEmpty()) {
                showToast(str(R.string.home_toast_chapters_ready, chapters.size))
            } else {
                showToast(str(R.string.home_toast_chapters_none))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            showToast(errorText(e, R.string.home_toast_chapters_failed))
        } finally {
            _isGeneratingAiChapters.value = false
        }
    }
}


internal fun HubViewModel.refreshTasteDnaAsync(creds: HubCredentials) {
    if (!creds.hasOpenAiKey || !creds.hasTmdbKey) return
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
            .distinctBy { "${it.mediaType}:${it.tmdbId}" }

        if (resolved.isNotEmpty() && isActive && profileGeneration.get() == gen) {
            withContext(Dispatchers.Main.immediate) {
                if (profileGeneration.get() != gen) return@withContext
                lastTasteDnaProfileId = profileId
                _tasteDnaTitle.value = dna.rowTitle
                _tasteDnaItems.value = com.glassplayer.tv.hub.policy.admit(resolved, _activeProfile.value, com.glassplayer.tv.hub.policy.AdmitSource.RAW)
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
            val title = meta?.title?.takeIf { it.isNotBlank() } ?: session.request.title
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
        ?: activePlayerSrtPath
        ?: playerRoute?.session?.subtitleSrtFilePath
    return Triple(resolvedMovie, resolvedChapters, resolvedSrt)
}

fun HubViewModel.startVoiceCapture(
    activeMovie: ActiveMovieContext? = null,
    chapters: List<MediaChapter> = emptyList(),
    srtPath: String? = null
) {
    val (resolvedMovie, resolvedChapters, resolvedSrt) = resolveLiveVoiceContext(activeMovie, chapters, srtPath)
    lastVoiceMovieContext = resolvedMovie
    if (resolvedMovie == null) {
        activePlayerChapters = emptyList()
    } else if (resolvedChapters.isNotEmpty()) {
        activePlayerChapters = resolvedChapters
    }
    if (resolvedSrt != null) activePlayerSrtPath = resolvedSrt

    supersedeSearchRequest()
    voiceCaptureJob?.cancel()
    voiceTranscriptJob?.cancel()
    openAiSttFailed = false

    if (!openAiUsable()) {
        launchHeadlessSpeechFallback()
        return
    }

    voiceController.startListening()
    _voiceAmplitude.value = 0.1f

    voiceCaptureJob = scope.launch {
        val captureResult = voiceAudioCapture.capture { rms ->
            val normalized = ((rms / 4500.0).toFloat()).coerceIn(0.08f, 1f)
            _voiceAmplitude.value = normalized
        }
        _voiceAmplitude.value = 0f

        when (captureResult) {
            is VoiceAudioCapture.CaptureResult.AudioWav -> {
                FlightRecorder.system(
                    "voice_stt_openai",
                    "wavBytes=${captureResult.wavBytes.size} durMs=${captureResult.durationMs} peakRms=${captureResult.peakRms.toInt()}"
                )
                val sttKey = keyStore.getCredentials().openAiApiKey.orEmpty()
                val outcome = transcribeWithKey(sttKey, openAiKeyRejection) { key ->
                    openAiClient.transcribeAudio(captureResult.wavBytes, apiKey = key)
                }
                val transcript = when (outcome) {
                    is SttOutcome.Transcript -> outcome.text
                    is SttOutcome.UseSystemRecognizer -> {
                        FlightRecorder.error(FlightRecorder.Category.NETWORK, "voice_stt_openai_failed", "fallback=system", outcome.cause)
                        showToast(str(R.string.home_toast_openai_voice_fallback))
                        openAiSttFailed = true
                        voiceController.reset()
                        _speechFallbackNonce.update { it + 1 }
                        return@launch
                    }
                    is SttOutcome.Failed -> {
                        FlightRecorder.error(FlightRecorder.Category.NETWORK, "voice_stt_openai_failed", "", outcome.cause)
                        showToast(errorText(outcome.cause, R.string.home_toast_transcribe_failed))
                        voiceController.reset()
                        return@launch
                    }
                }
                dispatchVoiceTranscript(transcript, resolvedMovie, openAiUsable = true)
            }
            is VoiceAudioCapture.CaptureResult.FallbackToSpeechRecognizer -> {
                FlightRecorder.system("voice_stt_fallback", captureResult.reason, FlightRecorder.Level.WARN)
                voiceController.reset()
                _speechFallbackNonce.update { it + 1 }
            }
            is VoiceAudioCapture.CaptureResult.Failed -> {
                showToast(str(R.string.home_speech_not_caught))
                voiceController.reset()
            }
        }
    }
}


private fun HubViewModel.launchHeadlessSpeechFallback() {
    // Headless Android SpeechRecognizer fallback with generous 3s silence patience so our
    // Minimal Glass VoiceOverlay stays clean (zero white Google Katniss box).
    scope.launch(Dispatchers.Main.immediate) {
        destroyAndroidSpeechRecognizer()
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            _speechFallbackNonce.update { it + 1 }
            return@launch
        }
        val recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull()
        if (recognizer == null) {
            _speechFallbackNonce.update { it + 1 }
            return@launch
        }
        androidSpeechRecognizer = recognizer
        voiceController.startListening()
        _voiceAmplitude.value = 0.15f
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                _voiceAmplitude.value = 0.25f
            }
            override fun onBeginningOfSpeech() {
                _voiceAmplitude.value = 0.45f
            }
            override fun onRmsChanged(rmsdB: Float) {
                _voiceAmplitude.value = ((rmsdB + 2f) / 12f).coerceIn(0.08f, 1f)
            }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() {
                _voiceAmplitude.value = 0f
            }
            override fun onError(error: Int) {
                destroyAndroidSpeechRecognizer()
                _voiceAmplitude.value = 0f
                if (error != SpeechRecognizer.ERROR_CLIENT) {
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> str(R.string.home_speech_nothing_heard)
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> str(R.string.home_speech_permission)
                        else -> str(R.string.home_speech_error, error)
                    }
                    showToast(msg)
                }
                voiceController.reset()
            }
            override fun onResults(results: Bundle?) {
                val transcript = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                destroyAndroidSpeechRecognizer()
                _voiceAmplitude.value = 0f
                if (transcript.isNotBlank()) {
                    handleFallbackSpeechTranscript(transcript)
                } else {
                    showToast(str(R.string.home_speech_not_caught))
                    voiceController.reset()
                }
            }
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2_800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2_200L)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
        }
        runCatching { recognizer.startListening(intent) }.onFailure {
            destroyAndroidSpeechRecognizer()
            _voiceAmplitude.value = 0f
            voiceController.reset()
            _speechFallbackNonce.update { it + 1 }
        }
    }
}

internal fun HubViewModel.destroyAndroidSpeechRecognizer() {
    val current = androidSpeechRecognizer
    androidSpeechRecognizer = null
    if (current != null) {
        runCatching { current.cancel() }
        runCatching { current.destroy() }
    }
}

fun HubViewModel.retryVoiceCapture() {
    val hasOpenAiKey = openAiUsable()
    val isAndroidTv = appContext.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
    if (isAndroidTv && !hasOpenAiKey) {
        supersedeSearchRequest()
        voiceAudioCapture.stop()
        voiceCaptureJob?.cancel()
        scope.launch(Dispatchers.Main.immediate) { destroyAndroidSpeechRecognizer() }
        _voiceAmplitude.value = 0f
        voiceController.reset()
        _speechFallbackNonce.update { it + 1 }
        return
    }
    startVoiceCapture(
        activeMovie = lastVoiceMovieContext,
        chapters = activePlayerChapters,
        srtPath = activePlayerSrtPath
    )
}

/** A new capture overtakes the pending search or Smart Brain request, so it cannot start playback later. */
private fun HubViewModel.supersedeSearchRequest() {
    searchJob = supersede(searchJob)
    // A cancelled search never clears its own spinner
    _searchState.update { it.copy(isSearching = false) }
}

/** Cancels [job]; returns the new value for the field that held it. */
internal fun supersede(job: Job?): Job? {
    job?.cancel()
    return null
}

internal fun HubViewModel.stopVoiceCaptureImpl() {
    voiceAudioCapture.stop()
    scope.launch(Dispatchers.Main.immediate) {
        runCatching { androidSpeechRecognizer?.stopListening() }
    }
}

fun HubViewModel.handleFallbackSpeechTranscript(
    transcript: String,
    activeMovie: ActiveMovieContext? = null,
    chapters: List<MediaChapter> = emptyList()
) {
    val (resolvedMovie, resolvedChapters, resolvedSrt) = resolveLiveVoiceContext(
        activeMovie ?: lastVoiceMovieContext,
        chapters,
        activePlayerSrtPath
    )
    if (resolvedChapters.isNotEmpty()) activePlayerChapters = resolvedChapters
    if (resolvedSrt != null) activePlayerSrtPath = resolvedSrt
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
        hasTmdbKey = keyStore.getCredentials().hasTmdbKey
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
            showToast(str(R.string.home_toast_searching, plan.toastLabel))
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
                _whatDidTheySayNonce.update { it + 1 }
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
                showToast(str(R.string.home_toast_searching, cmd.query))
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
                        voiceTitleMatch(cmd.query, results)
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
    val boundTo = onScreenSession()?.playbackId
    searchJob = scope.launch {
        openOnlyOnMatch(
            lookup = lookup,
            stillPlaying = { onScreenSession() != null && !playbackReplaced(boundTo, onScreenSession()) },
            open = open,
            reject = { showToast(str(R.string.home_toast_command_unsupported)) }
        )
    }
}

private fun HubViewModel.onScreenSession(): HubPlaybackSession? =
    (_currentRoute.value as? HubRoute.Player)?.session

/** Runs [open], which leaves the player, only once [lookup] has found something. */
internal suspend fun <T : Any> openOnlyOnMatch(
    lookup: suspend () -> T?,
    stillPlaying: () -> Boolean,
    open: (T) -> Unit,
    reject: () -> Unit
) {
    val match = try {
        lookup()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        null
    }
    if (!stillPlaying()) return
    if (match != null) open(match) else reject()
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
    searchJob?.cancel()
    _searchState.update {
        it.copy(query = trimmed, activeChip = null, personSummary = null, isSearching = true, errorMessage = null)
    }
    showToast(str(R.string.home_toast_finding, trimmed))
    val trace = newVoiceSearch(trimmed)
    searchJob = scope.launch {
        try {
            val results = tmdbClient.searchMulti(trimmed, kidsMode = _activeProfile.value.isKids)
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
                showToast(str(R.string.home_toast_showing_results, trimmed))
            } else {
                showToast(str(R.string.home_toast_no_results, trimmed))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            _searchState.update {
                it.copy(isSearching = false, errorMessage = errorText(e, R.string.home_error_search))
            }
        }
    }
}

internal fun HubViewModel.dismissVoiceImpl() {
    openAiSttFailed = false
    voiceAudioCapture.stop()
    voiceCaptureJob?.cancel()
    voiceTranscriptJob?.cancel()
    scope.launch(Dispatchers.Main.immediate) { destroyAndroidSpeechRecognizer() }
    _voiceAmplitude.value = 0f
    voiceController.reset()
}

/** Drops every voice request still being heard or looked up; answer cards already shown stay. */
internal fun HubViewModel.cancelPendingVoiceLookups() {
    cancelVoiceWork(listOf(searchJob, voiceCaptureJob, voiceTranscriptJob), voiceController.state.value) {
        voiceAudioCapture.stop()
        scope.launch(Dispatchers.Main.immediate) { destroyAndroidSpeechRecognizer() }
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
    _pendingSceneSeekSec.value = candidate.timestampSec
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
    activePlayerSrtPath = session.subtitleSrtFilePath
    sceneJumpJob?.cancel()
    sceneJumpJob = scope.launch {
        if (activePlayerSrtPath.isNullOrBlank() && SceneJumpResolver.filterNamedChapters(chapters).isEmpty()) {
            val fetched = try {
                withTimeoutOrNull(4_500L) {
                    autoFetchPreferredSubtitle(session, "en")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (fetched != null && fetched.exists() && fetched.length() > 0L) {
                activePlayerSrtPath = fetched.absolutePath
            }
        }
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
        val best = selectBestSceneCandidate(candidates)
        if (best != null) {
            _pendingSceneSeekSec.value = best.timestampSec
            showToast(str(R.string.home_toast_jumped, best.label))
        }
    }
}

internal suspend fun HubViewModel.processVoiceTranscript(transcript: String, activeMovie: ActiveMovieContext?, submitted: SearchTrace? = null) {
    val boundTo = onScreenSession()?.playbackId
    val playerLive = livePlayerBridge != null || onScreenSession() != null
    val startedNs = System.nanoTime()
    val nextState = answerForAsker({ _activeProfile.value.id }, { voiceController.handleTranscript(transcript, activeMovie, playerLive) }) { asker, answer ->
        completeSmartBrainSearch(asker, submitted, transcript, startedNs, answer) }
    deliverVoiceAnswer(
        answer = nextState,
        playbackGone = playbackReplaced(boundTo, onScreenSession()),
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
            val items = state.results.map { it.toMediaItemMeta() }
            voiceController.reset()
            navigateTo(
                HubRoute.PosterGrid(
                    title = str(R.string.home_similar_to, state.referenceTitle),
                    subtitle = buildFilterSummary(state.filters),
                    items = items,
                    referenceTitle = state.referenceTitle
                )
            )
        }
        is VoiceSessionState.ResolvedCuratedList -> {
            val inCloud = lastCuratedInCloudKeys
            voiceController.reset()
            val cloudCount = state.items.count { "${it.mediaType}:${it.tmdbId}" in inCloud }
            val sub = buildString {
                append(plural(R.plurals.home_title_count, state.items.size))
                if (cloudCount > 0) append(" · ${str(R.string.home_in_rd_cloud, cloudCount)}")
                if (state.onlyInCloud && cloudCount == 0) append(" · ${str(R.string.home_none_in_rd_cloud)}")
            }
            navigateTo(
                HubRoute.PosterGrid(
                    title = state.heading,
                    subtitle = sub,
                    items = state.items,
                    inCloudKeys = inCloud
                )
            )
        }
        is VoiceSessionState.ResolvedDiscovery -> {
            val items = state.results.map { it.toMediaItemMeta() }
            val provider = StreamingProvider.fromName(state.providerName)
            voiceController.reset()
            navigateTo(
                HubRoute.PosterGrid(
                    title = str(R.string.home_provider_picks, provider?.let { providerName(it) } ?: state.providerName),
                    subtitle = listOfNotNull(
                        state.genre,
                        state.minYear?.let { "$it+" },
                        state.maxYear?.let { "≤$it" },
                        state.originalLanguage?.uppercase(),
                        state.maxRuntimeMin?.let { str(R.string.home_filter_under_min, it) }
                    ).joinToString(" · ").ifBlank { str(R.string.home_press_ok_smart_play) },
                    items = items,
                    providerFilter = provider
                )
            )
        }
        is VoiceSessionState.ResolvedSceneJump -> {
            val top = state.candidates.firstOrNull()
            if (state.candidates.size == 1 && top != null && top.confidence >= 0.80) {
                _pendingSceneSeekSec.value = top.timestampSec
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

private fun HubViewModel.buildFilterSummary(filters: RecommendationFilters): String =
    listOfNotNull(
        filters.genre,
        filters.minYear?.let { "$it+" },
        filters.maxYear?.let { "≤$it" },
        filters.originalLanguage?.uppercase(),
        filters.maxRuntimeMin?.let { str(R.string.home_filter_under_min, it) },
        filters.providerName?.let { name -> StreamingProvider.fromName(name)?.let { providerName(it) } ?: name }
    ).joinToString(" · ").ifBlank { str(R.string.home_follow_up_hint) }

internal fun MediaItemMeta.toVoiceCandidate(popularityRank: Double, typeLabel: String = if (isTv) "TV Series" else "Movie"): VoiceMediaCandidate =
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
        subtitle = listOfNotNull(year?.toString(), typeLabel).joinToString(" · ")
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

private fun sceneSourcePriority(source: SceneSource): Int = when (source) {
    SceneSource.CHAPTER -> 0
    SceneSource.SUBTITLE -> 1
    SceneSource.ESTIMATE -> 2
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
    hasTmdbKey: Boolean = false
): TranscriptRoute {
    LocalVoiceCommandParser.parse(transcript, hasLivePlayer || isInPlayer, openAiUsable)?.let {
        return TranscriptRoute.Command(it)
    }
    resolveVoiceSearchRoute(transcript, isOnSearchScreen, isInPlayer, openAiUsable)?.let { (query, label) ->
        return TranscriptRoute.Search(query, label)
    }
    // Discovery can filter this itself, so an OpenAI failure cannot lose it
    val clean = transcript.trim()
    val overPlayer = hasLivePlayer || isInPlayer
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
    hasOpenAiKey: Boolean
): Pair<String, String>? {
    val clean = transcript.trim()
    if (clean.isEmpty()) return null
    val parsedPerson = TmdbClient.parsePersonQuery(clean)
    if (parsedPerson.isExplicitPersonIntent && !isInPlayer) {
        val toastLabel = listOfNotNull(
            parsedPerson.personName.takeIf { it.isNotBlank() },
            parsedPerson.timeframeLabel
        ).joinToString(" · ").ifBlank { clean }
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

