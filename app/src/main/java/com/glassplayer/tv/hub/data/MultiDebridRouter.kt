package com.glassplayer.tv.hub.data

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/**
 * Multi-Debrid failover router implementing [DebridProvider].
 *
 * Iterates configured providers in priority order (e.g. Real-Debrid -> TorBox -> AllDebrid -> Premiumize),
 * slicing remaining interactive resolve budget dynamically so 3rd/4th providers are never starved, and
 * failing over cleanly across stream resolution, magnet ordering, cloud torrent listing, and link unlocking.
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
        configuredEntries().map { it.name }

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
        val configured = configuredEntries()
        if (configured.isEmpty()) {
            throw DebridException(
                httpCode = 401,
                isSingleIpViolation = false,
                message = "No debrid provider is configured. Add Real-Debrid, TorBox, AllDebrid, or Premiumize in Settings."
            )
        }

        val activeBudget = currentCoroutineContext()[ActiveResolveBudget]
        var lastError: Throwable? = null
        for ((index, entry) in configured.withIndex()) {
            if (index > 0) {
                onProgress?.invoke("Trying ${entry.name}…")
            }
            val remainingProviders = configured.size - index
            val sliceMs = computeProviderSliceMs(
                providerTimeoutMs = providerTimeoutMs,
                remainingBudgetMs = activeBudget?.remainingMs(),
                remainingProviders = remainingProviders
            )
            try {
                return resolveWith(entry, rankedStreams, maxAttempts, season, episode, sliceMs, onProgress)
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
        sliceTimeoutMs: Long,
        onProgress: ((String) -> Unit)?
    ): ResolvedStreamResult {
        // An abandoned provider keeps running until its blocking call returns; mute its progress
        val abandoned = AtomicBoolean(false)
        val result = try {
            withHardTimeoutOrNull(sliceTimeoutMs) {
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
                result.unrestrictedLink.id.matches(DIRECT_LINK_ID_REGEX)
            }
        )
            ?: throw IOException("${entry.name} did not respond in time. Try again in a moment.")
    }

    override fun invalidateResolvedLink(downloadUrl: String) {
        entries.forEach { it.provider.invalidateResolvedLink(downloadUrl) }
    }

    override suspend fun orderMagnet(magnetOrHash: String): Result<RdTorrent> =
        tryConfiguredProviders("No debrid provider is configured.") { entry ->
            entry.provider.orderMagnet(magnetOrHash)
        }

    override suspend fun getTorrents(
        limit: Int,
        page: Int,
        forceRefresh: Boolean
    ): List<RdTorrent> {
        val configured = configuredEntries()
        if (configured.isEmpty()) return emptyList()
        val activeBudget = currentCoroutineContext()[ActiveResolveBudget]
        for ((index, entry) in configured.withIndex()) {
            val sliceMs = computeProviderSliceMs(providerTimeoutMs, activeBudget?.remainingMs(), configured.size - index)
            val list = try {
                withHardTimeoutOrNull(sliceMs) {
                    withContext(Dispatchers.IO) {
                        entry.provider.getTorrents(limit = limit, page = page, forceRefresh = forceRefresh)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (!list.isNullOrEmpty()) return list
        }
        return emptyList()
    }

    override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> =
        tryConfiguredProviders("No debrid provider is configured.") { entry ->
            entry.provider.getTorrentDetails(torrentId)
        }

    override suspend fun unrestrictDirectLink(link: String): Result<String> {
        val clean = link.trim()
        if (clean.isEmpty()) return Result.failure(IllegalArgumentException("Link is empty."))
        val configured = configuredEntries()
        if (configured.isEmpty()) {
            return Result.failure(DebridException(401, false, "No debrid provider is configured."))
        }
        val ordered = if (clean.startsWith("torbox:", ignoreCase = true)) {
            val (tb, rest) = configured.partition { it.provider is TorBoxClient || it.name.equals("TorBox", ignoreCase = true) }
            tb + rest
        } else {
            configured
        }
        return tryEntries(ordered, "Failed to unrestrict direct link.") { entry ->
            val res = entry.provider.unrestrictDirectLink(clean)
            val unlocked = res.getOrNull()
            if (unlocked != null && unlocked == clean && isLockedDebridHosterUrl(clean)) {
                Result.failure(DebridException(400, false, "${entry.name} cannot unlock locked hoster link."))
            } else {
                res
            }
        }
    }

    override suspend fun deleteTorrent(torrentId: String) {
        for (entry in configuredEntries()) {
            try {
                entry.provider.deleteTorrent(torrentId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort across configured providers
            }
        }
    }

    override fun clearAllCaches() {
        entries.forEach { it.provider.clearAllCaches() }
    }

    private fun configuredEntries(): List<ProviderEntry> =
        entries.filter { it.isConfigured() }

    private suspend fun <T> tryConfiguredProviders(
        unconfiguredMsg: String,
        call: suspend (ProviderEntry) -> Result<T>
    ): Result<T> {
        val configured = configuredEntries()
        if (configured.isEmpty()) {
            return Result.failure(DebridException(401, false, unconfiguredMsg))
        }
        return tryEntries(configured, "All configured debrid providers failed.", call)
    }

    private suspend fun <T> tryEntries(
        ordered: List<ProviderEntry>,
        fallbackMsg: String,
        call: suspend (ProviderEntry) -> Result<T>
    ): Result<T> {
        val activeBudget = currentCoroutineContext()[ActiveResolveBudget]
        var lastFailure: Result<T>? = null
        for ((index, entry) in ordered.withIndex()) {
            val sliceMs = computeProviderSliceMs(providerTimeoutMs, activeBudget?.remainingMs(), ordered.size - index)
            val outcome = try {
                withHardTimeoutOrNull(sliceMs) {
                    withContext(Dispatchers.IO) { call(entry) }
                } ?: Result.failure(IOException("${entry.name} did not respond in time."))
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
            if (outcome.isSuccess) return outcome
            lastFailure = outcome
        }
        return lastFailure ?: Result.failure(DebridException(502, false, fallbackMsg))
    }

    private companion object {
        val DIRECT_LINK_ID_REGEX = Regex("(?:[a-z]+_)?direct_[0-9]+")

        fun isLockedDebridHosterUrl(url: String): Boolean {
            val lower = url.lowercase()
            return "://real-debrid.com/d/" in lower || "://alldebrid." in lower || "://debrid.it/" in lower
        }
    }
}
