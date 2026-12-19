package com.glassplayer.tv.hub.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.glassplayer.tv.hub.data.FlightRecorder
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.io.IOException
import kotlin.coroutines.CoroutineContext

private fun defaultUnhandled(@Suppress("UNUSED_PARAMETER") context: CoroutineContext, throwable: Throwable) {
    val thread = Thread.currentThread()
    val handler = thread.uncaughtExceptionHandler ?: Thread.getDefaultUncaughtExceptionHandler()
    if (handler != null) handler.uncaughtException(thread, throwable) else throw throwable
}

private fun findIoException(throwable: Throwable): IOException? {
    var current: Throwable? = throwable
    var depth = 0
    while (current != null && depth < 8) {
        if (current is IOException) return current
        current = current.cause?.takeIf { it !== current }
        depth++
    }
    return null
}

/**
 * Last-resort handler for root coroutine scopes. Network IO failures (offline, DNS, timeouts) are
 * logged and swallowed; every other Throwable is forwarded so real bugs still crash and are recorded.
 */
fun networkSafeExceptionHandler(
    onUnhandled: (CoroutineContext, Throwable) -> Unit = ::defaultUnhandled
): CoroutineExceptionHandler = CoroutineExceptionHandler { context, throwable ->
    val io = findIoException(throwable)
    if (io != null) {
        runCatching {
            FlightRecorder.error(
                FlightRecorder.Category.NETWORK,
                "offline_coroutine_swallowed",
                throwable = io
            )
        }
    } else {
        onUnhandled(context, throwable)
    }
}

/**
 * Runs [a] and [b] concurrently. Failures are rethrown to the caller (so its try/catch sees them)
 * instead of escaping to the parent coroutine as a bare `async` child failure would.
 */
suspend fun <A, B> awaitBoth(
    a: suspend () -> A,
    b: suspend () -> B,
    context: CoroutineContext = Dispatchers.IO
): Pair<A, B> = coroutineScope {
    val x = async(context) { a() }
    val y = async(context) { b() }
    x.await() to y.await()
}

/** Invokes [retry] on the main thread when a network becomes available and [shouldRetry] is true. */
class ConnectivityRetry(
    context: Context,
    private val shouldRetry: () -> Boolean,
    private val retry: () -> Unit
) {
    private val appContext = context.applicationContext
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var lastRetryAtMs = NEVER_RETRIED
    private var wasValidated = false

    @Synchronized
    private fun maybeRetry(validated: Boolean) {
        if (callback == null) return
        val was = wasValidated
        wasValidated = validated
        runCatching {
            val now = SystemClock.elapsedRealtime()
            if (!shouldFireRetry(validated, now, lastRetryAtMs, MIN_RETRY_INTERVAL_MS, shouldRetry(), was)) return
            lastRetryAtMs = now
            mainHandler.post { runCatching { retry() } }
        }
    }

    @Synchronized
    fun start() {
        if (callback != null) return
        runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val validated = runCatching {
                        cm.getNetworkCapabilities(network)
                            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
                    }.getOrDefault(false)
                    maybeRetry(validated)
                }

                override fun onLost(network: Network) {
                    maybeRetry(false)
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    maybeRetry(networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            callback = cb
        }
    }

    @Synchronized
    fun stop() {
        val cb = callback ?: return
        callback = null
        wasValidated = false
        runCatching { mainHandler.removeCallbacksAndMessages(null) }
        runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        }
    }

    private companion object {
        const val MIN_RETRY_INTERVAL_MS = 3_000L
        const val NEVER_RETRIED = -1L
    }
}

/**
 * Pure retry gate shared by both network callbacks: only a validated network, only when the
 * caller still wants a retry, at most once per [minIntervalMs] (monotonic ms; negative last = never).
 */
fun shouldFireRetry(
    validated: Boolean,
    nowMs: Long,
    lastRetryAtMs: Long,
    minIntervalMs: Long,
    shouldRetry: Boolean,
    previouslyValidated: Boolean = false
): Boolean {
    if (!validated || !shouldRetry || previouslyValidated) return false
    return lastRetryAtMs < 0L || nowMs - lastRetryAtMs >= minIntervalMs
}
