package com.glassplayer.tv.hub.data

import java.io.File
import java.security.MessageDigest

/**
 * Small bounded on-disk cache of TMDB JSON response bodies.
 *
 * Why not OkHttp's [okhttp3.Cache]: TMDB v3 puts `api_key` in the query string, and OkHttp persists the
 * full request URL in its journal/entry files. This cache is keyed by a SHA-256 of the *key-free*
 * `path?params` string the client already builds, so no credential ever reaches disk, and
 * the freshness policy ([ttlMsFor]) is ours instead of whatever TMDB sends.
 *
 * Search/find endpoints are never persisted (user queries stay out of the cache dir).
 */
class TmdbDiskCache(
    private val dir: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val clock: () -> Long = System::currentTimeMillis
) {
    data class Hit(val body: String, val ageMs: Long)

    @Synchronized
    fun get(cacheKey: String): Hit? {
        if (!isCacheable(cacheKey)) return null
        val f = fileFor(cacheKey)
        if (!f.isFile) return null
        return runCatching {
            val text = f.readText(Charsets.UTF_8)
            val nl = text.indexOf('\n')
            if (nl <= 0) { f.delete(); return null }
            val storedAt = text.substring(0, nl).toLongOrNull() ?: run { f.delete(); return null }
            Hit(text.substring(nl + 1), (clock() - storedAt).coerceAtLeast(0L))
        }.getOrNull()
    }

    /** Fresh = younger than the endpoint's TTL. */
    fun getFresh(cacheKey: String): String? =
        get(cacheKey)?.takeIf { it.ageMs < ttlMsFor(cacheKey) }?.body

    /** Stale-if-error: anything younger than [STALE_IF_ERROR_MS]. */
    fun getStale(cacheKey: String): String? =
        get(cacheKey)?.takeIf { it.ageMs < STALE_IF_ERROR_MS }?.body

    @Synchronized
    fun put(cacheKey: String, body: String) {
        if (!isCacheable(cacheKey) || body.length > MAX_ENTRY_CHARS) return
        runCatching {
            dir.mkdirs()
            val f = fileFor(cacheKey)
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeText("${clock()}\n$body", Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.delete()
                if (!tmp.renameTo(f)) tmp.delete()
            }
            f.setLastModified(clock())
            trim()
        }
    }

    @Synchronized
    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun trim() {
        val files = dir.listFiles { x -> x.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        var count = files.size
        for (f in files) {
            if (total <= maxBytes && count <= maxEntries) break
            total -= f.length()
            count--
            f.delete()
        }
    }

    private fun fileFor(cacheKey: String): File = File(dir, sha256(cacheKey) + ".json")

    companion object {
        const val DEFAULT_MAX_BYTES = 12L * 1024L * 1024L
        const val DEFAULT_MAX_ENTRIES = 300
        private const val MAX_ENTRY_CHARS = 1_500_000
        const val LIST_TTL_MS = 30L * 60L * 1000L
        const val DETAIL_TTL_MS = 6L * 60L * 60L * 1000L
        const val STALE_IF_ERROR_MS = 7L * 24L * 60L * 60L * 1000L

        private val UNCACHED_PREFIXES = listOf("/search", "/find")
        private val LIST_PREFIXES = listOf("/trending", "/discover")

        fun isCacheable(cacheKey: String): Boolean =
            UNCACHED_PREFIXES.none { cacheKey.startsWith(it) }

        fun ttlMsFor(cacheKey: String): Long {
            val path = cacheKey.substringBefore('?')
            return if (LIST_PREFIXES.any { path.startsWith(it) } ||
                path.endsWith("/popular") || path.endsWith("/recommendations")
            ) LIST_TTL_MS else DETAIL_TTL_MS
        }

        private fun sha256(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
