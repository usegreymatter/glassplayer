package com.glassplayer.tv.hub.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** What one successful rating lookup learned. A null [certification] means TMDB has no rating. */
data class RatingEvidence(val certification: String?, val genres: List<String>)

/** "movie" or "tv", or null for anything else. */
internal fun ratingMediaType(mediaType: String): String? =
    mediaType.lowercase().takeIf { it == "movie" || it == "tv" }

/**
 * Persisted rating evidence, keyed by media type + TMDB id. Only successful answers are stored: a found
 * rating lives [FOUND_TTL_MS], "no rating" lives [NONE_TTL_MS]. A damaged or unreadable file is no evidence.
 */
class RatingStore(
    private val file: File,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private data class Entry(val evidence: RatingEvidence, val storedAtMs: Long)

    private var entries: HashMap<String, Entry>? = null

    @Synchronized
    fun get(mediaType: String, tmdbId: Int): RatingEvidence? {
        val type = ratingMediaType(mediaType) ?: return null
        return loaded()["$type:$tmdbId"]?.takeIf { isFresh(it) }?.evidence
    }

    @Synchronized
    fun put(mediaType: String, tmdbId: Int, evidence: RatingEvidence) {
        val type = ratingMediaType(mediaType) ?: return
        if (tmdbId <= 0) return
        val all = loaded()
        all["$type:$tmdbId"] = Entry(evidence, clock())
        all.values.removeAll { !isFresh(it) }
        if (all.size > MAX_ENTRIES) {
            all.entries.sortedBy { it.value.storedAtMs }.take(all.size - MAX_ENTRIES)
                .map { it.key }.forEach { all.remove(it) }
        }
        save(all)
    }

    /** A timestamp from the future (clock moved back) is not trusted. */
    private fun isFresh(entry: Entry): Boolean {
        val ttl = if (entry.evidence.certification == null) NONE_TTL_MS else FOUND_TTL_MS
        return clock() - entry.storedAtMs in 0 until ttl
    }

    private fun loaded(): HashMap<String, Entry> =
        entries ?: (runCatching { read() }.getOrNull() ?: HashMap()).also { entries = it }

    private fun read(): HashMap<String, Entry> {
        val out = HashMap<String, Entry>()
        if (!file.isFile) return out
        val root = JSONObject(file.readText(Charsets.UTF_8))
        for (key in root.keys()) {
            val obj = root.getJSONObject(key)
            val verdict = obj.get("c") as String
            require(verdict in STORED_VERDICTS)
            val names = obj.getJSONArray("g")
            val genres = List(names.length()) { names.get(it) as String }
            out[key] = Entry(RatingEvidence(verdict.ifEmpty { null }, genres), obj.getLong("at"))
        }
        return out
    }

    private fun save(all: Map<String, Entry>) {
        runCatching {
            val root = JSONObject()
            for ((key, entry) in all) {
                root.put(
                    key,
                    JSONObject()
                        .put("c", entry.evidence.certification.orEmpty())
                        .put("g", JSONArray(entry.evidence.genres))
                        .put("at", entry.storedAtMs)
                )
            }
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.delete()
                if (!tmp.renameTo(file)) tmp.delete()
            }
        }
    }

    companion object {
        const val FOUND_TTL_MS = 30L * 24L * 60L * 60L * 1000L
        const val NONE_TTL_MS = 3L * 24L * 60L * 60L * 1000L
        private const val MAX_ENTRIES = 5_000
        private val STORED_VERDICTS = setOf("", "PG", "R")
    }
}
