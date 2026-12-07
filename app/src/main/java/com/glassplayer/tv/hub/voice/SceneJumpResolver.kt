package com.glassplayer.tv.hub.voice

import com.glassplayer.tv.MediaChapter
import java.io.File
import java.nio.charset.StandardCharsets
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 3-tier grounded scene-jumping resolver for GlassPlayer Hub:
 *
 * - **Tier 1 (MKV Chapters)**: Matches named [MediaChapter] markers (from `MkvProbe`) via OpenAI.
 * - **Tier 2 (Subtitle Transcript)**: Parses `.srt` cues, compresses into compact 30-second
 *   timestamped blocks (~8K–14K tokens for a 2h film, disk-cached per `tmdbId`), aligns runtime
 *   drift against actual `durationMs` (scaling timestamps and capping confidence at `0.70` when
 *   drift exceeds 3%), and queries OpenAI for top 1–3 grounded timestamps.
 * - **Tier 3 (Structural Runtime Fallback)**: Estimates timestamp from narrative structure with
 *   confidence strictly capped at `<= 0.50`.
 *
 * Every returned candidate has a 5-second pre-roll applied: `(timestampSec - 5.0).coerceAtLeast(0.0)`.
 */
class SceneJumpResolver(
    private val matcherClient: SceneMatcherClient,
    private val cacheDir: File? = null
) {
    data class SrtCue(
        val startSec: Double,
        val endSec: Double,
        val text: String
    )

    data class CompressedTranscript(
        val text: String,
        val subtitleMaxSec: Double,
        val blockCount: Int
    )

    data class DriftAlignedResult(
        val timestampSec: Double,
        val confidence: Double,
        val driftRatio: Double,
        val wasScaled: Boolean
    )

    /**
     * Resolves [sceneQuery] into 1–3 pre-rolled [SceneCandidate]s ordered by confidence descending.
     */
    suspend fun resolve(
        movieTitle: String,
        year: Int?,
        tmdbId: Int?,
        sceneQuery: String,
        durationMs: Long,
        chapters: List<MediaChapter> = emptyList(),
        srtProvider: (suspend () -> String?)? = null,
        season: Int? = null,
        episode: Int? = null
    ): List<SceneCandidate> {
        val durationSec = (durationMs / 1000.0).coerceAtLeast(0.0)
        val afterScene = isAfterSceneQuery(sceneQuery)
        fun adjustTimestamp(ts: Double): Double = if (afterScene) {
            ts.coerceAtLeast(0.0).let { if (durationSec > 0.0) it.coerceAtMost(durationSec) else it }
        } else {
            applyPreRoll(ts, durationSec)
        }

        // For specific "after/past <moment>" queries where subtitles are available, check Tier 2 (SRT transcript)
        // first for exact second-level dialogue/beat precision before falling back to coarse chapter boundaries.
        suspend fun resolveFromSubtitles(): List<SceneCandidate> {
            val compressed = loadOrBuildCompressedTranscript(tmdbId, season, episode, srtProvider) ?: return emptyList()
            if (compressed.text.isBlank()) return emptyList()
            val effectiveDuration = if (durationSec > 0.0) durationSec else compressed.subtitleMaxSec
            val llmTranscript = formatForLlm(compressed.text)
            val subtitleHits = try {
                matcherClient.matchSceneFromTranscript(
                    movieTitle = movieTitle,
                    year = year,
                    sceneQuery = sceneQuery,
                    compactTranscript = llmTranscript,
                    durationSec = effectiveDuration
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                emptyList()
            }
            return subtitleHits
                .filter { it.confidence >= SUBTITLE_CONFIDENCE_THRESHOLD }
                .map { candidate ->
                    val aligned = alignRuntimeDrift(
                        timestampSec = candidate.timestampSec,
                        subtitleMaxSec = compressed.subtitleMaxSec,
                        actualDurationSec = durationSec,
                        confidence = candidate.confidence
                    )
                    candidate.copy(
                        timestampSec = adjustTimestamp(aligned.timestampSec),
                        confidence = aligned.confidence,
                        source = SceneSource.SUBTITLE
                    )
                }
                .sortedByDescending { it.confidence }
                .take(MAX_CANDIDATES)
        }

        if (afterScene && srtProvider != null) {
            val preciseSubHits = resolveFromSubtitles()
            if (preciseSubHits.isNotEmpty()) return preciseSubHits
        }

        // Tier 1: Named MKV chapters
        val namedChapters = filterNamedChapters(chapters)
        if (namedChapters.isNotEmpty()) {
            val chapterHits = try {
                matcherClient.matchSceneFromChapters(
                    movieTitle = movieTitle,
                    year = year,
                    sceneQuery = sceneQuery,
                    chapters = namedChapters
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                emptyList()
            }
            val strongChapterHits = chapterHits
                .filter { it.confidence >= CHAPTER_CONFIDENCE_THRESHOLD }
                .map { candidate ->
                    candidate.copy(
                        timestampSec = adjustTimestamp(candidate.timestampSec),
                        source = SceneSource.CHAPTER
                    )
                }
                .sortedByDescending { it.confidence }
                .take(MAX_CANDIDATES)
            if (strongChapterHits.isNotEmpty()) {
                return strongChapterHits
            }
        }

        // Tier 2: Compact 30s SRT transcript blocks (disk-cached per tmdbId + optional season/episode)
        if (!afterScene) {
            val alignedHits = resolveFromSubtitles()
            if (alignedHits.isNotEmpty()) {
                return alignedHits
            }
        }

        // Tier 3: Structural runtime ratio fallback (confidence <= 0.50)
        if (durationSec <= 0.0) return emptyList()
        val estimateHits = matcherClient.estimateSceneFromStructure(
            movieTitle = movieTitle,
            year = year,
            sceneQuery = sceneQuery,
            durationSec = durationSec
        )
        return estimateHits
            .map { candidate ->
                candidate.copy(
                    timestampSec = adjustTimestamp(candidate.timestampSec),
                    confidence = candidate.confidence.coerceIn(0.0, ESTIMATE_CONFIDENCE_CAP),
                    source = SceneSource.ESTIMATE
                )
            }
            .sortedByDescending { it.confidence }
            .take(MAX_CANDIDATES)
    }

    private suspend fun loadOrBuildCompressedTranscript(
        tmdbId: Int?,
        season: Int?,
        episode: Int?,
        srtProvider: (suspend () -> String?)?
    ): CompressedTranscript? = withContext(Dispatchers.IO) {
        if (tmdbId != null && cacheDir != null) {
            readCache(cacheDir, tmdbId, season, episode)?.let { return@withContext it }
        }
        val rawSrt = try {
            srtProvider?.invoke()?.takeIf { it.isNotBlank() }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        } ?: return@withContext null
        val cues = parseSrt(rawSrt)
        if (cues.isEmpty()) return@withContext null
        val compressed = compressSrtToBlocks(cues)
        if (tmdbId != null && cacheDir != null && compressed.text.isNotBlank()) {
            writeCache(cacheDir, tmdbId, compressed, season, episode)
        }
        compressed
    }

    companion object {
        const val PRE_ROLL_SEC = 5.0
        const val BLOCK_SIZE_SEC = 30
        const val MAX_CANDIDATES = 3
        const val CHAPTER_CONFIDENCE_THRESHOLD = 0.55
        const val SUBTITLE_CONFIDENCE_THRESHOLD = 0.35
        const val DRIFT_THRESHOLD_RATIO = 0.03
        const val DRIFT_CONFIDENCE_CAP = 0.70
        const val ESTIMATE_CONFIDENCE_CAP = 0.50
        const val MAX_TRANSCRIPT_CHARS = 52_000 // ~13K tokens ceiling

        private val GENERIC_CHAPTER_REGEX = Regex(
            """^(chapter|scene|part|track|segment|untitled)?\s*#?\d+(\s*[:.-]\s*\d+)?$""",
            RegexOption.IGNORE_CASE
        )

        private val SRT_TIMECODE_REGEX = Regex(
            """(?:(\d{1,2}):)?(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(?:(\d{1,2}):)?(\d{2}):(\d{2})[,.](\d{1,3})"""
        )
        private val PURE_DIGITS_REGEX = Regex("""^\d+$""")
        private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
        private val ASS_TAG_REGEX = Regex("""\{\\[^}]*\}""")
        private val HI_SQUARE_BRACKET_REGEX = Regex("""\[[^\]]+\]""")
        private val HI_PAREN_BRACKET_REGEX = Regex("""\([^)]+\)""")
        private val MUSIC_SYMBOL_REGEX = Regex("""[♪♫♬♩]+""")
        private val BLOCK_PREFIX_BRACKETS_REGEX = Regex("""^\[(\d+:\d{2}(?::\d{2})?)\]\s*""", RegexOption.MULTILINE)
        private val MULTI_SPACE_REGEX = Regex("""\s+""")
        private val AFTER_SCENE_REGEX = Regex(
            """(?i)\b(right after|just after|after|past|following|once .+ (?:ends|finishes|is over))\b"""
        )

        fun isAfterSceneQuery(sceneQuery: String): Boolean =
            AFTER_SCENE_REGEX.containsMatchIn(sceneQuery)

        /**
         * Always applies a 5-second pre-roll clamped to `>= 0.0` (and `<= durationSec` if known).
         */
        fun applyPreRoll(timestampSec: Double, durationSec: Double? = null): Double {
            val preRolled = (timestampSec - PRE_ROLL_SEC).coerceAtLeast(0.0)
            return if (durationSec != null && durationSec > 0.0) {
                preRolled.coerceAtMost(durationSec)
            } else {
                preRolled
            }
        }

        /**
         * Keeps only chapters with descriptive, non-generic titles (filtering out "Chapter 01", "1", etc.).
         */
        fun filterNamedChapters(chapters: List<MediaChapter>): List<MediaChapter> =
            chapters.filter { ch ->
                val t = ch.title.trim()
                t.isNotEmpty() && !GENERIC_CHAPTER_REGEX.matches(t)
            }

        /**
         * Parses `.srt` and `.vtt` (including hourless `MM:SS.mmm` and cues without blank-line separators)
         * into clean [SrtCue] records.
         */
        fun parseSrt(srtText: String): List<SrtCue> {
            if (srtText.isBlank()) return emptyList()
            val normalized = srtText.replace("\r\n", "\n").replace("\r", "\n").removePrefix("\uFEFF")
            val lines = normalized.split('\n')
            val cues = ArrayList<SrtCue>()

            var curStartSec = -1.0
            var curEndSec = -1.0
            val curLines = mutableListOf<String>()

            fun flushCue(dropTrailingIndex: Boolean) {
                if (curStartSec < 0.0) return
                if (dropTrailingIndex && curLines.isNotEmpty() && PURE_DIGITS_REGEX.matches(curLines.last())) {
                    curLines.removeAt(curLines.lastIndex)
                }
                val clean = cleanCueText(curLines.joinToString(" "))
                if (clean.isNotEmpty()) {
                    cues += SrtCue(startSec = curStartSec, endSec = curEndSec, text = clean)
                }
                curStartSec = -1.0
                curEndSec = -1.0
                curLines.clear()
            }

            for (rawLine in lines) {
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty()) {
                    flushCue(dropTrailingIndex = false)
                    continue
                }
                val match = SRT_TIMECODE_REGEX.find(trimmed)
                if (match != null) {
                    // Flush previous cue (dropping any trailing numeric sequence number that belonged to this cue)
                    flushCue(dropTrailingIndex = true)
                    curStartSec = parseTimecodeSec(
                        match.groupValues[1],
                        match.groupValues[2],
                        match.groupValues[3],
                        match.groupValues[4]
                    )
                    curEndSec = parseTimecodeSec(
                        match.groupValues[5],
                        match.groupValues[6],
                        match.groupValues[7],
                        match.groupValues[8]
                    )
                } else if (curStartSec >= 0.0) {
                    curLines += trimmed
                }
            }
            flushCue(dropTrailingIndex = false)
            return cues
        }

        /**
         * Compresses parsed SRT cues into compact 30-second timestamped blocks (`[MM:SS] ...`)
         * sized to fit cleanly inside ~8K–14K tokens for a feature-length film.
         */
        fun compressSrtToBlocks(
            cues: List<SrtCue>,
            blockSizeSec: Int = BLOCK_SIZE_SEC,
            maxChars: Int = MAX_TRANSCRIPT_CHARS
        ): CompressedTranscript {
            if (cues.isEmpty()) return CompressedTranscript("", 0.0, 0)
            require(blockSizeSec > 0) { "blockSizeSec must be positive" }

            val sorted = cues.sortedBy { it.startSec }
            val subtitleMaxSec = sorted.maxOf { maxOf(it.startSec, it.endSec) }

            val buckets = linkedMapOf<Int, MutableList<String>>()
            for (cue in sorted) {
                val bucketStart = ((cue.startSec.toInt() / blockSizeSec) * blockSizeSec).coerceAtLeast(0)
                val list = buckets.getOrPut(bucketStart) { mutableListOf() }
                // Avoid consecutive duplicate lines (common in hearing-impaired / rolling SRTs)
                if (list.lastOrNull() != cue.text) {
                    list += cue.text
                }
            }

            val lines = buckets.entries.map { (bucketSec, texts) ->
                "[${formatBlockTime(bucketSec)}] ${texts.joinToString(" ")}"
            }

            var joined = lines.joinToString("\n")
            if (joined.length > maxChars && lines.isNotEmpty()) {
                // Trim each block proportionally so the full movie timeline stays represented.
                val perLineBudget = ((maxChars / lines.size) - 10).coerceAtLeast(24)
                joined = lines.joinToString("\n") { line ->
                    if (line.length <= perLineBudget + 10) line else line.take(perLineBudget + 10).trimEnd()
                }
            }

            return CompressedTranscript(
                text = joined,
                subtitleMaxSec = subtitleMaxSec,
                blockCount = buckets.size
            )
        }

        /**
         * Aligns subtitle-grounded timestamps against actual video runtime (`actualDurationSec`).
         * When runtime drift exceeds 3% (e.g. PAL vs NTSC or theatrical vs extended cut), scales
         * the timestamp proportionally and caps confidence at `0.70`.
         */
        fun alignRuntimeDrift(
            timestampSec: Double,
            subtitleMaxSec: Double,
            actualDurationSec: Double,
            confidence: Double
        ): DriftAlignedResult {
            val clampedConf = confidence.coerceIn(0.0, 1.0)
            if (subtitleMaxSec <= 0.0 || actualDurationSec <= 0.0) {
                return DriftAlignedResult(
                    timestampSec = timestampSec.coerceAtLeast(0.0),
                    confidence = clampedConf,
                    driftRatio = 0.0,
                    wasScaled = false
                )
            }

            val driftRatio = abs(actualDurationSec - subtitleMaxSec) / actualDurationSec
            return if (driftRatio > DRIFT_THRESHOLD_RATIO) {
                val scale = actualDurationSec / subtitleMaxSec
                val scaled = (timestampSec * scale).coerceIn(0.0, actualDurationSec)
                DriftAlignedResult(
                    timestampSec = scaled,
                    confidence = clampedConf.coerceAtMost(DRIFT_CONFIDENCE_CAP),
                    driftRatio = driftRatio,
                    wasScaled = true
                )
            } else {
                DriftAlignedResult(
                    timestampSec = timestampSec.coerceIn(0.0, actualDurationSec),
                    confidence = clampedConf,
                    driftRatio = driftRatio,
                    wasScaled = false
                )
            }
        }

        internal fun cacheFile(
            cacheDir: File,
            tmdbId: Int,
            season: Int? = null,
            episode: Int? = null
        ): File {
            val name = if (season != null && episode != null) {
                "scene_transcript_${tmdbId}_s${season}e${episode}.txt"
            } else {
                "scene_transcript_$tmdbId.txt"
            }
            return File(cacheDir, name)
        }

        internal fun writeCache(
            cacheDir: File,
            tmdbId: Int,
            compressed: CompressedTranscript,
            season: Int? = null,
            episode: Int? = null
        ) {
            runCatching {
                if (!cacheDir.exists()) cacheDir.mkdirs()
                val file = cacheFile(cacheDir, tmdbId, season, episode)
                val tmp = File(cacheDir, "${file.name}.tmp")
                val header = "#maxSec=${compressed.subtitleMaxSec};blocks=${compressed.blockCount}\n"
                tmp.writeText(header + compressed.text, StandardCharsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(header + compressed.text, StandardCharsets.UTF_8)
                    tmp.delete()
                }
            }
        }

        internal fun readCache(
            cacheDir: File,
            tmdbId: Int,
            season: Int? = null,
            episode: Int? = null
        ): CompressedTranscript? {
            val file = cacheFile(cacheDir, tmdbId, season, episode)
            if (!file.isFile) return null
            return runCatching {
                val content = file.readText(StandardCharsets.UTF_8)
                val newlineIdx = content.indexOf('\n')
                if (newlineIdx <= 0) return null
                val header = content.substring(0, newlineIdx)
                if (!header.startsWith("#maxSec=")) return null
                val meta = header.removePrefix("#").split(";").associate { part ->
                    val kv = part.split("=", limit = 2)
                    kv[0] to kv.getOrElse(1) { "" }
                }
                val maxSec = meta["maxSec"]?.toDoubleOrNull() ?: return null
                val blocks = meta["blocks"]?.toIntOrNull() ?: 0
                val body = content.substring(newlineIdx + 1)
                if (body.isBlank()) null else CompressedTranscript(body, maxSec, blocks)
            }.getOrNull()
        }

        private fun parseTimecodeSec(h: String, m: String, s: String, ms: String): Double {
            val hours = h.toIntOrNull() ?: 0
            val millis = ms.padEnd(3, '0').take(3).toInt()
            return hours * 3600.0 + m.toInt() * 60.0 + s.toInt() + millis / 1000.0
        }

        /**
         * Strips HTML/ASS formatting tags, hearing-impaired brackets (`[...]`, `(...)`),
         * music symbols (`♪`, `♫`), and collapses whitespace so LLM scene-jump prompts
         * transmit only clean spoken dialogue.
         */
        fun cleanCueText(raw: String): String {
            val cleaned = raw
                .replace(HTML_TAG_REGEX, "")
                .replace(ASS_TAG_REGEX, "")
                .replace(HI_SQUARE_BRACKET_REGEX, "")
                .replace(HI_PAREN_BRACKET_REGEX, "")
                .replace(MUSIC_SYMBOL_REGEX, "")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
            return if (cleaned == "-" || cleaned == "--" || cleaned == "—") "" else cleaned
        }

        /**
         * Converts `[MM:SS] text` blocks into ultra-compact `MM:SS text` lines for LLM submission,
         * removing redundant bracket characters on every timestamp line.
         */
        fun formatForLlm(compressedText: String): String =
            BLOCK_PREFIX_BRACKETS_REGEX.replace(compressedText, "$1 ")
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")

        /**
         * Parses `.srt`/`.vtt` cues from [srtFile], strictly drops every cue with `startSec > cutoffSec`
         * (guaranteeing 100% zero future spoilers), strips HTML/ASS/HI tags, formats as compact
         * `MM:SS text` lines, and retains the most recent [maxChars] leading up to [cutoffSec].
         */
        fun extractDialogueUpTo(
            srtFile: File,
            cutoffSec: Double,
            maxChars: Int = 14_000
        ): String {
            if (!srtFile.isFile || !cutoffSec.isFinite() || cutoffSec <= 0.0 || maxChars <= 0) return ""
            val rawText = runCatching { srtFile.readText(StandardCharsets.UTF_8) }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: return ""
            val eligibleCues = parseSrt(rawText)
                .filter { it.startSec <= cutoffSec }
                .sortedBy { it.startSec }
            if (eligibleCues.isEmpty()) return ""

            val lines = ArrayList<String>(eligibleCues.size)
            var lastText: String? = null
            for (cue in eligibleCues) {
                if (cue.text == lastText) continue
                lastText = cue.text
                val ts = formatBlockTime(cue.startSec.toInt().coerceAtLeast(0))
                lines += "$ts ${cue.text}"
            }
            if (lines.isEmpty()) return ""

            val selected = ArrayList<String>()
            var totalChars = 0
            for (i in lines.lastIndex downTo 0) {
                val line = lines[i]
                val extra = if (selected.isEmpty()) line.length else line.length + 1
                if (totalChars + extra > maxChars) {
                    if (selected.isEmpty()) {
                        selected += line.take(maxChars).trimEnd()
                    }
                    break
                }
                selected += line
                totalChars += extra
            }
            selected.reverse()
            return selected.joinToString("\n")
        }

        /**
         * Returns `(cueStartSec, cleanText)` for the first dialogue cue in [srtFile] starting
         * within `[positionSec, positionSec + 30.0]`, used by 1-tap "Tap When They Speak" subtitle sync.
         */
        fun findNextCueAfter(
            srtFile: File,
            positionSec: Double
        ): Pair<Double, String>? {
            if (!srtFile.isFile || !positionSec.isFinite() || srtFile.length() > 2_000_000L) return null
            val rawText = runCatching { srtFile.readText(StandardCharsets.UTF_8) }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: return null
            val upperSec = positionSec + 30.0
            val match = parseSrt(rawText)
                .asSequence()
                .filter { it.startSec >= positionSec && it.startSec <= upperSec }
                .minByOrNull { it.startSec }
                ?: return null
            return match.startSec to match.text
        }

        private fun formatBlockTime(totalSec: Int): String {
            val h = totalSec / 3600
            val m = (totalSec % 3600) / 60
            val s = totalSec % 60
            return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
        }
    }
}
