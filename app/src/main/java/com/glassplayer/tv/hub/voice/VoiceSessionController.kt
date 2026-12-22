package com.glassplayer.tv.hub.voice

import com.glassplayer.tv.hub.data.MediaItemMeta
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Callback interface bridging [VoiceSessionController] to hub search/discovery/scene-jump services
 * without depending on concrete `hub.data` implementations.
 */
interface VoiceHubDelegate {
    suspend fun searchTitles(
        query: String,
        mediaType: MediaKind,
        yearHint: Int?,
        animatedHint: Boolean?
    ): List<VoiceMediaCandidate>

    suspend fun findSimilar(
        referenceTitle: String,
        filters: RecommendationFilters,
        curatedTitles: List<String>
    ): List<VoiceMediaCandidate>

    suspend fun discoverByProvider(
        providerName: String,
        genre: String?,
        maxRuntimeMin: Int?,
        minYear: Int?,
        mediaType: MediaKind
    ): List<VoiceMediaCandidate>

    suspend fun discoverWithConstraints(
        providerName: String,
        genre: String?,
        maxRuntimeMin: Int?,
        minYear: Int?,
        maxYear: Int?,
        originalLanguage: String?,
        mediaType: MediaKind
    ): List<VoiceMediaCandidate> = discoverByProvider(
        providerName = providerName,
        genre = genre,
        maxRuntimeMin = maxRuntimeMin,
        minYear = minYear,
        mediaType = mediaType
    )

    suspend fun resolveSceneInActiveMovie(
        sceneQuery: String,
        activeMovie: ActiveMovieContext
    ): List<SceneCandidate> = emptyList()

    suspend fun generateRecap(
        title: String,
        mediaType: MediaKind,
        season: Int?,
        episode: Int?
    ): List<String> = emptyList()

    suspend fun resolveCuratedList(
        heading: String,
        titles: List<CuratedTitleQuery>,
        onlyInCloud: Boolean
    ): List<MediaItemMeta> = emptyList()

    suspend fun answerMovieQuestionSoFar(
        question: String,
        activeMovie: ActiveMovieContext?
    ): VoiceSessionState.ResolvedMovieAnswer? = null

    suspend fun triggerWhatDidTheySay(): Boolean = false
}

/**
 * Multi-turn voice session state machine with a 30-second TTL and TMDB ambiguity gate.
 *
 * - Clear single winners auto-play immediately ([VoiceSessionState.ResolvedPlay]).
 * - Remakes, homonyms, or close title collisions (e.g. Moana 2016 Animated vs Moana 2026 Live-Action)
 *   open a 2–4 candidate [VoiceSessionState.Disambiguating] strip.
 * - Follow-up turns within 30 seconds ("No, the animated one", "the 2016 one", "the second one")
 *   resolve directly against the pending candidates without losing pending scene/provider hints.
 */
class VoiceSessionController(
    private val intentClient: VoiceIntentClient,
    private val delegate: VoiceHubDelegate,
    private val sessionTtlMs: Long = SESSION_TTL_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val words: () -> VoiceWords = { VoiceWords() }
) {
    private val _state = MutableStateFlow<VoiceSessionState>(VoiceSessionState.Idle)
    val state: StateFlow<VoiceSessionState> = _state.asStateFlow()

    private val stateLock = Any()
    private val generation = AtomicLong(0L)
    private val _history = mutableListOf<ConversationTurn>()
    val history: List<ConversationTurn> get() = synchronized(stateLock) { _history.toList() }

    private var lastInteractionMs: Long = 0L
    private var pendingDisambiguation: PendingDisambiguation? = null

    private data class PendingDisambiguation(
        val originalQuery: String,
        val candidates: List<VoiceMediaCandidate>,
        val sceneQuery: String?,
        val providerHint: String?
    )

    fun isSessionExpired(nowMs: Long = clockMs()): Boolean = synchronized(stateLock) {
        lastInteractionMs > 0L && (nowMs - lastInteractionMs) > sessionTtlMs
    }

    /** True while the session is still open, so the next utterance is a follow-up and never a new title. */
    val awaitingFollowUp: Boolean
        get() = synchronized(stateLock) {
            !isSessionExpired(clockMs()) && _history.isNotEmpty()
        }

    fun startListening() {
        synchronized(stateLock) {
            expireIfStale(clockMs())
            _state.value = VoiceSessionState.Listening()
        }
    }

    fun onMicLive() = synchronized(stateLock) { if (_state.value is VoiceSessionState.Listening) _state.value = VoiceSessionState.Listening(micLive = true) }
    fun fail(message: String) = synchronized(stateLock) { _state.value = VoiceSessionState.Error(message) }

    fun reset() {
        generation.incrementAndGet()
        synchronized(stateLock) {
            _history.clear()
            pendingDisambiguation = null
            lastInteractionMs = 0L
            _state.value = VoiceSessionState.Idle
        }
    }

    /** Directly surfaces pre-resolved scene candidates without re-running intent parsing. */
    fun presentSceneCandidates(sceneQuery: String, candidates: List<SceneCandidate>) {
        generation.incrementAndGet()
        synchronized(stateLock) {
            pendingDisambiguation = null
            lastInteractionMs = clockMs()
            _state.value = VoiceSessionState.ResolvedSceneJump(
                sceneQuery = sceneQuery,
                candidates = candidates
            )
        }
    }

    /**
     * Direct D-pad / OK selection on the Disambiguation Strip.
     */
    fun selectCandidate(index: Int): VoiceSessionState = synchronized(stateLock) {
        val pending = pendingDisambiguation
            ?: return VoiceSessionState.Error(words().noCandidates).also { _state.value = it }
        if (index !in pending.candidates.indices) {
            return VoiceSessionState.Error(words().badChoice).also { _state.value = it }
        }
        val winner = pending.candidates[index]
        pendingDisambiguation = null
        lastInteractionMs = clockMs()
        val resolved = VoiceSessionState.ResolvedPlay(
            candidate = winner,
            sceneQuery = pending.sceneQuery,
            providerHint = pending.providerHint
        )
        _state.value = resolved
        resolved
    }

    /**
     * Processes one spoken utterance, maintaining conversation history within [sessionTtlMs].
     * With [playerLive], a player control is never looked up or played as a title. Returns
     * [VoiceSessionState.Superseded] if a newer request or [reset] overtook this one.
     */
    suspend fun handleTranscript(
        transcript: String,
        activeMovieContext: ActiveMovieContext? = null,
        playerLive: Boolean = true
    ): VoiceSessionState {
        val myGen = generation.incrementAndGet()
        val cleanTranscript = transcript.trim()
        val now = clockMs()

        val snapshotHistory: List<ConversationTurn>
        val snapshotCandidates: List<VoiceMediaCandidate>
        synchronized(stateLock) {
            expireIfStale(now)
            if (cleanTranscript.isEmpty()) {
                val clarifying = VoiceSessionState.Clarifying(words().heardNothing, now + sessionTtlMs)
                _state.value = clarifying
                return clarifying
            }
            // Never a title: handled before intent parsing and any lookup
            if (playerLive && LocalVoiceCommandParser.isPlayerControlPhrase(cleanTranscript)) {
                val hint = VoiceSessionState.Clarifying(words().controlHint, now + sessionTtlMs)
                _state.value = hint
                return hint
            }
            _state.value = VoiceSessionState.Processing(cleanTranscript)
            lastInteractionMs = now
            appendTurn("user", cleanTranscript, now)
            snapshotHistory = _history.toList()
            snapshotCandidates = pendingDisambiguation?.candidates.orEmpty()
        }

        val intent = try {
            intentClient.parseIntent(
                transcript = cleanTranscript,
                conversationHistory = snapshotHistory,
                activeMovieContext = activeMovieContext,
                candidates = snapshotCandidates
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            if (generation.get() != myGen) return VoiceSessionState.Superseded
            // Graceful local fallback when OpenAI intent parsing fails (e.g. invalid key, rate limit,
            // or network outage): try local disambiguation or direct TMDB title lookup before failing.
            val fallbackState = try {
                if (snapshotCandidates.isNotEmpty()) {
                    handleDisambiguateChoice(
                        VoiceIntent.DisambiguateChoice(index = null, refinement = cleanTranscript),
                        cleanTranscript,
                        now
                    )
                } else {
                    val fallbackQuery = LocalVoiceCommandParser.extractSearchQuery(cleanTranscript)
                    if (fallbackQuery.isNotEmpty()) {
                        val candidateState = handlePlayTitle(
                            VoiceIntent.PlayTitle(query = fallbackQuery),
                            now,
                            myGen,
                            mayPlay = asksToPlay(cleanTranscript)
                        )
                        // A guess made without the intent model auto-plays only the title asked for
                        if (candidateState is VoiceSessionState.ResolvedPlay &&
                            isRequestedTitle(candidateState.candidate.title, fallbackQuery) ||
                            candidateState is VoiceSessionState.Disambiguating
                        ) {
                            candidateState
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            val resolved = fallbackState ?: VoiceSessionState.Error(words().requestFailed(e))
            synchronized(stateLock) {
                if (generation.get() != myGen) return VoiceSessionState.Superseded
                _state.value = resolved
            }
            return resolved
        }

        if (generation.get() != myGen) return VoiceSessionState.Superseded

        // The intent model can still turn a control into a title; stop it before any lookup
        if (playerLive && intent is VoiceIntent.PlayTitle &&
            LocalVoiceCommandParser.isPlayerControlPhrase(intent.query)
        ) {
            val hint = VoiceSessionState.Clarifying(words().controlHint, now + sessionTtlMs)
            synchronized(stateLock) {
                if (generation.get() != myGen) return VoiceSessionState.Superseded
                _state.value = hint
            }
            return hint
        }

        val nextState = try {
            when (intent) {
                is VoiceIntent.PlayTitle -> handlePlayTitle(intent, now, myGen, mayPlay = asksToPlay(cleanTranscript))
                is VoiceIntent.DisambiguateChoice -> handleDisambiguateChoice(intent, cleanTranscript, now)
                is VoiceIntent.RecommendSimilar -> handleRecommendSimilar(intent)
                is VoiceIntent.CuratedList -> handleCuratedList(intent)
                is VoiceIntent.DiscoverProvider -> handleDiscoverProvider(intent)
                is VoiceIntent.JumpToScene -> handleJumpToScene(intent, activeMovieContext, now)
                is VoiceIntent.Recap -> handleRecap(intent, activeMovieContext, now)
                is VoiceIntent.AskMovieSoFar -> handleAskMovieSoFar(intent, activeMovieContext, now)
                is VoiceIntent.WhatDidTheySay -> handleWhatDidTheySay(now)
                is VoiceIntent.Clarify -> {
                    synchronized(stateLock) {
                        if (generation.get() == myGen) appendTurn("assistant", intent.message, now)
                    }
                    VoiceSessionState.Clarifying(intent.message, now + sessionTtlMs)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            if (generation.get() != myGen) return VoiceSessionState.Superseded
            VoiceSessionState.Error(words().requestFailed(e))
        }

        synchronized(stateLock) {
            if (generation.get() != myGen) return VoiceSessionState.Superseded
            _state.value = nextState
        }
        return nextState
    }

    private suspend fun handlePlayTitle(
        intent: VoiceIntent.PlayTitle,
        nowMs: Long,
        myGen: Long,
        mayPlay: Boolean = true
    ): VoiceSessionState {
        // If we already have active disambiguation candidates and the LLM emitted a refined PlayTitle
        // for the same title (e.g. "No, the animated one" -> PlayTitle("Moana", animatedHint = true)),
        // try narrowing the existing candidates first before re-querying.
        val activePending = synchronized(stateLock) { pendingDisambiguation }
        if (activePending != null && normalizeTitle(intent.query) == normalizeTitle(activePending.originalQuery)) {
            val narrowed = applyHints(activePending.candidates, intent.yearHint, intent.animatedHint, intent.mediaType)
            if (narrowed.size == 1) {
                synchronized(stateLock) {
                    if (generation.get() == myGen) pendingDisambiguation = null
                }
                return VoiceSessionState.ResolvedPlay(
                    candidate = narrowed.first(),
                    sceneQuery = intent.sceneQuery ?: activePending.sceneQuery,
                    providerHint = intent.providerHint ?: activePending.providerHint
                )
            }
        }

        val rawResults = delegate.searchTitles(
            query = intent.query,
            mediaType = intent.mediaType,
            yearHint = intent.yearHint,
            animatedHint = intent.animatedHint
        )

        if (generation.get() != myGen) return VoiceSessionState.Superseded

        if (rawResults.isEmpty()) {
            val msg = words().notFound(intent.query)
            synchronized(stateLock) {
                if (generation.get() == myGen) {
                    pendingDisambiguation = null
                    appendTurn("assistant", msg, nowMs)
                }
            }
            return VoiceSessionState.Clarifying(msg, nowMs + sessionTtlMs)
        }

        val decision = evaluateAmbiguityGate(
            query = intent.query,
            candidates = rawResults,
            yearHint = intent.yearHint,
            animatedHint = intent.animatedHint,
            mediaType = intent.mediaType,
            sceneQuery = intent.sceneQuery
        )

        return when (decision) {
            is GateDecision.AutoPlay -> {
                if (!mayPlay) {
                    // Nobody asked to play: offer the likely winner first and wait for a choice
                    val others = rawResults.filterNot { it.tmdbId == decision.winner.tmdbId }
                    val strip = (listOf(decision.winner) + others).take(MAX_DISAMBIGUATION_CANDIDATES)
                    val prompt = if (strip.size == 1) {
                        words().playThis(strip.first().title)
                    } else {
                        buildDisambiguationPrompt(intent.query, strip, words())
                    }
                    synchronized(stateLock) {
                        if (generation.get() == myGen) {
                            pendingDisambiguation = PendingDisambiguation(
                                originalQuery = intent.query,
                                candidates = strip,
                                sceneQuery = intent.sceneQuery,
                                providerHint = intent.providerHint
                            )
                            appendTurn("assistant", prompt, nowMs)
                        }
                    }
                    VoiceSessionState.Disambiguating(
                        prompt = prompt,
                        originalQuery = intent.query,
                        candidates = strip,
                        sceneQuery = intent.sceneQuery,
                        providerHint = intent.providerHint,
                        expiresAtMs = nowMs + sessionTtlMs
                    )
                } else {
                    synchronized(stateLock) {
                        if (generation.get() == myGen) pendingDisambiguation = null
                    }
                    VoiceSessionState.ResolvedPlay(
                        candidate = decision.winner,
                        sceneQuery = intent.sceneQuery,
                        providerHint = intent.providerHint
                    )
                }
            }
            is GateDecision.Disambiguate -> {
                val strip = decision.candidates.take(MAX_DISAMBIGUATION_CANDIDATES)
                val prompt = buildDisambiguationPrompt(intent.query, strip, words())
                synchronized(stateLock) {
                    if (generation.get() == myGen) {
                        pendingDisambiguation = PendingDisambiguation(
                            originalQuery = intent.query,
                            candidates = strip,
                            sceneQuery = intent.sceneQuery,
                            providerHint = intent.providerHint
                        )
                        appendTurn("assistant", prompt, nowMs)
                    }
                }
                VoiceSessionState.Disambiguating(
                    prompt = prompt,
                    originalQuery = intent.query,
                    candidates = strip,
                    sceneQuery = intent.sceneQuery,
                    providerHint = intent.providerHint,
                    expiresAtMs = nowMs + sessionTtlMs
                )
            }
        }
    }

    private fun handleDisambiguateChoice(
        intent: VoiceIntent.DisambiguateChoice,
        rawTranscript: String,
        nowMs: Long
    ): VoiceSessionState = synchronized(stateLock) {
        val pending = pendingDisambiguation
        if (pending == null) {
            val msg = words().whatToPlay
            appendTurn("assistant", msg, nowMs)
            return VoiceSessionState.Clarifying(msg, nowMs + sessionTtlMs)
        }

        // 1. Direct 0-based index from LLM
        val idx = intent.index
        if (idx != null && idx in pending.candidates.indices) {
            pendingDisambiguation = null
            return VoiceSessionState.ResolvedPlay(
                candidate = pending.candidates[idx],
                sceneQuery = pending.sceneQuery,
                providerHint = pending.providerHint
            )
        }

        // 2. Local refinement matching against pending candidates
        val refinementText = listOfNotNull(intent.refinement, rawTranscript).joinToString(" ")
        val matched = matchRefinement(pending.candidates, refinementText)
        when {
            matched.size == 1 -> {
                pendingDisambiguation = null
                VoiceSessionState.ResolvedPlay(
                    candidate = matched.first(),
                    sceneQuery = pending.sceneQuery,
                    providerHint = pending.providerHint
                )
            }
            matched.size in 2..MAX_DISAMBIGUATION_CANDIDATES -> {
                pendingDisambiguation = pending.copy(candidates = matched)
                val prompt = buildDisambiguationPrompt(pending.originalQuery, matched, words())
                appendTurn("assistant", prompt, nowMs)
                VoiceSessionState.Disambiguating(
                    prompt = prompt,
                    originalQuery = pending.originalQuery,
                    candidates = matched,
                    sceneQuery = pending.sceneQuery,
                    providerHint = pending.providerHint,
                    expiresAtMs = nowMs + sessionTtlMs
                )
            }
            else -> {
                val msg = words().whichOne(pending.candidates.size)
                appendTurn("assistant", msg, nowMs)
                VoiceSessionState.Disambiguating(
                    prompt = msg,
                    originalQuery = pending.originalQuery,
                    candidates = pending.candidates,
                    sceneQuery = pending.sceneQuery,
                    providerHint = pending.providerHint,
                    expiresAtMs = nowMs + sessionTtlMs
                )
            }
        }
    }

    private suspend fun handleRecommendSimilar(intent: VoiceIntent.RecommendSimilar): VoiceSessionState {
        synchronized(stateLock) { pendingDisambiguation = null }
        val results = delegate.findSimilar(
            referenceTitle = intent.referenceTitle,
            filters = intent.filters,
            curatedTitles = intent.curatedTitles
        )
        return VoiceSessionState.ResolvedRecommendations(
            referenceTitle = intent.referenceTitle,
            filters = intent.filters,
            curatedTitles = intent.curatedTitles,
            results = results
        )
    }

    private suspend fun handleCuratedList(intent: VoiceIntent.CuratedList): VoiceSessionState {
        synchronized(stateLock) { pendingDisambiguation = null }
        val items = delegate.resolveCuratedList(
            heading = intent.heading,
            titles = intent.titles,
            onlyInCloud = intent.onlyInCloud
        )
        return VoiceSessionState.ResolvedCuratedList(
            heading = intent.heading,
            items = items,
            onlyInCloud = intent.onlyInCloud
        )
    }

    private suspend fun handleDiscoverProvider(intent: VoiceIntent.DiscoverProvider): VoiceSessionState {
        synchronized(stateLock) { pendingDisambiguation = null }
        val results = delegate.discoverWithConstraints(
            providerName = intent.providerName,
            genre = intent.genre,
            maxRuntimeMin = intent.maxRuntimeMin,
            minYear = intent.minYear,
            maxYear = intent.maxYear,
            originalLanguage = intent.originalLanguage,
            mediaType = intent.mediaType
        )
        return VoiceSessionState.ResolvedDiscovery(
            providerName = intent.providerName,
            genre = intent.genre,
            maxRuntimeMin = intent.maxRuntimeMin,
            minYear = intent.minYear,
            results = results,
            maxYear = intent.maxYear,
            originalLanguage = intent.originalLanguage
        )
    }

    private suspend fun handleJumpToScene(
        intent: VoiceIntent.JumpToScene,
        activeMovieContext: ActiveMovieContext?,
        nowMs: Long
    ): VoiceSessionState {
        synchronized(stateLock) { pendingDisambiguation = null }
        if (activeMovieContext == null) {
            val msg = words().sceneNeedsMovie
            synchronized(stateLock) { appendTurn("assistant", msg, nowMs) }
            return VoiceSessionState.Clarifying(msg, nowMs + sessionTtlMs)
        }
        val candidates = delegate.resolveSceneInActiveMovie(intent.sceneQuery, activeMovieContext)
        return VoiceSessionState.ResolvedSceneJump(
            sceneQuery = intent.sceneQuery,
            candidates = candidates
        )
    }

    private suspend fun handleRecap(
        intent: VoiceIntent.Recap,
        activeMovieContext: ActiveMovieContext?,
        nowMs: Long
    ): VoiceSessionState {
        synchronized(stateLock) { pendingDisambiguation = null }
        val targetTitle = intent.title?.trim()?.takeIf { it.isNotEmpty() }
            ?: activeMovieContext?.title?.trim()?.takeIf { it.isNotEmpty() }
        if (targetTitle == null) {
            val msg = words().recapWhich
            synchronized(stateLock) { appendTurn("assistant", msg, nowMs) }
            return VoiceSessionState.Clarifying(msg, nowMs + sessionTtlMs)
        }
        val mediaType = activeMovieContext?.mediaType ?: MediaKind.TV
        val bullets = delegate.generateRecap(
            title = targetTitle,
            mediaType = mediaType,
            season = intent.season,
            episode = intent.episode
        )
        if (bullets.isEmpty()) {
            val msg = words().recapFailed(targetTitle)
            synchronized(stateLock) { appendTurn("assistant", msg, nowMs) }
            return VoiceSessionState.Clarifying(msg, nowMs + sessionTtlMs)
        }
        return VoiceSessionState.ResolvedRecap(
            title = targetTitle,
            bullets = bullets,
            season = intent.season,
            episode = intent.episode
        )
    }

    private suspend fun handleAskMovieSoFar(
        intent: VoiceIntent.AskMovieSoFar,
        activeMovieContext: ActiveMovieContext?,
        nowMs: Long
    ): VoiceSessionState {
        synchronized(stateLock) { pendingDisambiguation = null }
        if (activeMovieContext == null) {
            val msg = words().askNeedsMovie
            synchronized(stateLock) { appendTurn("assistant", msg, nowMs) }
            return VoiceSessionState.Clarifying(msg, nowMs + sessionTtlMs)
        }
        val resolved = delegate.answerMovieQuestionSoFar(intent.question, activeMovieContext)
        if (resolved == null) {
            val msg = words().answerFailed(activeMovieContext.title)
            synchronized(stateLock) { appendTurn("assistant", msg, nowMs) }
            return VoiceSessionState.Clarifying(msg, nowMs + sessionTtlMs)
        }
        synchronized(stateLock) { appendTurn("assistant", resolved.answer, nowMs) }
        return resolved
    }

    private suspend fun handleWhatDidTheySay(nowMs: Long): VoiceSessionState {
        synchronized(stateLock) { pendingDisambiguation = null }
        val triggered = delegate.triggerWhatDidTheySay()
        if (triggered) {
            return VoiceSessionState.Idle
        }
        val msg = words().replayNeedsVideo
        synchronized(stateLock) { appendTurn("assistant", msg, nowMs) }
        return VoiceSessionState.Clarifying(msg, nowMs + sessionTtlMs)
    }

    private fun expireIfStale(nowMs: Long) {
        if (isSessionExpired(nowMs)) {
            _history.clear()
            pendingDisambiguation = null
        }
    }

    private fun appendTurn(role: String, text: String, timestampMs: Long) {
        _history += ConversationTurn(role = role, text = text, timestampMs = timestampMs)
        while (_history.size > MAX_HISTORY_TURNS) {
            _history.removeAt(0)
        }
    }

    sealed interface GateDecision {
        data class AutoPlay(val winner: VoiceMediaCandidate) : GateDecision
        data class Disambiguate(val candidates: List<VoiceMediaCandidate>) : GateDecision
    }

    companion object {
        const val SESSION_TTL_MS = 30_000L
        internal const val CONTROL_HINT =
            "I can't do that by voice. Try pause, resume, rewind or subtitles on."
        const val MAX_DISAMBIGUATION_CANDIDATES = 4
        const val MAX_HISTORY_TURNS = 10

        private val LEADING_ARTICLE_REGEX = Regex("^(?:the|a|an)\\s+")
        private val EXTRA_OR_DOC_REGEX = Regex(
            "(?i)\\b(behind the scenes|making of|making-of|featurette|bonus|special features|documentary|a passage to|return to middle|filming of|cast reunion)\\b"
        )

        internal fun normalizeTitle(title: String): String =
            title.lowercase()
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()

        private fun stripLeadingArticle(normalized: String): String =
            normalized.replace(LEADING_ARTICLE_REGEX, "").trim()

        private fun isRequestedTitle(title: String, query: String): Boolean {
            val wanted = stripLeadingArticle(normalizeTitle(query))
            if (wanted.isEmpty()) return false
            return matchesExactOrSubtitle(title, wanted) ||
                stripLeadingArticle(normalizeTitle(title)).startsWith("$wanted ")
        }

        private fun matchesExactOrSubtitle(title: String, normQuery: String): Boolean {
            if (normQuery.isEmpty()) return false
            if (stripLeadingArticle(normalizeTitle(title)) == normQuery) return true
            val colonSubtitle = title.substringAfter(":", "").trim()
            if (colonSubtitle.isNotEmpty() && stripLeadingArticle(normalizeTitle(colonSubtitle)) == normQuery) {
                return true
            }
            val dashSubtitle = title.substringAfter(" - ", "").trim()
            if (dashSubtitle.isNotEmpty() && stripLeadingArticle(normalizeTitle(dashSubtitle)) == normQuery) {
                return true
            }
            return false
        }

        private fun isBehindTheScenesExtra(candidate: VoiceMediaCandidate): Boolean =
            EXTRA_OR_DOC_REGEX.containsMatchIn(candidate.title)

        internal fun applyHints(
            candidates: List<VoiceMediaCandidate>,
            yearHint: Int?,
            animatedHint: Boolean?,
            mediaType: MediaKind
        ): List<VoiceMediaCandidate> {
            var filtered = candidates
            if (mediaType != MediaKind.ANY) {
                val byKind = filtered.filter { it.mediaType == mediaType }
                if (byKind.isNotEmpty()) filtered = byKind
            }
            if (yearHint != null) {
                val byYear = filtered.filter { it.year == yearHint }
                if (byYear.isNotEmpty()) filtered = byYear
            }
            if (animatedHint != null) {
                val byAnim = filtered.filter { it.isAnimated == animatedHint }
                if (byAnim.isNotEmpty()) filtered = byAnim
            }
            return filtered
        }

        private val SCENE_STOP_WORDS = setOf(
            "the", "and", "for", "with", "from", "into", "that", "this", "they", "them",
            "what", "when", "where", "which", "who", "why", "how", "about", "after", "before",
            "right", "just", "then", "than", "very", "more", "some", "there", "their", "here",
            "scene", "part", "movie", "film", "show", "episode", "moment", "clip", "one",
            "play", "jump", "skip", "take", "goto", "goes", "going", "gets", "get", "got",
            "meets", "meet", "met", "does", "did", "have", "has", "had", "was", "were", "are",
            "his", "her", "him", "she", "you", "your", "our", "out", "off", "over", "down"
        )

        private data class FranchiseCueRule(
            val cues: List<String>,
            val titleSubstrings: List<String>
        )

        private val FRANCHISE_SCENE_CUES = listOf(
            // Harry Potter
            FranchiseCueRule(
                cues = listOf("cup", "triwizard", "graveyard", "cedric", "goblet", "maze", "yule ball", "barty crouch", "moody"),
                titleSubstrings = listOf("goblet of fire")
            ),
            FranchiseCueRule(
                cues = listOf("chamber", "basilisk", "tom riddle", "fawkes", "aragog", "parseltongue", "flying car"),
                titleSubstrings = listOf("chamber of secrets")
            ),
            FranchiseCueRule(
                cues = listOf("azkaban", "dementor", "sirius", "buckbeak", "time turner", "lupin", "werewolf", "expecto patronum", "marauder", "knight bus"),
                titleSubstrings = listOf("prisoner of azkaban")
            ),
            FranchiseCueRule(
                cues = listOf("stone", "sorcerer", "philosopher", "fluffy", "mirror of erised", "sorting hat", "diagon alley", "chess", "platform 9"),
                titleSubstrings = listOf("sorcerer s stone", "philosopher s stone")
            ),
            FranchiseCueRule(
                cues = listOf("phoenix", "umbridge", "dumbledore s army", "department of mysteries", "prophecy"),
                titleSubstrings = listOf("order of the phoenix")
            ),
            FranchiseCueRule(
                cues = listOf("half blood", "slughorn", "felix felicis", "astronomy tower", "snape kills dumbledore"),
                titleSubstrings = listOf("half blood prince")
            ),
            FranchiseCueRule(
                cues = listOf("battle of hogwarts", "snape s memories", "king s cross", "nagini", "elder wand"),
                titleSubstrings = listOf("deathly hallows part 2", "deathly hallows part ii")
            ),
            FranchiseCueRule(
                cues = listOf("deathly hallows", "gringotts", "dobby dies"),
                titleSubstrings = listOf("deathly hallows")
            ),
            // Lord of the Rings
            FranchiseCueRule(
                cues = listOf("you shall not pass", "balrog", "moria", "council of elrond", "boromir", "rivendell", "weathertop"),
                titleSubstrings = listOf("fellowship of the ring")
            ),
            FranchiseCueRule(
                cues = listOf("helm s deep", "helms deep", "isengard", "ents", "two towers"),
                titleSubstrings = listOf("two towers")
            ),
            FranchiseCueRule(
                cues = listOf("mount doom", "pelennor", "minas tirith", "shelob", "witch king", "for frodo", "black gate"),
                titleSubstrings = listOf("return of the king")
            ),
            // Star Wars
            FranchiseCueRule(
                cues = listOf("i am your father", "hoth", "dagobah", "cloud city", "bespin", "carbonite"),
                titleSubstrings = listOf("empire strikes back")
            ),
            FranchiseCueRule(
                cues = listOf("trench run", "cantina", "alderaan", "use the force"),
                titleSubstrings = listOf("a new hope")
            ),
            FranchiseCueRule(
                cues = listOf("ewok", "endor", "jabba", "sarlacc", "speeder bike", "rancor"),
                titleSubstrings = listOf("return of the jedi")
            ),
            FranchiseCueRule(
                cues = listOf("high ground", "mustafar", "order 66", "general grievous"),
                titleSubstrings = listOf("revenge of the sith")
            ),
            FranchiseCueRule(
                cues = listOf("podrace", "podracing", "duel of the fates", "darth maul"),
                titleSubstrings = listOf("phantom menace")
            ),
            // Dark Knight
            FranchiseCueRule(
                cues = listOf("why so serious", "joker", "pencil trick", "interrogation", "harvey dent", "two face", "ferry"),
                titleSubstrings = listOf("the dark knight")
            ),
            FranchiseCueRule(
                cues = listOf("bane", "pit", "catwoman", "stadium"),
                titleSubstrings = listOf("dark knight rises")
            ),
            // Avengers
            FranchiseCueRule(
                cues = listOf("avengers assemble", "portals", "i am iron man", "time heist"),
                titleSubstrings = listOf("endgame")
            ),
            FranchiseCueRule(
                cues = listOf("snap", "thanos snaps", "wakanda", "titan", "i don t feel so good"),
                titleSubstrings = listOf("infinity war")
            )
        )

        private fun containsCuePhrase(normalizedScene: String, cue: String): Boolean {
            if (cue.isEmpty()) return false
            val paddedScene = " $normalizedScene "
            return paddedScene.contains(" $cue ")
        }

        /**
         * Deterministic franchise-scene disambiguation scorer: when TMDB returns multiple
         * installments of a franchise for a spoken [VoiceIntent.PlayTitle] with a non-blank
         * [sceneQuery], scores each candidate by iconic franchise-scene cues plus discriminative
         * keyword overlap between [sceneQuery] and the candidate's `title` + `overview`.
         *
         * Returns the winning candidate only when it clearly outscores the runner-up; otherwise
         * returns `null` so the user gets the normal disambiguation picker.
         */
        fun pickBestFranchiseMatch(
            candidates: List<VoiceMediaCandidate>,
            sceneQuery: String?
        ): VoiceMediaCandidate? {
            if (candidates.size < 2 || sceneQuery.isNullOrBlank()) return null
            val normScene = normalizeTitle(sceneQuery)
            if (normScene.isEmpty()) return null

            val sceneTokens = normScene.split(' ')
                .filter { it.length >= 3 && it !in SCENE_STOP_WORDS }
                .toSet()

            val normalizedTitles = candidates.map { normalizeTitle(it.title) }
            val normalizedOverviews = candidates.map { normalizeTitle(it.overview) }
            val titleTokenSets = normalizedTitles.map { it.split(' ').filter { t -> t.length >= 3 }.toSet() }
            val overviewTokenSets = normalizedOverviews.map { it.split(' ').filter { t -> t.length >= 3 }.toSet() }

            // Tokens present in every candidate title (e.g. "harry", "potter") are non-discriminative.
            val commonTitleTokens = titleTokenSets.reduce { acc, set -> acc.intersect(set) }

            val scored = candidates.mapIndexed { idx, candidate ->
                val normTitle = normalizedTitles[idx]
                val titleTokens = titleTokenSets[idx] - commonTitleTokens
                val overviewTokens = overviewTokenSets[idx]

                var score = 0

                // 1. Iconic franchise-scene cue rules
                for (rule in FRANCHISE_SCENE_CUES) {
                    val matchedCueCount = rule.cues.count { cue -> containsCuePhrase(normScene, cue) }
                    if (matchedCueCount > 0) {
                        val titleMatch = rule.titleSubstrings.firstOrNull { sub ->
                            containsCuePhrase(normTitle, sub)
                        }
                        if (titleMatch != null) {
                            // Prefer more specific target titles (e.g. "deathly hallows part 2" over "deathly hallows",
                            // and avoid matching "the dark knight" inside "the dark knight rises" unless intended)
                            val isExactOrPrefix = normTitle == titleMatch ||
                                !rule.titleSubstrings.any { it == "the dark knight" && normTitle.contains("rises") }
                            if (isExactOrPrefix) {
                                score += 100 * matchedCueCount
                            }
                        }
                    }
                }

                // 2. Discriminative keyword overlap with candidate title (+25) and overview (+10)
                for (token in sceneTokens) {
                    if (token in titleTokens) {
                        score += 25
                    } else if (token in overviewTokens) {
                        score += 10
                    }
                }

                candidate to score
            }.sortedWith(compareByDescending<Pair<VoiceMediaCandidate, Int>> { it.second }.thenByDescending { it.first.popularity })

            val (topCandidate, topScore) = scored[0]
            val (_, secondScore) = scored[1]
            if (topScore <= 0) return null
            val clearlyWins = secondScore == 0 || (topScore >= secondScore + 20 && topScore * 2 >= secondScore * 3)
            return if (clearlyWins) topCandidate else null
        }

        /**
         * TMDB Ambiguity Gate:
         * - Auto-plays when only 1 candidate matches (or explicit hints uniquely select 1).
         * - When a non-blank [sceneQuery] clearly identifies a single franchise installment via
         *   [pickBestFranchiseMatch], auto-plays that installment instead of forcing a manual picker.
         * - Surfaces a 2–4 candidate disambiguation strip when multiple candidates share the same
         *   normalized title (remakes/homonyms like Moana 2016 vs 2026) or when top candidates
         *   are closely competitive in popularity without an unambiguous exact-title winner.
         */
        fun evaluateAmbiguityGate(
            query: String,
            candidates: List<VoiceMediaCandidate>,
            yearHint: Int? = null,
            animatedHint: Boolean? = null,
            mediaType: MediaKind = MediaKind.ANY,
            sceneQuery: String? = null
        ): GateDecision {
            val baseFiltered = applyHints(candidates, yearHint, animatedHint, mediaType)
            if (baseFiltered.size == 1) return GateDecision.AutoPlay(baseFiltered.first())

            // Filter out behind-the-scenes / making-of / documentary extras unless explicitly requested
            val userAskedForExtra = EXTRA_OR_DOC_REGEX.containsMatchIn(query)
            val filtered = if (!userAskedForExtra) {
                val mainTitles = baseFiltered.filterNot { isBehindTheScenesExtra(it) }
                if (mainTitles.isNotEmpty()) mainTitles else baseFiltered
            } else {
                baseFiltered
            }
            if (filtered.size == 1) return GateDecision.AutoPlay(filtered.first())

            val normQuery = stripLeadingArticle(normalizeTitle(query))
            val exactMatches = filtered.filter { matchesExactOrSubtitle(it.title, normQuery) }

            // Homonym / remake collision: 2+ titles with the exact same normalized name (e.g. Moana 2016 vs 2026).
            // Only auto-pick #1 if the runner-up is an old, obscure entry (not a recent/upcoming remake).
            if (exactMatches.size >= 2) {
                pickBestFranchiseMatch(exactMatches, sceneQuery)?.let { return GateDecision.AutoPlay(it) }
                val sortedExact = exactMatches.sortedByDescending { it.voteCount }
                val first = sortedExact[0]
                val second = sortedExact[1]
                val secondIsObscureOld = second.voteCount < 500 &&
                    second.popularity < 30.0 &&
                    (second.year ?: 0) < 2024
                if (first.voteCount >= 1_000 && secondIsObscureOld) {
                    return GateDecision.AutoPlay(first)
                }
                return GateDecision.Disambiguate(exactMatches.take(MAX_DISAMBIGUATION_CANDIDATES))
            }

            // Single exact title match (after stripping leading articles and filtering extras) always wins immediately
            if (exactMatches.size == 1) {
                return GateDecision.AutoPlay(exactMatches.first())
            }

            // Franchise + scene disambiguation: auto-pick the installment whose title/overview/iconic cues
            // clearly match the spoken scene (e.g. "Harry Potter" + "where he gets the cup" -> Goblet of Fire).
            pickBestFranchiseMatch(filtered, sceneQuery)?.let { return GateDecision.AutoPlay(it) }

            // No exact match: auto-play only if top result overwhelmingly dominates popularity
            val sorted = filtered.sortedByDescending { it.popularity }
            val top = sorted[0]
            val second = sorted[1]
            if (top.popularity > 0.0 && top.popularity >= second.popularity * 3.0 && top.voteCount >= second.voteCount * 2) {
                return GateDecision.AutoPlay(top)
            }

            return GateDecision.Disambiguate(sorted.take(MAX_DISAMBIGUATION_CANDIDATES))
        }

        internal fun matchRefinement(
            candidates: List<VoiceMediaCandidate>,
            refinementText: String
        ): List<VoiceMediaCandidate> {
            val lower = refinementText.lowercase()

            // Ordinal choice ("first", "second", "third", "fourth", "1", "2", "3", "4")
            val ordinalIndex = when {
                Regex("\\b(first|1st|number one|option 1)\\b").containsMatchIn(lower) -> 0
                Regex("\\b(second|2nd|number two|option 2)\\b").containsMatchIn(lower) -> 1
                Regex("\\b(third|3rd|number three|option 3)\\b").containsMatchIn(lower) -> 2
                Regex("\\b(fourth|4th|number four|option 4)\\b").containsMatchIn(lower) -> 3
                else -> null
            }
            if (ordinalIndex != null && ordinalIndex in candidates.indices) {
                return listOf(candidates[ordinalIndex])
            }

            var filtered = candidates

            // Explicit 4-digit year match
            val yearMatch = Regex("\\b(19\\d{2}|20\\d{2})\\b").find(lower)?.groupValues?.get(1)?.toIntOrNull()
            if (yearMatch != null) {
                val byYear = filtered.filter { it.year == yearMatch }
                if (byYear.isNotEmpty()) filtered = byYear
            }

            // Animated vs Live-Action keywords
            val wantsAnimated = Regex("\\b(animated|animation|cartoon|disney cartoon)\\b").containsMatchIn(lower)
            val wantsLiveAction = Regex("\\b(live[- ]?action|real[- ]?life)\\b").containsMatchIn(lower)
            if (wantsAnimated && !wantsLiveAction) {
                val byAnim = filtered.filter { it.isAnimated }
                if (byAnim.isNotEmpty()) filtered = byAnim
            } else if (wantsLiveAction && !wantsAnimated) {
                val byLive = filtered.filter { !it.isAnimated }
                if (byLive.isNotEmpty()) filtered = byLive
            }

            // "original" / "older" vs "remake" / "newer" / "new one"
            val wantsOlder = Regex("\\b(original|older|old one|classic)\\b").containsMatchIn(lower)
            val wantsNewer = Regex("\\b(remake|newer|new one|latest|recent)\\b").containsMatchIn(lower)
            if (filtered.size > 1 && (wantsOlder xor wantsNewer)) {
                val dated = filtered.filter { it.year != null }
                if (dated.isNotEmpty()) {
                    val pick = if (wantsOlder) dated.minBy { it.year!! } else dated.maxBy { it.year!! }
                    filtered = listOf(pick)
                }
            }

            // Movie vs TV show keywords
            val wantsTv = Regex("\\b(tv|show|series)\\b").containsMatchIn(lower)
            val wantsMovie = Regex("\\b(movie|film)\\b").containsMatchIn(lower)
            if (filtered.size > 1 && (wantsTv xor wantsMovie)) {
                val target = if (wantsTv) MediaKind.TV else MediaKind.MOVIE
                val byKind = filtered.filter { it.mediaType == target }
                if (byKind.isNotEmpty()) filtered = byKind
            }

            return if (filtered.size < candidates.size) filtered else emptyList()
        }

        private fun buildDisambiguationPrompt(query: String, candidates: List<VoiceMediaCandidate>, words: VoiceWords): String {
            val labels = candidates.map { c ->
                val tags = buildList {
                    c.year?.let { add(it.toString()) }
                    if (c.isAnimated) add(words.animated)
                }
                if (tags.isEmpty()) c.title else "${c.title} (${tags.joinToString(" · ")})"
            }
            return words.multipleMatches(query, labels)
        }
    }
}
