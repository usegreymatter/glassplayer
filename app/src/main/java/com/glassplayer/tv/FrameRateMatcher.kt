package com.glassplayer.tv

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Surface
import com.glassplayer.tv.hub.data.TvProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private fun currentDisplayKey(dm: DisplayManager?): String =
    dm?.getDisplay(Display.DEFAULT_DISPLAY)?.let { "${it.displayId}_${it.name}" } ?: "default"

/** Display identity shared by switch times and the HDR switch proof (also used by Settings). */
fun currentDisplayKey(context: Context): String =
    currentDisplayKey(context.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)

/** Real display/surface side effects for [DisplayModeSwitcher]. Main-thread only. */
internal class AndroidDisplayModeHost(
    context: Context,
    private val surfaceProvider: () -> Surface?
) : DisplayModeHost {
    private val dm = context.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    private val handler = Handler(Looper.getMainLooper())
    private val restoreTarget = RestoreTarget(surfaceProvider) { it.isValid }

    /** The surface being left, see [RestoreTarget]. */
    var restoreSurface: Surface?
        get() = restoreTarget.captured
        set(value) { restoreTarget.captured = value }

    private fun display(): Display? = dm?.getDisplay(Display.DEFAULT_DISPLAY)

    override val displayKey: String
        get() = currentDisplayKey(dm)

    override fun currentRateMatches(fps: Float): Boolean {
        val hz = display()?.mode?.refreshRate ?: return false
        // [fps] is already the resolved rate to run (FrameRatePolicyRules.requestRateFor), so match it strictly.
        return FrameRatePolicyRules.hasMatchingRate(fps, listOf(hz), relaxed = false)
    }

    override fun requestAlwaysSwitch(fps: Float) {
        restoreSurface = null // a new vote: no earlier exit's surface is owed anything
        val surface = surfaceProvider()?.takeIf { it.isValid } ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                surface.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ALWAYS)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                surface.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
            }
        }
    }

    override fun restoreDefault() {
        val surface = restoreTarget.take() ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT, Surface.CHANGE_FRAME_RATE_ALWAYS)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
            }
        }
    }

    override fun listenForDisplayChange(onChanged: () -> Unit): () -> Unit {
        val manager = dm ?: return {}
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) onChanged()
            }
        }
        manager.registerDisplayListener(listener, handler)
        return { manager.unregisterDisplayListener(listener) }
    }
}

internal class HandlerSwitchScheduler(private val handler: Handler = Handler(Looper.getMainLooper())) : SwitchScheduler {
    override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
        val r = Runnable { task() }
        handler.postDelayed(r, delayMs)
        return { handler.removeCallbacks(r) }
    }
}

/**
 * Engine-facing entry point shared by Media3Engine and MpvEngine: evaluates [frameRatePolicy] and
 * either hints seamlessly, skips, or runs an app-driven switch while [onHold] keeps the loading screen up.
 * Main-thread only.
 */
internal class FrameRateMatcher(
    private val context: Context,
    private val prefs: PlayerPrefs,
    surfaceProvider: () -> Surface?,
    onHold: (Boolean) -> Unit,
    /** Media3 renders PQ for real; Mpv tone-maps to SDR so its switches prove nothing about PQ HDMI renegotiation. */
    private val canLearnHdrProof: Boolean = true
) : DisplayMatchHolder {
    private val surfaceOf = surfaceProvider
    private var lastApply: (() -> Unit)? = null
    private var playbackStopped = false
    private val host = AndroidDisplayModeHost(context, surfaceProvider)
    private val switcher = DisplayModeSwitcher(
        host,
        SwitchClock { SystemClock.elapsedRealtime() },
        HandlerSwitchScheduler(),
        prefs.displaySwitchTimes
    )
    private val session = DisplayMatchSession(switcher, onHold)
    private val displayKey get() = currentDisplayKey(context)
    private val proof = HdrSwitchProofTracker(
        SwitchClock { SystemClock.elapsedRealtime() },
        HandlerSwitchScheduler()
    ) { key -> prefs.hdrSwitchPrefs.learnHdrSwitchProven(key) }

    /** Engine playback state (frames really advancing); only playing time counts toward the HDR proof. */
    fun setPlaying(isPlaying: Boolean) = proof.setPlaying(isPlaying)

    /** Playback error / end of stream: abandon the HDR proof window (display is left alone). */
    fun cancelProof() = proof.cancel()

    fun apply(
        rawFps: Float,
        evidence: ContentHdrEvidence,
        durationMs: Long,
        hdrTag: ContentHdrTag = ContentHdrTag.UNKNOWN,
        override: TitleFrameRateOverride = TitleFrameRateOverride.AUTO
    ): FrameRateDecision? {
        val fps = normalizeCinemaFrameRate(rawFps) ?: return null
        val surface = surfaceOf() ?: return null
        val tv = TvProfile.current(context)
        val decision = frameRateDecision(
            FrameRateContent(fps, evidence, durationMs, hdrTag), tv, prefs.frameRateMode, override,
            prefs.hdrSwitchPrefs.isHdrSwitchProven(displayKey)
        ).copy(learningEnabled = prefs.hdrSwitchPrefs.getHdrSwitchOwner(displayKey) != HdrSwitchOwner.OFF)
        val policy = decision.policy
        // Proof stays armed only while the exact arming conditions hold; any other evaluation (late HDR10+
        // evidence, leaving ALWAYS, override change) cancels. A Skipped outcome under the same conditions keeps it.
        val provable = canLearnHdrProof && override == TitleFrameRateOverride.ON && policy == FrameRatePolicy.ALWAYS &&
            evidence == ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE
        if (!provable) proof.cancel()
        // A later evaluation that is no longer ALWAYS must not leave an earlier switch's hold up. Only a new
        // seamless vote replaces an owed restore; OFF and the stopped paths still need it issued.
        val revotes = policy == FrameRatePolicy.SEAMLESS_ONLY && !playbackStopped && !UiDisplayMode.hostStopped
        if (policy != FrameRatePolicy.ALWAYS) session.abandon(keepDeferredRestore = !revotes)
        lastApply = { apply(rawFps, evidence, durationMs, hdrTag, override) }
        if (playbackStopped) return decision // end/error screen keeps the UI mode
        UiDisplayMode.contentStarted(this)
        if (UiDisplayMode.hostStopped) return decision
        when (policy) {
            FrameRatePolicy.OFF -> Unit
            FrameRatePolicy.SEAMLESS_ONLY -> {
                host.restoreSurface = null
                applySurfaceFrameRate(surface, fps)
            }
            FrameRatePolicy.ALWAYS -> {
                // The mode to run is the nearest display rate (24.000 for 23.976 content when no 23.976 mode exists).
                val target = FrameRatePolicyRules.requestRateFor(fps, tv.refreshRatesHz) ?: fps
                // CHANGE_FRAME_RATE_ALWAYS needs API 31; on API 30 only seamless hints exist, so never mute/hold.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                    applySurfaceFrameRate(surface, target)
                } else {
                    val switchedKey = displayKey
                    session.switchOut(target) { outcome ->
                        Log.i(TAG, "frame-rate switch fps=$fps target=$target -> $outcome")
                        if (provable) proof.onOutcome(outcome, true, override, switchedKey)
                    }
                }
            }
        }
        return decision
    }

    /** Drop the hold and restore the display's own mode (after a pending switch settles). */
    private fun restore(): Boolean {
        proof.cancel()
        return session.exit()
    }

    /** Single exit path for both engines (release / surface loss): see [UiDisplayModeController.exit]. */
    fun restoreAndReset(surface: Surface?) {
        lastApply = null
        if (surface != null) host.restoreSurface = surface // a deferred restore outlives the attachment
        var restored = false
        UiDisplayMode.exit(this, { restore().also { restored = it } }, { resetSurfaceFrameRate(surface) }, session::afterSettled)
        if (!restored) host.restoreSurface = null // nothing is owed: never retain a destroyed Surface
    }

    /** End of stream or fatal error counts as leaving playback; replay/recovery re-applies the match. */
    fun setPlaybackStopped(stopped: Boolean) {
        if (stopped == playbackStopped) return
        playbackStopped = stopped
        if (stopped) UiDisplayMode.exit(this, ::restore, { resetSurfaceFrameRate(surfaceOf()) }, session::afterSettled)
        else lastApply?.invoke()
    }

    override fun onHostStopped() = clearSurfaceVote(::restore) { resetSurfaceFrameRate(surfaceOf()) }

    override fun onHostStarted() {
        lastApply?.invoke()
    }

    /**
     * Per-title override changed: restore the display, except when the policy was ALWAYS and stays ALWAYS
     * (same fps => same target), where a restore would cast an opposing vote right before the re-apply.
     */
    fun restoreForOverride(
        surface: Surface?,
        oldPolicy: FrameRatePolicy?,
        rawFps: Float,
        evidence: ContentHdrEvidence,
        durationMs: Long,
        hdrTag: ContentHdrTag,
        next: TitleFrameRateOverride
    ) {
        val fps = normalizeCinemaFrameRate(rawFps)
        proof.onOverrideChanged(next)
        val stillAlways = oldPolicy == FrameRatePolicy.ALWAYS && fps != null &&
            frameRateDecision(
                FrameRateContent(fps, evidence, durationMs, hdrTag), TvProfile.current(context), prefs.frameRateMode, next,
                prefs.hdrSwitchPrefs.isHdrSwitchProven(displayKey)
            ).policy == FrameRatePolicy.ALWAYS
        // Not an exit: the player keeps the display, so the window preference stays cleared.
        if (!stillAlways) {
            lastApply = null
            clearSurfaceVote(::restore) { resetSurfaceFrameRate(surface) }
        }
    }

    private companion object { const val TAG = "FrameRateMatcher" }
}

/** Both engines report end-of-stream and fatal errors through their UI state; follow it on the main thread. */
internal fun FrameRateMatcher.followPlaybackStop(scope: CoroutineScope, state: Flow<PlayerUiState>) {
    scope.launch {
        state.map { it.hasEnded || !it.errorMessage.isNullOrBlank() }
            .distinctUntilChanged()
            .collect { setPlaybackStopped(it) }
    }
}
