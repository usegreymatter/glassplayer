package com.glassplayer.tv

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalContext
import com.glassplayer.tv.hub.data.FlightRecorder
import com.glassplayer.tv.hub.data.TvProfile
import java.lang.ref.WeakReference

private const val WINDOW_MS = 30_000L

/**
 * Feeds [SmoothnessTracker] from the platform's frame metrics (no extra library). The listener is attached
 * only while a measured screen is up. All attach / detach calls come from the main thread.
 */
private object ScreenFrameMonitor {
    private var appContext: Context? = null
    private var attached: WeakReference<Window>? = null
    private val handler by lazy { Handler(HandlerThread("gp-frames").apply { start() }.looper) }

    @Volatile
    private var refreshHz = 60f

    private val tracker = SmoothnessTracker({ refreshHz }) { event, detail -> FlightRecorder.system(event, detail) }

    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
        if (metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) != 1L) {
            // API 31+ reports each frame's own deadline; older releases get two refresh intervals.
            val deadline = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                metrics.getMetric(FrameMetrics.DEADLINE)
            } else {
                (2_000_000_000f / refreshHz).toLong()
            }
            tracker.frame(metrics.getMetric(FrameMetrics.TOTAL_DURATION), deadline)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            readRefreshRate()
            tracker.flush()
            handler.postDelayed(this, WINDOW_MS)
        }
    }

    private fun readRefreshRate() {
        val context = appContext ?: return
        TvProfile.currentRefreshHz(context).takeIf { it > 0f }?.let { refreshHz = it }
    }

    fun enter(activity: Activity, visit: ScreenVisit) {
        appContext = activity.applicationContext
        readRefreshRate()
        val wasIdle = !tracker.hasActive()
        tracker.enter(visit)
        val window = activity.window
        if (attached?.get() !== window) {
            detach()
            runCatching {
                window.addOnFrameMetricsAvailableListener(listener, handler)
                attached = WeakReference(window)
            }
        }
        if (wasIdle) handler.postDelayed(tick, WINDOW_MS)
    }

    fun exit(visit: ScreenVisit) {
        tracker.exit(visit)
        if (!tracker.hasActive()) {
            handler.removeCallbacks(tick)
            detach()
        }
    }

    fun content(visit: ScreenVisit) = tracker.content(visit, SystemClock.uptimeMillis())

    private fun detach() {
        attached?.get()?.let { runCatching { it.removeOnFrameMetricsAvailableListener(listener) } }
        attached = null
    }
}

private tailrec fun Context.hostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.hostActivity()
    else -> null
}

/**
 * Measures [screen] while this call stays composed; null measures nothing. [contentReady] turning true
 * marks the screen-open time (open -> first frame with content).
 */
@Composable
internal fun ScreenSmoothness(screen: SmoothScreen?, contentReady: Boolean = true) {
    if (screen == null) return
    val activity = LocalContext.current.hostActivity() ?: return
    val visit = remember(screen) { ScreenVisit(screen, SystemClock.uptimeMillis()) }
    DisposableEffect(visit) {
        ScreenFrameMonitor.enter(activity, visit)
        onDispose { ScreenFrameMonitor.exit(visit) }
    }
    LaunchedEffect(visit, contentReady) {
        if (contentReady) {
            withFrameNanos { }
            ScreenFrameMonitor.content(visit)
        }
    }
}
