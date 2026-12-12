package com.glassplayer.tv.hub.data

import org.json.JSONArray
import org.json.JSONObject

enum class SkipCategory {
    NUDITY,
    SEX,
    GORE,
    PROFANITY,
    INTRO,
    CUSTOM
}

enum class SkipAction {
    SKIP,
    MUTE,
    WARN
}

data class FamilySkipRange(
    val startSec: Double,
    val endSec: Double,
    val category: SkipCategory,
    val action: SkipAction,
    val label: String = ""
)

/**
 * Pure, unit-testable Family-Safe Skip Engine for GlassPlayer.
 *
 * Supports:
 * - Standard MPlayer EDL files (`startSec endSec actionCode`)
 * - JSON skip lists (array or `{"segments": [...]}`)
 * - Offline `.srt` subtitle profanity detection & text censoring
 * - Active skip-range lookup for playback hooks
 */
object FamilySkipEngine {

    private val SRT_TIMESTAMP_REGEX = Regex(
        """(\d{1,2}):(\d{2}):(\d{2})[,.](\d{3})\s*-->\s*(\d{1,2}):(\d{2}):(\d{2})[,.](\d{3})"""
    )

    private val SUBTITLE_TAG_REGEX = Regex("""<[^>]+>|\{\\[^}]+\}""")

    private val PROFANITY_REGEX = Regex(
        pattern = """\b(?:motherfuck(?:er|ers|ing)?|fuck(?:er|ers|ing|ed|s)?|bullshit|shit(?:s|ty|ting|ted)?|bitch(?:es|ing|ed|y)?|asshole(?:s)?|bastard(?:s)?|cunt(?:s)?|cocksucker(?:s)?|cock(?:s)?|dickhead(?:s)?|dick(?:s)?|pussy|whore(?:s)?|slut(?:s)?|goddamn(?:it)?|wanker(?:s)?|twat(?:s)?|prick(?:s)?)\b""",
        option = RegexOption.IGNORE_CASE
    )

    /**
     * Parses standard MPlayer EDL lines: `startSec endSec actionCode`.
     * - `0` = [SkipAction.SKIP]
     * - `1` = [SkipAction.MUTE]
     * - `2` = [SkipAction.WARN]
     *
     * Ignores comments (`#`, `//`, `;`), blank/malformed lines, negative starts,
     * and ranges where `endSec <= startSec`.
     */
    fun parseEdl(edlText: String): List<FamilySkipRange> {
        if (edlText.isBlank()) return emptyList()
        val cleaned = edlText.removePrefix("\uFEFF")
        val ranges = mutableListOf<FamilySkipRange>()

        for (rawLine in cleaned.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() ||
                trimmed.startsWith("#") ||
                trimmed.startsWith("//") ||
                trimmed.startsWith(";")
            ) {
                continue
            }

            val commentIdx = trimmed.indexOf('#')
            val codePart = if (commentIdx >= 0) trimmed.substring(0, commentIdx).trim() else trimmed
            val commentLabel = if (commentIdx >= 0) trimmed.substring(commentIdx + 1).trim() else ""

            val parts = codePart.split(Regex("""\s+"""))
            if (parts.size < 3) continue

            val startSec = parts[0].toDoubleOrNull() ?: continue
            val endSec = parts[1].toDoubleOrNull() ?: continue
            val actionCode = parts[2].toIntOrNull() ?: continue

            if (!startSec.isFinite() || !endSec.isFinite() || startSec < 0.0 || endSec <= startSec) {
                continue
            }

            val action = when (actionCode) {
                0 -> SkipAction.SKIP
                1 -> SkipAction.MUTE
                2 -> SkipAction.WARN
                else -> continue
            }

            val category = when (action) {
                SkipAction.MUTE -> SkipCategory.PROFANITY
                SkipAction.SKIP, SkipAction.WARN -> SkipCategory.CUSTOM
            }

            val label = commentLabel.ifBlank {
                when (action) {
                    SkipAction.SKIP -> "Scene Skip"
                    SkipAction.MUTE -> "Muted"
                    SkipAction.WARN -> "Scene Warning"
                }
            }

            ranges += FamilySkipRange(
                startSec = startSec,
                endSec = endSec,
                category = category,
                action = action,
                label = label
            )
        }

        return ranges.sortedBy { it.startSec }
    }

    /**
     * Parses a JSON array or an object containing a `"segments"` array of:
     * `{ "start": Double, "end": Double, "category": String, "action": String?, "label": String? }`.
     *
     * Malformed JSON or invalid entries (`end <= start`, missing/NaN bounds) are safely skipped.
     */
    fun parseSkipJson(jsonText: String): List<FamilySkipRange> {
        val trimmed = jsonText.removePrefix("\uFEFF").trim()
        if (trimmed.isEmpty()) return emptyList()

        val array: JSONArray = try {
            when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> JSONObject(trimmed).optJSONArray("segments") ?: return emptyList()
                else -> return emptyList()
            }
        } catch (_: Throwable) {
            return emptyList()
        }

        val ranges = mutableListOf<FamilySkipRange>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val startSec = obj.optDouble("start", Double.NaN)
            val endSec = obj.optDouble("end", Double.NaN)
            if (!startSec.isFinite() || !endSec.isFinite() || startSec < 0.0 || endSec <= startSec) {
                continue
            }

            val rawCategory = if (obj.isNull("category")) "" else obj.optString("category", "").trim()
            val category = SkipCategory.entries.firstOrNull {
                it.name.equals(rawCategory, ignoreCase = true)
            } ?: SkipCategory.CUSTOM

            val rawAction = if (obj.isNull("action")) "" else obj.optString("action", "").trim()
            val action = SkipAction.entries.firstOrNull {
                it.name.equals(rawAction, ignoreCase = true)
            } ?: if (category == SkipCategory.PROFANITY) SkipAction.MUTE else SkipAction.SKIP

            val label = if (obj.isNull("label")) "" else obj.optString("label", "").trim()

            ranges += FamilySkipRange(
                startSec = startSec,
                endSec = endSec,
                category = category,
                action = action,
                label = label
            )
        }

        return ranges.sortedBy { it.startSec }
    }

    /**
     * Scans `.srt` cue blocks (`HH:MM:SS,mmm --> HH:MM:SS,mmm`), detects common strong
     * profanity words (word-boundary, case-insensitive), and returns mute ranges.
     */
    fun parseSrtProfanityRanges(srtText: String): List<FamilySkipRange> {
        if (srtText.isBlank()) return emptyList()
        val cleaned = srtText.removePrefix("\uFEFF")
        val lines = cleaned.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val ranges = mutableListOf<FamilySkipRange>()

        var i = 0
        while (i < lines.size) {
            val match = SRT_TIMESTAMP_REGEX.find(lines[i])
            if (match == null) {
                i++
                continue
            }

            val startSec = hmsMsToSeconds(
                match.groupValues[1],
                match.groupValues[2],
                match.groupValues[3],
                match.groupValues[4]
            )
            val endSec = hmsMsToSeconds(
                match.groupValues[5],
                match.groupValues[6],
                match.groupValues[7],
                match.groupValues[8]
            )

            i++
            val cueTextBuilder = StringBuilder()
            while (i < lines.size && lines[i].isNotBlank() && SRT_TIMESTAMP_REGEX.find(lines[i]) == null) {
                if (cueTextBuilder.isNotEmpty()) cueTextBuilder.append(' ')
                cueTextBuilder.append(lines[i])
                i++
            }

            if (startSec >= 0.0 && endSec > startSec && cueTextBuilder.isNotEmpty()) {
                val plainText = SUBTITLE_TAG_REGEX.replace(cueTextBuilder.toString(), " ")
                if (PROFANITY_REGEX.containsMatchIn(plainText)) {
                    ranges += FamilySkipRange(
                        startSec = startSec,
                        endSec = endSec,
                        category = SkipCategory.PROFANITY,
                        action = SkipAction.MUTE,
                        label = "Profanity"
                    )
                }
            }
        }

        return ranges.sortedBy { it.startSec }
    }

    /**
     * Masks flagged profanity words cleanly (e.g. `fuck` -> `f***`, `Shit` -> `S***`)
     * while leaving surrounding punctuation and non-profanity text intact.
     */
    fun censorSubtitleText(text: String): String {
        if (text.isEmpty()) return text
        return PROFANITY_REGEX.replace(text) { match ->
            val word = match.value
            if (word.length <= 1) "*" else word.first() + "*".repeat(word.length - 1)
        }
    }

    /**
     * Coalesces overlapping or near-adjacent [SkipAction.SKIP] ranges (within [adjacencyToleranceSec])
     * so seeking past an active skip range always lands past the entire contiguous skip block
     * without ping-pong re-triggering. Non-SKIP ranges (`MUTE`, `WARN`) are preserved as-is.
     */
    fun mergeOverlappingSkipRanges(
        ranges: List<FamilySkipRange>,
        adjacencyToleranceSec: Double = 0.5
    ): List<FamilySkipRange> {
        if (ranges.size <= 1) return ranges
        val tolerance = adjacencyToleranceSec.coerceAtLeast(0.0)
        val skipRanges = ranges.filter { it.action == SkipAction.SKIP }.sortedBy { it.startSec }
        val otherRanges = ranges.filter { it.action != SkipAction.SKIP }

        val mergedSkips = mutableListOf<FamilySkipRange>()
        for (range in skipRanges) {
            val prev = mergedSkips.lastOrNull()
            if (prev != null && range.startSec <= prev.endSec + tolerance) {
                val mergedLabel = prev.label.ifBlank { range.label }
                mergedSkips[mergedSkips.lastIndex] = prev.copy(
                    endSec = maxOf(prev.endSec, range.endSec),
                    label = mergedLabel
                )
            } else {
                mergedSkips += range
            }
        }
        return (mergedSkips + otherRanges).sortedBy { it.startSec }
    }

    private fun actionPriority(action: SkipAction): Int = when (action) {
        SkipAction.SKIP -> 0
        SkipAction.MUTE -> 1
        SkipAction.WARN -> 2
    }

    /**
     * Returns the highest-priority [FamilySkipRange] active at [positionSec] whose category is in
     * [enabledCategories], using half-open `[startSec, endSec)` bounds so seeking to
     * `endSec` cleanly exits the range without re-triggering.
     *
     * Priority order: [SkipAction.SKIP] > [SkipAction.MUTE] > [SkipAction.WARN].
     * Overlapping or near-adjacent enabled [SkipAction.SKIP] ranges are coalesced so jumping past
     * a skip range always lands past the entire contiguous block.
     */
    fun findActiveRange(
        positionSec: Double,
        ranges: List<FamilySkipRange>,
        enabledCategories: Set<SkipCategory>
    ): FamilySkipRange? {
        if (!positionSec.isFinite() || enabledCategories.isEmpty() || ranges.isEmpty()) return null
        val enabledRanges = ranges.filter { it.category in enabledCategories }
        if (enabledRanges.isEmpty()) return null

        val normalized = mergeOverlappingSkipRanges(enabledRanges)
        var best: FamilySkipRange? = null
        for (range in normalized) {
            if (positionSec >= range.startSec && positionSec < range.endSec) {
                if (best == null || actionPriority(range.action) < actionPriority(best.action)) {
                    best = range
                    if (best.action == SkipAction.SKIP) break
                }
            }
        }
        return best
    }

    private fun hmsMsToSeconds(h: String, m: String, s: String, ms: String): Double {
        val hours = h.toLongOrNull() ?: return -1.0
        val minutes = m.toLongOrNull() ?: return -1.0
        val seconds = s.toLongOrNull() ?: return -1.0
        val millis = ms.toLongOrNull() ?: return -1.0
        return hours * 3600.0 + minutes * 60.0 + seconds + (millis / 1000.0)
    }
}
