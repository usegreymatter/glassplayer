package com.glassplayer.tv.hub.data

import kotlin.math.abs

/** How far a pre-launch probe got: only [PROVEN] means the server vouched for a real, full-size file. */
enum class ProbeVerdict { PROVEN, PLACEHOLDER, NOT_PROVEN }

/** What the scrape says the file should be, to compare with the size the server reports. */
data class ExpectedStream(val isMovie: Boolean, val sizeBytes: Long?)

/**
 * Pure rules for the pre-launch placeholder probe (no Android, no network). A timeout or an unknown
 * size is [ProbeVerdict.NOT_PROVEN], never proven; a wrong size is a [ProbeVerdict.PLACEHOLDER].
 */
object StreamProbePolicy {
    const val MOVIE_MIN_BYTES = 1L * 1024L * 1024L * 1024L
    const val SIZE_TOLERANCE = 0.15
    const val TOP_N = 3
    const val BUDGET_MS = 7_000L

    /** Movie: at least 1 GB. Any title with a known expected size: within +-15 % of it. */
    fun sizeAcceptable(totalBytes: Long, expected: ExpectedStream): Boolean {
        if (expected.isMovie && totalBytes < MOVIE_MIN_BYTES) return false
        val exp = expected.sizeBytes
        if (exp != null && exp > 0L) {
            if (abs(totalBytes - exp).toDouble() > exp.toDouble() * SIZE_TOLERANCE) return false
        }
        return true
    }

    /**
     * Verdict for an answered probe. With no [expected] size only the legacy placeholder signals apply
     * (redirect name, HTTP error, tiny clip); with one, an unknown total size is not proof.
     */
    fun classifyResponse(
        finalUrl: String,
        httpCode: Int,
        contentType: String?,
        totalBytes: Long?,
        expected: ExpectedStream?
    ): ProbeVerdict {
        if (DirectStreamProber.isSuspectedPlaceholderResponse(finalUrl, httpCode, contentType, totalBytes)) {
            return ProbeVerdict.PLACEHOLDER
        }
        if (expected == null) return ProbeVerdict.PROVEN
        if (totalBytes == null) return ProbeVerdict.NOT_PROVEN
        return if (sizeAcceptable(totalBytes, expected)) ProbeVerdict.PROVEN else ProbeVerdict.PLACEHOLDER
    }

    /**
     * Reorders the top [topN] by verdict. [verdicts] is index-aligned with [candidates]; null means the
     * candidate cannot be probed (it resolves through the debrid API) and keeps its rank like a proven one.
     * Order: proven/unprobeable, not proven, everything past [topN], then known placeholders last.
     */
    fun <T> orderByVerdict(candidates: List<T>, verdicts: List<ProbeVerdict?>, topN: Int = TOP_N): List<T> {
        val n = minOf(topN, candidates.size, verdicts.size)
        if (n <= 0) return candidates
        val good = ArrayList<T>()
        val maybe = ArrayList<T>()
        val bad = ArrayList<T>()
        for (i in 0 until n) {
            when (verdicts[i]) {
                null, ProbeVerdict.PROVEN -> good.add(candidates[i])
                ProbeVerdict.NOT_PROVEN -> maybe.add(candidates[i])
                ProbeVerdict.PLACEHOLDER -> bad.add(candidates[i])
            }
        }
        return good + maybe + candidates.drop(n) + bad
    }
}
