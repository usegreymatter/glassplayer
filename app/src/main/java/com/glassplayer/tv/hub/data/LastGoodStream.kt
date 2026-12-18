package com.glassplayer.tv.hub.data

import java.io.File

/**
 * The identity of the version that last played fine for a title. It deliberately holds NO url, token,
 * host or path: addon links often embed the user's debrid key, so only what is needed to re-match the
 * version in a fresh scrape is kept.
 */
data class LastGoodStream(
    val infoHash: String,
    val fileIdx: Int?,
    val sourceId: String,
    val provider: String,
    val sizeBytes: Long?,
    /** Hash of the release name, to re-match addon streams that have no info hash. */
    val nameHash: String,
    val savedAtMs: Long
)

object LastGoodStreams {
    const val MAX_AGE_MS = 30L * 24L * 60L * 60L * 1000L
    const val MAX_ENTRIES = 200
    private const val HEADER = "v1"
    private const val FIELD_COUNT = 8

    /** One key per title (and episode); the profile is the directory the store lives in. */
    fun key(mediaType: String, tmdbId: Int, season: Int?, episode: Int?): String =
        "${clean(mediaType)}:$tmdbId:${season ?: 0}:${episode ?: 0}"

    /** Builds the identity of [stream]; never reads [ScraperStream.directUrl]. */
    fun identityOf(stream: ScraperStream, provider: String?, nowMs: Long): LastGoodStream =
        LastGoodStream(
            infoHash = stream.infoHash.trim().lowercase().let { if (isPlainToken(it)) it else "" },
            fileIdx = stream.fileIdx,
            sourceId = safeLabel(stream.source),
            provider = safeLabel(provider.orEmpty()),
            sizeBytes = stream.sizeBytes?.takeIf { it > 0L },
            nameHash = nameHashOf(stream),
            savedAtMs = nowMs
        )

    fun nameHashOf(stream: ScraperStream): String {
        val name = (stream.filename?.takeIf { it.isNotBlank() } ?: stream.title).trim().lowercase()
        return if (name.isEmpty()) "" else Integer.toHexString(name.hashCode())
    }

    /** True when [stream] is the version [id] describes. */
    fun matches(id: LastGoodStream, stream: ScraperStream): Boolean {
        if (id.infoHash.isNotEmpty()) {
            return stream.infoHash.trim().equals(id.infoHash, ignoreCase = true) && stream.fileIdx == id.fileIdx
        }
        // No hash (addon direct stream): same addon, same size and same release name
        return id.nameHash.isNotEmpty() &&
            stream.infoHash.isBlank() &&
            safeLabel(stream.source) == id.sourceId &&
            stream.sizeBytes?.takeIf { it > 0L } == id.sizeBytes &&
            nameHashOf(stream) == id.nameHash
    }

    /** Moves the first match of [id] to the front, keeping the rest in order. No id, stale id or no match: unchanged. */
    fun promote(ranked: List<RankedStream>, id: LastGoodStream?, nowMs: Long): List<RankedStream> =
        promoteReporting(ranked, id, nowMs).first

    /** Like [promote], also reporting whether a fresh last-good entry matched (true when it was already rank 0). */
    fun promoteReporting(ranked: List<RankedStream>, id: LastGoodStream?, nowMs: Long): Pair<List<RankedStream>, Boolean> {
        if (id == null || nowMs - id.savedAtMs > MAX_AGE_MS) return ranked to false
        val index = ranked.indexOfFirst { matches(id, it.stream) }
        if (index < 0) return ranked to false
        if (index == 0) return ranked to true
        return (listOf(ranked[index]) + ranked.filterIndexed { i, _ -> i != index }) to true
    }

    fun encode(entries: Map<String, LastGoodStream>): String = buildString {
        append(HEADER).append('\n')
        for ((key, v) in entries) {
            append(
                listOf(
                    clean(key), v.infoHash, (v.fileIdx ?: -1).toString(), v.sourceId, v.provider,
                    (v.sizeBytes ?: -1L).toString(), v.nameHash, v.savedAtMs.toString()
                ).joinToString("\t")
            ).append('\n')
        }
    }

    fun decode(text: String): LinkedHashMap<String, LastGoodStream> {
        val out = LinkedHashMap<String, LastGoodStream>()
        val lines = text.lineSequence().toList()
        if (lines.firstOrNull() != HEADER) return out
        for (line in lines.drop(1)) {
            val f = line.split('\t')
            if (f.size != FIELD_COUNT) continue
            val savedAt = f[7].toLongOrNull() ?: continue
            out[f[0]] = LastGoodStream(
                infoHash = f[1],
                fileIdx = f[2].toIntOrNull()?.takeIf { it >= 0 },
                sourceId = f[3],
                provider = f[4],
                sizeBytes = f[5].toLongOrNull()?.takeIf { it > 0L },
                nameHash = f[6],
                savedAtMs = savedAt
            )
        }
        return out
    }

    private fun clean(s: String): String = s.replace(Regex("[\\t\\r\\n]"), " ").trim()

    private fun isPlainToken(s: String): Boolean = s.all { it.isLetterOrDigit() }

    private val SAFE_LABEL = Regex("[A-Za-z0-9 _+-]{1,40}")
    private val LONG_TOKEN = Regex("[A-Za-z0-9_-]{24,}")

    /** Short plain label (letters, digits, space, _ + -); anything host/path/IP/query-like or key-like is dropped. */
    private fun safeLabel(s: String): String {
        val t = clean(s)
        return if (SAFE_LABEL.matches(t) && !LONG_TOKEN.containsMatchIn(t)) t else ""
    }
}

/**
 * Per-profile file store for [LastGoodStream]s. [dirProvider] returns the active profile's directory
 * each call, so a profile switch reloads from that profile's own file.
 */
class LastGoodStreamStore(private val dirProvider: () -> File) {
    private val entries = LinkedHashMap<String, LastGoodStream>()
    private var loadedFrom: String? = null

    @Synchronized
    fun get(key: String): LastGoodStream? {
        ensureLoaded()
        return entries[key]
    }

    @Synchronized
    fun put(key: String, stream: LastGoodStream) {
        val file = ensureLoaded()
        entries.remove(key)
        entries[key] = stream
        while (entries.size > LastGoodStreams.MAX_ENTRIES) {
            entries.remove(entries.keys.first())
        }
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(LastGoodStreams.encode(entries), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(LastGoodStreams.encode(entries), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun ensureLoaded(): File {
        val file = File(dirProvider(), FILE_NAME)
        if (loadedFrom != file.path) {
            entries.clear()
            val raw = file.takeIf { it.exists() }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }
            if (raw != null) entries.putAll(LastGoodStreams.decode(raw))
            loadedFrom = file.path
        }
        return file
    }

    companion object {
        const val FILE_NAME = "hub_last_good_streams.txt"
    }
}
