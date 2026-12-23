package com.glassplayer.tv

import android.os.SystemClock
import android.util.Log

/**
 * Stage timestamps for one "press play" -> first rendered frame, in logcat tag `GPStartup`.
 * Pure (clock and sink injected) so it is unit-testable. It never emits a URL, token, host or path:
 * every value goes through [safeValue].
 */
class StartupTimeline(
    private val clock: () -> Long,
    private val sink: (String) -> Unit
) {
    private var pressId = 0
    private var t0 = -1L
    private var active = false

    /** Starts a new press (stale or not), ending one still in flight. Returns its id. */
    @Synchronized
    fun begin(src: String, title: String, resumeMs: Long): Int {
        finish("replaced")
        pressId += 1
        t0 = clock()
        active = true
        sink(formatLine(pressId, 0L, "t0", listOf("src" to src, "title" to title.take(TITLE_MAX), "resumeMs" to resumeMs)))
        return pressId
    }

    /** Starts a press only if none is in flight (or the old one is stale). */
    @Synchronized
    fun beginIfIdle(src: String, title: String, resumeMs: Long): Int =
        if (active && clock() - t0 < STALE_MS) pressId else begin(src, title, resumeMs)

    /** Logs [stage] with +ms since the press. No-op (false) when no press is in flight. */
    @Synchronized
    fun mark(stage: String, vararg fields: Pair<String, Any?>): Boolean {
        if (!active) return false
        sink(formatLine(pressId, (clock() - t0).coerceAtLeast(0L), stage, fields.toList()))
        return true
    }

    /** Logs the last stage of a press and ends it, so later engine events of the same playback stay silent. */
    @Synchronized
    fun finish(stage: String, vararg fields: Pair<String, Any?>): Boolean {
        val logged = mark(stage, *fields)
        active = false
        return logged
    }

    /** [finish], only while press [id] is still the current one: a late end never touches a newer press. */
    @Synchronized
    fun finishPress(id: Int, stage: String, vararg fields: Pair<String, Any?>): Boolean =
        id == pressId && finish(stage, *fields)

    @Synchronized
    fun isActive(): Boolean = active

    companion object {
        const val STALE_MS = 60_000L
        private const val TITLE_MAX = 36
        private const val VALUE_MAX = 48
        private const val KEY_MAX = 32

        private val WHITESPACE = Regex("\\s+")
        private val KEY_CHARS = Regex("[^A-Za-z0-9_]")
        // Anything that could be a link, host, path, query, IP or long token/hash is dropped
        private val SENSITIVE = Regex(
            "(?i)(://|www\\.|[a-z0-9-]+\\.(com|net|org|io|tv|xyz|app|dev|me|cc|to|info|co|fun|club)\\b|" +
                "[?&][a-z0-9_]+=|/[^/\\s]+/|\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}|[a-z0-9_-]{24,})"
        )

        fun safeValue(value: Any?): String {
            // Checked on the raw text so a spaced title is never mistaken for one long token
            val raw = value?.toString().orEmpty().trim()
            if (raw.isEmpty()) return "-"
            if (SENSITIVE.containsMatchIn(raw)) return "<redacted>"
            return raw.replace(WHITESPACE, "_").take(VALUE_MAX)
        }

        fun formatLine(pressId: Int, sinceMs: Long, stage: String, fields: List<Pair<String, Any?>>): String {
            val sb = StringBuilder()
            sb.append("id=").append(pressId).append(" +").append(sinceMs).append("ms ").append(safeKey(stage))
            for ((k, v) in fields) {
                sb.append(' ').append(safeKey(k)).append('=').append(safeValue(v))
            }
            return sb.toString()
        }

        /** Stage and field names are code constants; a link-like or token-like one is dropped, not sanitised into the log. */
        fun safeKey(key: String): String {
            val raw = key.trim()
            if (SENSITIVE.containsMatchIn(raw)) return "redacted"
            return raw.replace(KEY_CHARS, "_").take(KEY_MAX)
        }
    }
}

/**
 * The only part of a VIEW-intent URI that may reach GPStartup: the last path segment (a file name such as
 * `clip.mp4`). Scheme, host/IP, port, userinfo, query and fragment are never read. Anything that still looks like a
 * link, key or token yields "" (logged as "-"). Pure; no Android classes.
 */
fun startupTitleFromUri(raw: String?): String {
    var s = raw?.trim().orEmpty()
    if (s.isEmpty()) return ""
    s = s.substringBefore('#').substringBefore('?')
    val schemeEnd = s.indexOf("://")
    if (schemeEnd >= 0) {
        val afterScheme = s.substring(schemeEnd + 3)
        val slash = afterScheme.indexOf('/')
        if (slash < 0) return "" // host only: no path segment
        s = afterScheme.substring(slash) // drop authority (host, IP, port, userinfo)
    }
    val segment = s.trimEnd('/').substringAfterLast('/').trim()
    if (segment.isEmpty() || segment.contains(':') || segment.contains('@')) return ""
    if (StartupTimeline.safeValue(segment) == "<redacted>") return ""
    return segment.take(36)
}

/** Process-wide timeline used by the hub and the engines. */
object GPStartup {
    const val TAG = "GPStartup"

    private val timeline = StartupTimeline(SystemClock::elapsedRealtime) { line -> Log.i(TAG, line) }

    fun begin(src: String, title: String, resumeMs: Long): Int = timeline.begin(src, title, resumeMs)

    fun finishPress(id: Int, stage: String, vararg fields: Pair<String, Any?>) {
        timeline.finishPress(id, stage, *fields)
    }

    fun mark(stage: String, vararg fields: Pair<String, Any?>) {
        timeline.mark(stage, *fields)
    }

    fun finish(stage: String, vararg fields: Pair<String, Any?>) {
        timeline.finish(stage, *fields)
    }
}
