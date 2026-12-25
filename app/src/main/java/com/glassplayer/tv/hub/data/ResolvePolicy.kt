package com.glassplayer.tv.hub.data

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Deadline for the whole "Resolving…" step the viewer is waiting on (1–3 providers). */
internal const val INTERACTIVE_RESOLVE_TIMEOUT_MS = 15_000L

/** Cap when 4+ debrid providers are configured so each provider still receives >= [MIN_PROVIDER_TIMEOUT_MS]. */
internal const val MAX_MULTI_RESOLVE_TIMEOUT_MS = 20_000L

/** Target minimum slice per configured provider when scaling the interactive resolve deadline. */
internal const val MIN_PROVIDER_TIMEOUT_MS = 4_000L

/** Separate bounded timeout for Debrid Cloud fallback outside a spent primary resolve budget. */
internal const val CLOUD_FALLBACK_TIMEOUT_MS = 4_000L

/** Ranked candidates tried per provider when the viewer is waiting. */
internal const val INTERACTIVE_MAX_ATTEMPTS = 4

/** Longest one debrid provider may take before the router moves on. */
internal const val PROVIDER_TIMEOUT_MS = 8_000L

/** Scales the interactive resolve budget when 4+ debrid providers are active so later providers are never starved. */
internal fun interactiveResolveTimeoutMs(activeProviderCount: Int): Long =
    if (activeProviderCount <= 3) INTERACTIVE_RESOLVE_TIMEOUT_MS
    else (activeProviderCount * MIN_PROVIDER_TIMEOUT_MS)
        .coerceIn(INTERACTIVE_RESOLVE_TIMEOUT_MS, MAX_MULTI_RESOLVE_TIMEOUT_MS)

/**
 * Computes the per-provider timeout slice so earlier providers cannot consume the entire remaining
 * interactive deadline and starve 3rd/4th configured providers.
 */
internal fun computeProviderSliceMs(
    providerTimeoutMs: Long = PROVIDER_TIMEOUT_MS,
    remainingBudgetMs: Long?,
    remainingProviders: Int
): Long {
    val maxPerProvider = providerTimeoutMs.coerceAtLeast(1L)
    if (remainingBudgetMs == null) return maxPerProvider
    val count = remainingProviders.coerceAtLeast(1)
    // Keep a small scheduling margin when multiple providers remain so the outer deadline does not race the last slice
    val usable = if (count > 1) {
        (remainingBudgetMs - 40L).coerceAtLeast(count.toLong())
    } else {
        remainingBudgetMs.coerceAtLeast(1L)
    }
    val fairShare = (usable / count).coerceAtLeast(1L)
    return minOf(maxPerProvider, fairShare)
}

/** CoroutineContext element exposing the remaining interactive resolve budget to [MultiDebridRouter]. */
internal class ActiveResolveBudget(
    private val remainingFn: () -> Long
) : AbstractCoroutineContextElement(ActiveResolveBudget) {
    companion object Key : CoroutineContext.Key<ActiveResolveBudget>

    fun remainingMs(): Long = remainingFn().coerceAtLeast(0L)
}

/**
 * Like [withTimeoutOrNull], but returns on time even when [block] is stuck in blocking I/O.
 *
 * The debrid clients use blocking OkHttp calls, which ignore coroutine cancellation; a plain
 * `withTimeout` would still wait for them. [block] therefore runs in a detached job: on timeout or
 * caller cancellation it is cancelled and abandoned, and runs its own cleanup when the call returns.
 */
internal suspend fun <T> withHardTimeoutOrNull(timeoutMs: Long, block: suspend () -> T): T? {
    if (timeoutMs <= 0L) return null
    val work = CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob()).async { block() }
    return try {
        withTimeoutOrNull(timeoutMs) { work.await() }
    } finally {
        work.cancel()
    }
}

/** Runs an interactive resolve under a hard deadline, exposing remaining budget to [MultiDebridRouter]. */
internal suspend fun <T : Any> resolveWithDeadline(
    timeoutMs: Long = INTERACTIVE_RESOLVE_TIMEOUT_MS,
    block: suspend () -> T
): T {
    val outer = currentCoroutineContext()[ActiveResolveBudget]
    val endNs = System.nanoTime() + timeoutMs.coerceAtLeast(0L) * 1_000_000L
    val budgetElement = ActiveResolveBudget {
        val localRemaining = ((endNs - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)
        if (outer != null) minOf(outer.remainingMs(), localRemaining) else localRemaining
    }
    return withHardTimeoutOrNull(timeoutMs) {
        withContext(budgetElement) { block() }
    } ?: throw DebridException(
        httpCode = 408,
        isSingleIpViolation = false,
        message = "Stream took too long to resolve. Check your connection, then retry or pick another source."
    )
}

/**
 * Runs [primary] inside the interactive budget, and on any non-cancellation failure (including a spent
 * primary budget / 408 timeout) runs [cloudFallback] under its own bounded [cloudFallbackTimeoutMs] budget.
 */
internal suspend fun <T : Any> runPrimaryWithCloudFallback(
    cloudFallbackTimeoutMs: Long = CLOUD_FALLBACK_TIMEOUT_MS,
    primary: suspend () -> T,
    cloudFallback: suspend (Throwable) -> T?
): T = try {
    primary()
} catch (ce: CancellationException) {
    throw ce
} catch (primaryErr: Exception) {
    withHardTimeoutOrNull(cloudFallbackTimeoutMs) {
        withContext(Dispatchers.IO) { cloudFallback(primaryErr) }
    } ?: throw primaryErr
}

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
