package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull

/** Deadline for the whole "Resolving…" step the viewer is waiting on. */
internal const val INTERACTIVE_RESOLVE_TIMEOUT_MS = 15_000L

/** Ranked candidates tried per provider when the viewer is waiting. */
internal const val INTERACTIVE_MAX_ATTEMPTS = 4

/** Longest one debrid provider may take before the router moves on. */
internal const val PROVIDER_TIMEOUT_MS = 8_000L

/**
 * Like [withTimeoutOrNull], but returns on time even when [block] is stuck in blocking I/O.
 *
 * The debrid clients use blocking OkHttp calls, which ignore coroutine cancellation; a plain
 * `withTimeout` would still wait for them. [block] therefore runs in a detached job: on timeout or
 * caller cancellation it is cancelled and abandoned, and runs its own cleanup when the call returns.
 */
internal suspend fun <T : Any> withHardTimeoutOrNull(timeoutMs: Long, block: suspend () -> T): T? {
    val work = CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob()).async { block() }
    return try {
        withTimeoutOrNull(timeoutMs) { work.await() }
    } finally {
        work.cancel()
    }
}

/** Runs an interactive resolve under a hard deadline, turning a timeout into a readable error. */
internal suspend fun <T : Any> resolveWithDeadline(
    timeoutMs: Long = INTERACTIVE_RESOLVE_TIMEOUT_MS,
    block: suspend () -> T
): T = withHardTimeoutOrNull(timeoutMs, block) ?: throw DebridException(
    httpCode = 408,
    isSingleIpViolation = false,
    message = "Stream took too long to resolve. Check your connection, then retry or pick another source."
)

/**
 * Real-Debrid `error_code`s that describe one torrent or file but can arrive as HTTP 5xx.
 * They must not be mistaken for the whole API being down.
 */
private val PER_ITEM_RD_ERROR_CODES = setOf(16, 17, 18, 19, 24, 26, 27, 28, 29, 30, 31, 32, 33, 35)

/** True when the failure means the provider itself is down, so trying more candidates is pointless. */
internal fun isProviderOutage(httpCode: Int, rdErrorCode: Int? = null): Boolean =
    httpCode in 500..599 && rdErrorCode !in PER_ITEM_RD_ERROR_CODES

/** The one automatic retry after a playback network error. */
internal data class NetworkRetryPlan(val skipProvider: String?)

/**
 * Decides whether a player error earns an automatic retry. Only network/IO errors (Media3 codes
 * 2000-2999) qualify, and only once. The provider that served the dead link is skipped when another
 * one is configured; a lone provider is asked again for a fresh link.
 */
internal fun planNetworkRetry(
    errorCode: Int,
    alreadyRetried: Boolean,
    failedProvider: String?,
    configuredProviders: List<String>
): NetworkRetryPlan? {
    if (alreadyRetried || errorCode !in 2000..2999) return null
    val hasAlternative = configuredProviders.any { it != failedProvider }
    return NetworkRetryPlan(skipProvider = failedProvider.takeIf { hasAlternative })
}
