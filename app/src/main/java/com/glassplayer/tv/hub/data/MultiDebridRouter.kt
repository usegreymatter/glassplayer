package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Multi-Debrid failover router implementing [DebridProvider].
 *
 * Iterates configured providers in priority order (e.g. Real-Debrid → TorBox → AllDebrid → Premiumize),
 * skipping unconfigured providers in 0ms and seamlessly failing over on uncached misses, rate limits,
 * outages, or single-IP violations while always propagating [CancellationException].
 */
class MultiDebridRouter(
    private val entries: List<ProviderEntry>,
    private val providerTimeoutMs: Long = PROVIDER_TIMEOUT_MS
) : DebridProvider {

    data class ProviderEntry(
        val name: String,
        val provider: DebridProvider,
        val isConfigured: () -> Boolean
    )

    fun activeProviderNames(): List<String> =
        entries.filter { it.isConfigured() }.map { it.name }

    /** A router over the same providers minus [providerName]; a null name excludes nothing. */
    fun excluding(providerName: String?): MultiDebridRouter =
        MultiDebridRouter(entries.filter { it.name != providerName }, providerTimeoutMs)

    override suspend fun resolveBestCachedStream(
        rankedStreams: List<RankedStream>,
        maxAttempts: Int,
        season: Int?,
        episode: Int?,
        onProgress: ((String) -> Unit)?
    ): ResolvedStreamResult {
        val configured = entries.filter { it.isConfigured() }
        if (configured.isEmpty()) {
            throw DebridException(
                httpCode = 401,
                isSingleIpViolation = false,
                message = "No debrid provider is configured. Add Real-Debrid, TorBox, AllDebrid, or Premiumize in Settings."
            )
        }

        var lastError: Throwable? = null
        for ((index, entry) in configured.withIndex()) {
            if (index > 0) {
                onProgress?.invoke("Trying ${entry.name}…")
            }
            try {
                return resolveWith(entry, rankedStreams, maxAttempts, season, episode, onProgress)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastError = t
            }
        }

        when (val err = lastError) {
            is DebridException -> throw err
            is IOException -> throw err
            else -> throw DebridException(
                httpCode = 404,
                isSingleIpViolation = false,
                message = err?.message ?: "All configured debrid providers failed to resolve a cached stream."
            )
        }
    }

    private suspend fun resolveWith(
        entry: ProviderEntry,
        rankedStreams: List<RankedStream>,
        maxAttempts: Int,
        season: Int?,
        episode: Int?,
        onProgress: ((String) -> Unit)?
    ): ResolvedStreamResult {
        // An abandoned provider keeps running until its blocking call returns; mute its progress
        val abandoned = AtomicBoolean(false)
        val result = try {
            withHardTimeoutOrNull(providerTimeoutMs) {
                withContext(Dispatchers.IO) {
                    entry.provider.resolveBestCachedStream(
                        rankedStreams = rankedStreams,
                        maxAttempts = maxAttempts,
                        season = season,
                        episode = episode,
                        onProgress = onProgress?.let { report -> { status -> if (!abandoned.get()) report(status) } }
                    )
                }
            }
        } finally {
            abandoned.set(true)
        }
        // An addon's own link passed through unchanged was not served by this provider. The clients
        // id those "direct_N", "ad_direct_N", "torbox_direct_N" or "pm_direct_N".
        return result?.copy(
            providerName = entry.name.takeUnless {
                result.unrestrictedLink.id.matches(Regex("(?:[a-z]+_)?direct_[0-9]+"))
            }
        )
            ?: throw IOException("${entry.name} did not respond in time. Try again in a moment.")
    }

    override fun invalidateResolvedLink(downloadUrl: String) {
        entries.forEach { it.provider.invalidateResolvedLink(downloadUrl) }
    }

    override suspend fun orderMagnet(magnetOrHash: String): Result<RdTorrent> {
        val primary = primaryConfigured()
            ?: return Result.failure(DebridException(401, false, "No debrid provider is configured."))
        return primary.provider.orderMagnet(magnetOrHash)
    }

    override suspend fun getTorrents(
        limit: Int,
        page: Int,
        forceRefresh: Boolean
    ): List<RdTorrent> {
        val primary = primaryConfigured() ?: return emptyList()
        return primary.provider.getTorrents(limit = limit, page = page, forceRefresh = forceRefresh)
    }

    override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> {
        val primary = primaryConfigured()
            ?: return Result.failure(DebridException(401, false, "No debrid provider is configured."))
        return primary.provider.getTorrentDetails(torrentId)
    }

    override suspend fun unrestrictDirectLink(link: String): Result<String> {
        val primary = primaryConfigured()
            ?: return Result.failure(DebridException(401, false, "No debrid provider is configured."))
        return primary.provider.unrestrictDirectLink(link)
    }

    override suspend fun deleteTorrent(torrentId: String) {
        primaryConfigured()?.provider?.deleteTorrent(torrentId)
    }

    override fun clearAllCaches() {
        entries.forEach { it.provider.clearAllCaches() }
    }

    private fun primaryConfigured(): ProviderEntry? =
        entries.firstOrNull { it.isConfigured() }
}
