package com.glassplayer.tv.hub.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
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
    @Volatile
    private var lastRetryAtMs = 0L

    @Synchronized
    fun start() {
        if (callback != null) return
        runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    runCatching {
                        if (!shouldRetry()) return
                        val now = System.currentTimeMillis()
                        if (now - lastRetryAtMs < MIN_RETRY_INTERVAL_MS) return
                        lastRetryAtMs = now
                        mainHandler.post { runCatching { retry() } }
                    }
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
        runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        }
    }

    private companion object {
        const val MIN_RETRY_INTERVAL_MS = 3_000L
    }
}
