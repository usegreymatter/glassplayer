package com.glassplayer.tv.hub.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Lightweight, 100%-local diagnostic "Flight Recorder" for GlassPlayer TV.
 *
 * - Keeps a bounded in-memory ring buffer of the last [MAX_ENTRIES] high-signal events (~30 KB).
 * - Persists asynchronously to a single local file so recent playback/addon/crash history survives
 *   app restarts and Android logcat rotation.
 * - Strictly redacts API keys, bearer tokens, query parameters, and signed stream URL paths before
 *   any string is stored or exported.
 */
object FlightRecorder {

    enum class Category {
        PLAYBACK,
        STREAM,
        SUBTITLE,
        NETWORK,
        SYSTEM,
        CRASH
    }

    enum class Level {
        INFO,
        WARN,
        ERROR
    }

    data class Entry(
        val tsMs: Long,
        val category: Category,
        val level: Level,
        val event: String,
        val detail: String
    )

    data class Summary(
        val totalEvents: Int,
        val warnCount: Int,
        val errorCount: Int,
        val crashCount: Int,
        val lastTtffMs: Long?,
        val lastEngine: String?,
        val lastError: String?
    )

    const val MAX_ENTRIES = 250
    const val MAX_PERF_ENTRIES = 60
    private val PERF_EVENTS = setOf("screen_frames", "screen_open")
    private const val MAX_EVENT_LEN = 64
    private const val MAX_DETAIL_LEN = 240

    private val lock = Any()
    private val ring = ArrayDeque<Entry>(MAX_ENTRIES)
    private val diskWriter = Executors.newSingleThreadExecutor { r ->
        Thread(r, "GlassPlayer-FlightLog").apply { isDaemon = true }
    }
    private val flushScheduled = AtomicBoolean(false)

    @Volatile
    private var storageFile: File? = null

    @Volatile
    private var appVersionLabel: String = "unknown"

    @Volatile
    private var deviceSummaryLabel: String = "unknown"

    @Volatile
    private var crashHandlerInstalled: Boolean = false

    // Redaction regexes compiled once
    private val URL_REGEX = Regex("""(?i)\b(https?://)([^/\s"'<>?#]+)(\S*)""")
    private const val URL_TRAILING_PUNCT = ")],.;}\"'<>"
    private val BEARER_REGEX = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+""")
    private val OPENAI_KEY_REGEX = Regex("""\bsk-[A-Za-z0-9_-]{12,}\b""")
    private val SENSITIVE_KV_REGEX = Regex(
        """(?i)\b(api[_-]?key|apikey|token|access[_-]?token|refresh[_-]?token|secret|password|authorization|auth|key)\s*([=:])\s*([^\s,&;'"}\]]+)"""
    )
    private val LONG_OPAQUE_TOKEN_REGEX = Regex("""(?<=[=:/])[A-Za-z0-9_-]{28,}\b""")

    // JSON-quoted secrets ("apikey":"...") slip past SENSITIVE_KV_REGEX because of the closing
    // quote after the name. "key"/"auth" must be the whole name (or a known provider's) so fields
    // like "monkey" stay readable.
    private const val JSON_SECRET_NAME =
        """(?:[A-Za-z0-9_-]*(?:api[_-]?key|token|secret|password|authorization)""" +
            """|(?:openai|tmdb|subdl|opensubtitles|rd|torbox|alldebrid|premiumize|trakt|debrid)[_-]?key|key|auth)"""
    private val JSON_SECRET_REGEX = Regex(
        """(?i)("$JSON_SECRET_NAME"\s*:\s*")(?:\\.|[^"\\])+"""
    )
    // Same, for JSON that was itself embedded in a string: \"apikey\":\"...\"
    private val ESCAPED_JSON_SECRET_REGEX = Regex(
        """(?i)(\\"$JSON_SECRET_NAME\\"\s*:\s*\\")(?:(?!\\")[^"])+"""
    )

    fun init(
        file: File,
        appVersion: String = "",
        deviceSummary: String = "",
        installCrashHandler: Boolean = true,
        loadInBackground: Boolean = false
    ) {
        val latch = CountDownLatch(1)
        inFlightLoadDone.getAndSet(latch)?.countDown()
        pendingLoad.set(file)
        storageFile = file
        if (appVersion.isNotBlank()) appVersionLabel = appVersion.trim()
        if (deviceSummary.isNotBlank()) deviceSummaryLabel = deviceSummary.trim()
        if (loadInBackground) diskWriter.execute { loadPending() } else loadPending()
        if (installCrashHandler && !crashHandlerInstalled) {
            installUncaughtCrashBreadcrumbHandler()
        }
    }

    fun record(
        category: Category,
        event: String,
        detail: String = "",
        level: Level = Level.INFO,
        tsMs: Long = System.currentTimeMillis()
    ) {
        val cleanEvent = redact(event).take(MAX_EVENT_LEN).ifBlank { "event" }
        val cleanDetail = redact(detail).take(MAX_DETAIL_LEN)
        val entry = Entry(
            tsMs = tsMs,
            category = category,
            level = level,
            event = cleanEvent,
            detail = cleanDetail
        )
        synchronized(lock) {
            // Periodic smoothness lines must never push crash or playback history out of the ring.
            if (cleanEvent in PERF_EVENTS && ring.count { it.event in PERF_EVENTS } >= MAX_PERF_ENTRIES) {
                ring.remove(ring.first { it.event in PERF_EVENTS })
            }
            if (ring.size >= MAX_ENTRIES) {
                ring.removeFirst()
            }
            ring.addLast(entry)
        }
        scheduleFlush()
    }

    fun playback(event: String, detail: String = "", level: Level = Level.INFO) =
        record(Category.PLAYBACK, event, detail, level)

    fun stream(event: String, detail: String = "", level: Level = Level.INFO) =
        record(Category.STREAM, event, detail, level)

    fun subtitle(event: String, detail: String = "", level: Level = Level.INFO) =
        record(Category.SUBTITLE, event, detail, level)

    fun network(event: String, detail: String = "", level: Level = Level.INFO) =
        record(Category.NETWORK, event, detail, level)

    fun system(event: String, detail: String = "", level: Level = Level.INFO) =
        record(Category.SYSTEM, event, detail, level)

    fun error(
        category: Category,
        event: String,
        detail: String = "",
        throwable: Throwable? = null
    ) {
        val combined = buildString {
            if (detail.isNotBlank()) append(detail.trim())
            if (throwable != null) {
                val errName = throwable.javaClass.simpleName.ifBlank { "Error" }
                val msg = throwable.message?.trim().orEmpty()
                if (isNotEmpty()) append(" | ")
                append(errName)
                if (msg.isNotEmpty()) append(": ").append(msg)
            }
        }
        record(category, event, combined, Level.ERROR)
    }

    fun snapshot(): List<Entry> = synchronized(lock) { ring.toList() }

    fun summary(): Summary {
        val entries = snapshot()
        var warns = 0
        var errors = 0
        var crashes = 0
        var lastTtff: Long? = null
        var lastEngine: String? = null
        var lastErr: String? = null

        for (e in entries) {
            if (e.level == Level.WARN) warns++
            if (e.level == Level.ERROR) {
                errors++
                lastErr = if (e.detail.isNotBlank()) "${e.event}: ${e.detail}" else e.event
            }
            if (e.category == Category.CRASH) crashes++
            if (e.category == Category.PLAYBACK && e.event == "first_frame") {
                val ttffMatch = Regex("""ttff=(\d+)ms""").find(e.detail)
                ttffMatch?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { lastTtff = it }
                val engMatch = Regex("""engine=([A-Za-z0-9_-]+)""").find(e.detail)
                engMatch?.groupValues?.getOrNull(1)?.let { lastEngine = it }
            }
        }
        return Summary(
            totalEvents = entries.size,
            warnCount = warns,
            errorCount = errors,
            crashCount = crashes,
            lastTtffMs = lastTtff,
            lastEngine = lastEngine,
            lastError = lastErr
        )
    }

    fun exportText(): String {
        val entries = snapshot()
        val stats = summary()
        val fmt = utcDateFormat()
        return buildString {
            appendLine("# GlassPlayer Flight Recorder (100% Local · Secrets Redacted)")
            appendLine("# Version: $appVersionLabel")
            appendLine("# Device: $deviceSummaryLabel")
            appendLine("# Generated (UTC): ${fmt.format(Date())}")
            appendLine(
                "# Summary: events=${stats.totalEvents} warnings=${stats.warnCount} " +
                    "errors=${stats.errorCount} crashes=${stats.crashCount}" +
                    (stats.lastEngine?.let { " lastEngine=$it" } ?: "") +
                    (stats.lastTtffMs?.let { " lastTTFF=${it}ms" } ?: "")
            )
            appendLine()
            if (entries.isEmpty()) {
                appendLine("(No events recorded yet)")
            } else {
                for (e in entries) {
                    append('[')
                    append(fmt.format(Date(e.tsMs)))
                    append("] [")
                    append(e.level.name.padEnd(5))
                    append("] [")
                    append(e.category.name.padEnd(8))
                    append("] ")
                    append(e.event)
                    if (e.detail.isNotBlank()) {
                        append(" | ")
                        append(e.detail)
                    }
                    appendLine()
                }
            }
        }
    }

    fun exportJson(): JSONObject {
        val entries = snapshot()
        val stats = summary()
        val fmt = utcDateFormat()
        val arr = JSONArray()
        for (e in entries) {
            arr.put(
                JSONObject()
                    .put("ts", e.tsMs)
                    .put("timeUtc", fmt.format(Date(e.tsMs)))
                    .put("category", e.category.name)
                    .put("level", e.level.name)
                    .put("event", e.event)
                    .put("detail", e.detail)
            )
        }
        return JSONObject()
            .put("version", appVersionLabel)
            .put("device", deviceSummaryLabel)
            .put("generatedUtc", fmt.format(Date()))
            .put("totalEvents", stats.totalEvents)
            .put("warnCount", stats.warnCount)
            .put("errorCount", stats.errorCount)
            .put("crashCount", stats.crashCount)
            .put("lastTtffMs", stats.lastTtffMs ?: JSONObject.NULL)
            .put("lastEngine", stats.lastEngine ?: "")
            .put("lastError", stats.lastError ?: "")
            .put("entries", arr)
    }

    fun clear() {
        clearGeneration.incrementAndGet() // a late load must not bring cleared lines back
        if (pendingLoad.getAndSet(null) != null) {
            inFlightLoadDone.get()?.countDown()
        }
        synchronized(lock) {
            ring.clear()
        }
        val target = storageFile
        if (target != null) {
            runCatching {
                diskWriter.execute { runCatching { target.delete() } }
            }
        }
    }

    /**
     * Strips secrets, API keys, bearer tokens, and full URL paths/queries while keeping
     * hostnames (e.g. `https://comet.elfhosted.com/[redacted]`) for useful diagnostics.
     */
    fun redact(raw: String): String {
        if (raw.isEmpty()) return ""
        var s = raw
            .replace('\r', ' ')
            .replace('\n', ' ')
            .replace('\t', ' ')
            .trim()
        s = URL_REGEX.replace(s) { m ->
            val scheme = m.groupValues[1]
            val host = m.groupValues[2].substringAfterLast('@') // strip any userinfo@
            // A URL is a run of non-whitespace: apostrophes etc. inside the path/query must not end
            // it early (that would leak the remainder). Only trailing sentence punctuation is kept.
            val whole = m.groupValues[3]
            val rest = whole.trimEnd { it in URL_TRAILING_PUNCT }
            val trailing = whole.substring(rest.length)
            if (rest.isEmpty() || rest == "/") "$scheme$host$trailing" else "$scheme$host/[redacted]$trailing"
        }
        s = JSON_SECRET_REGEX.replace(s) { m -> "${m.groupValues[1]}[redacted]" }
        s = ESCAPED_JSON_SECRET_REGEX.replace(s) { m -> "${m.groupValues[1]}[redacted]" }
        s = BEARER_REGEX.replace(s, "Bearer [redacted]")
        s = OPENAI_KEY_REGEX.replace(s, "sk-[redacted]")
        s = SENSITIVE_KV_REGEX.replace(s) { m ->
            "${m.groupValues[1]}${m.groupValues[2]}[redacted]"
        }
        s = LONG_OPAQUE_TOKEN_REGEX.replace(s, "[redacted]")
        return s.replace(Regex("""\s{2,}"""), " ").trim()
    }

    /**
     * Synchronously flushes current entries to disk (used on crash breadcrumbs and tests).
     */
    fun flushBlocking() {
        val target = storageFile ?: return
        loadPending(waitForInFlight = true) // never overwrite the old log before it has been read
        val entries = snapshot()
        runCatching {
            target.parentFile?.mkdirs()
            val payload = buildString {
                for (e in entries) {
                    append(e.tsMs).append('\t')
                    append(e.category.name).append('\t')
                    append(e.level.name).append('\t')
                    append(e.event).append('\t')
                    append(e.detail).append('\n')
                }
            }
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(payload, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun scheduleFlush() {
        if (storageFile == null) return
        if (!flushScheduled.compareAndSet(false, true)) return
        runCatching {
            diskWriter.execute {
                try {
                    Thread.sleep(250L)
                } catch (_: InterruptedException) {
                    // proceed to flush
                } finally {
                    flushScheduled.set(false)
                }
                flushBlocking()
            }
        }.onFailure {
            flushScheduled.set(false)
        }
    }

    internal var readLinesForTesting: ((File) -> List<String>)? = null

    private fun loadFromDisk(file: File, expectedGen: Long) {
        if (!file.exists() || !file.isFile) return
        val loaded = runCatching {
            (readLinesForTesting?.invoke(file) ?: file.readLines(Charsets.UTF_8))
                .takeLast(MAX_ENTRIES)
                .mapNotNull { line -> parseLine(line) }
        }.getOrDefault(emptyList())
        if (loaded.isEmpty()) return
        synchronized(lock) {
            if (clearGeneration.get() != expectedGen) return
            val live = ring.toList() // lines recorded while loading stay, after the older ones
            ring.clear()
            val merged = loaded + live
            // Same cap as record(): the oldest smoothness lines go first, not crash history
            var excess = merged.count { it.event in PERF_EVENTS } - MAX_PERF_ENTRIES
            val capped = merged.filterNot { it.event in PERF_EVENTS && excess-- > 0 }
            for (e in capped.takeLast(MAX_ENTRIES)) ring.addLast(e)
        }
    }

    private val pendingLoad = AtomicReference<File?>(null)
    private val clearGeneration = AtomicLong(0L)
    private val inFlightLoadDone = AtomicReference<CountDownLatch?>(null)

    private fun loadPending(waitForInFlight: Boolean = false) {
        val latch = inFlightLoadDone.get()
        val file = pendingLoad.getAndSet(null)
        if (file != null) {
            val gen = clearGeneration.get()
            try {
                loadFromDisk(file, gen)
            } finally {
                latch?.countDown()
            }
        } else if (waitForInFlight) {
            latch?.await()
        }
    }

    private fun parseLine(line: String): Entry? {
        if (line.isBlank()) return null
        val parts = line.split('\t')
        if (parts.size < 4) return null
        val ts = parts[0].toLongOrNull() ?: return null
        val cat = runCatching { Category.valueOf(parts[1]) }.getOrNull() ?: return null
        val lvl = runCatching { Level.valueOf(parts[2]) }.getOrNull() ?: return null
        val evt = parts[3].take(MAX_EVENT_LEN)
        val det = parts.getOrNull(4).orEmpty().take(MAX_DETAIL_LEN)
        return Entry(ts, cat, lvl, evt, det)
    }

    private fun installUncaughtCrashBreadcrumbHandler() {
        crashHandlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val appFrames = throwable.stackTrace
                    .filter { it.className.startsWith("com.glassplayer.tv") }
                    .take(3)
                    .joinToString(" <- ") { "${it.className.substringAfterLast('.')}:${it.lineNumber}" }
                val detail = buildString {
                    append("thread=").append(thread.name)
                    append(" ex=").append(throwable.javaClass.simpleName)
                    throwable.message?.takeIf { it.isNotBlank() }?.let {
                        append(": ").append(it.take(80))
                    }
                    if (appFrames.isNotBlank()) {
                        append(" at ").append(appFrames)
                    }
                }
                record(Category.CRASH, "uncaught_exception", detail, Level.ERROR)
                flushBlocking()
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun utcDateFormat(): SimpleDateFormat =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

    internal fun resetForTesting() {
        readLinesForTesting = null
        clearGeneration.incrementAndGet()
        if (pendingLoad.getAndSet(null) != null) {
            inFlightLoadDone.get()?.countDown()
        }
        inFlightLoadDone.set(null)
        synchronized(lock) { ring.clear() }
        storageFile = null
        appVersionLabel = "unknown"
        deviceSummaryLabel = "unknown"
    }
}
