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
    private val clockMs: () -> Long = System::currentTimeMillis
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

    fun startListening() {
        synchronized(stateLock) {
            expireIfStale(clockMs())
            _state.value = VoiceSessionState.Listening
        }
    }

    fun reset() {
        generation.incrementAndGet()
        synchronized(stateLock) {
            _history.clear()
            pendingDisambiguation = null
            lastInteractionMs = 0L
            _state.value = VoiceSessionState.Idle
        }
    }

    /**
     * Directly surfaces pre-resolved scene candidates without re-running intent parsing.
     */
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
            ?: return VoiceSessionState.Error("No active disambiguation candidates").also { _state.value = it }
        if (index !in pending.candidates.indices) {
            return VoiceSessionState.Error("Invalid candidate index $index").also { _state.value = it }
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
     */
    suspend fun handleTranscript(
        transcript: String,
        activeMovieContext: ActiveMovieContext? = null
    ): VoiceSessionState {
        val myGen = generation.incrementAndGet()
        val cleanTranscript = transcript.trim()
        val now = clockMs()

        val snapshotHistory: List<ConversationTurn>
        val snapshotCandidates: List<VoiceMediaCandidate>
        synchronized(stateLock) {
            expireIfStale(now)
            if (cleanTranscript.isEmpty()) {
                val clarifying = VoiceSessionState.Clarifying(
                    message = "I didn't hear anything. Try again.",
                    expiresAtMs = now + sessionTtlMs
                )
                _state.value = clarifying
                return clarifying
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
            if (generation.get() != myGen) return _state.value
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
                            myGen
                        )
                        if (candidateState is VoiceSessionState.ResolvedPlay ||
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
            val resolved = fallbackState ?: VoiceSessionState.Error(e.message ?: "Voice intent parsing failed")
            synchronized(stateLock) {
                if (generation.get() != myGen) return _state.value
                _state.value = resolved
            }
            return resolved
        }

        if (generation.get() != myGen) return _state.value

        val nextState = try {
            when (intent) {
                is VoiceIntent.PlayTitle -> handlePlayTitle(intent, now, myGen)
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
            if (generation.get() != myGen) return _state.value
            VoiceSessionState.Error(e.message ?: "Voice request failed")
        }

        synchronized(stateLock) {
            if (generation.get() != myGen) return _state.value
            _state.value = nextState
        }
        return nextState
    }

    private suspend fun handlePlayTitle(
        intent: VoiceIntent.PlayTitle,
        nowMs: Long,
        myGen: Long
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

        if (generation.get() != myGen) return _state.value

        if (rawResults.isEmpty()) {
            val msg = "I couldn't find \"${intent.query}\". Try another title."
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
            mediaType = intent.mediaType
        )

        return when (decision) {
            is GateDecision.AutoPlay -> {
                synchronized(stateLock) {
                    if (generation.get() == myGen) pendingDisambiguation = null
                }
                VoiceSessionState.ResolvedPlay(
                    candidate = decision.winner,
                    sceneQuery = intent.sceneQuery,
                    providerHint = intent.providerHint
                )
            }
            is GateDecision.Disambiguate -> {
                val strip = decision.candidates.take(MAX_DISAMBIGUATION_CANDIDATES)
                val prompt = buildDisambiguationPrompt(intent.query, strip)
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
            val msg = "What movie or show would you like to play?"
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
                val prompt = buildDisambiguationPrompt(pending.originalQuery, matched)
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
                val msg = "Which one did you mean? Say the year or 1 to ${pending.candidates.size}."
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
            val msg = "Play a movie first, or say the movie title and the scene together."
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
            val msg = "Which show or movie would you like a spoiler-free recap for?"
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
            val msg = "I couldn't generate a recap for \"$targetTitle\" right now."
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
            val msg = "Play a movie or show first to ask about what's happened so far."
            synchronized(stateLock) { appendTurn("assistant", msg, nowMs) }
            return VoiceSessionState.Clarifying(msg, nowMs + sessionTtlMs)
        }
        val resolved = delegate.answerMovieQuestionSoFar(intent.question, activeMovieContext)
        if (resolved == null) {
            val msg = "I couldn't answer that about \"${activeMovieContext.title}\" right now."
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
        val msg = "Play a video first so I can rewind and show what they just said."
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

        /**
         * TMDB Ambiguity Gate:
         * - Auto-plays when only 1 candidate matches (or explicit hints uniquely select 1).
         * - Surfaces a 2–4 candidate disambiguation strip when multiple candidates share the same
         *   normalized title (remakes/homonyms like Moana 2016 vs 2026) or when top candidates
         *   are closely competitive in popularity without an unambiguous exact-title winner.
         */
        fun evaluateAmbiguityGate(
            query: String,
            candidates: List<VoiceMediaCandidate>,
            yearHint: Int? = null,
            animatedHint: Boolean? = null,
            mediaType: MediaKind = MediaKind.ANY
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

        private fun buildDisambiguationPrompt(query: String, candidates: List<VoiceMediaCandidate>): String {
            val labels = candidates.map { c ->
                val tags = buildList {
                    c.year?.let { add(it.toString()) }
                    if (c.isAnimated) add("Animated")
                }
                if (tags.isEmpty()) c.title else "${c.title} (${tags.joinToString(" · ")})"
            }
            return "Multiple matches for \"$query\": ${labels.joinToString(" or ")}?"
        }
    }
}
