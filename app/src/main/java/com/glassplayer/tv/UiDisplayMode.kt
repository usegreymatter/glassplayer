package com.glassplayer.tv

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Window

/** One display mode, free of android types so the chooser is JVM-testable. */
data class ModeInfo(val modeId: Int, val width: Int, val height: Int, val refreshRate: Float)

object UiDisplayModeChooser {
    /** A rate below this is a film-rate mode: menus must not be left running on it. */
    const val MIN_UI_HZ = 50f

    /**
     * The mode menus should ask for, or null to leave the system's own choice: the default mode is already
     * >= [MIN_UI_HZ], or no >= [MIN_UI_HZ] mode exists at the current resolution. Highest rate, then lowest id.
     */
    fun choose(current: ModeInfo, supported: List<ModeInfo>, defaultModeRate: Float): Int? {
        if (defaultModeRate >= MIN_UI_HZ) return null
        return supported
            .filter { it.width == current.width && it.height == current.height && it.refreshRate >= MIN_UI_HZ }
            .minWithOrNull(compareByDescending<ModeInfo> { it.refreshRate }.thenBy { it.modeId })
            ?.modeId
    }
}

/** One Activity window's display-mode preference (Android impl: [AndroidUiModeWindow]). */
internal interface UiModeWindow {
    /** External-player window: it never shows menus, so it never asks for a UI mode. */
    val playerOnly: Boolean
    val currentMode: ModeInfo?
    val supportedModes: List<ModeInfo>
    fun setPreferred(displayModeId: Int, refreshRate: Float)
}

/** A player that has a content match on the display. */
internal interface DisplayMatchHolder {
    /** No activity is started any more: drop the surface vote, but remember what to re-apply. */
    fun onHostStopped()
    fun onHostStarted()
}

/**
 * INVARIANT: the window carries a mode preference only while no player holds a content match and an activity
 * is started. Every player exit goes through [exit]. Window attributes only, never a system setting.
 * Main-thread only.
 */
internal class UiDisplayModeController {
    private var window: UiModeWindow? = null
    private val started = mutableSetOf<UiModeWindow>()
    private val holders = linkedSetOf<DisplayMatchHolder>()

    /**
     * Exited players whose deferred surface restore is not out yet. A set, not a count: a superseded restore
     * never reports back, and the player's next [contentStarted] is what clears it.
     */
    private val settling = mutableSetOf<DisplayMatchHolder>()

    /**
     * Android has no public "default mode" getter: the rate seen before this app ever asked for anything
     * stands in for it. Latched, because later readings show our own preference or a content match.
     */
    private var defaultRate: Float? = null

    var hostStopped = false
        private set

    fun attach(w: UiModeWindow) {
        window = w
        applyUi()
    }

    fun onStart(w: UiModeWindow) {
        window = w
        started += w
        val resumed = hostStopped
        hostStopped = false
        if (resumed) holders.toList().forEach { it.onHostStarted() }
        applyUi()
    }

    fun onStop(w: UiModeWindow) {
        started -= w
        w.setPreferred(0, 0f)
        // A newer activity can start before the older one stops: only the last stop suspends the players.
        if (started.isEmpty()) {
            hostStopped = true
            holders.toList().forEach { it.onHostStopped() }
        }
    }

    fun onDestroy(w: UiModeWindow) {
        w.setPreferred(0, 0f)
        started -= w
        if (window === w) window = null
    }

    /** A player is about to match the display to its content: get out of its way. */
    fun contentStarted(holder: DisplayMatchHolder) {
        holders += holder
        settling -= holder
        window?.setPreferred(0, 0f)
    }

    /**
     * The one player-exit choke point: surface frame rate first, then the window preference. Idempotent.
     * [settle] holds the window vote back until a deferred surface restore has been issued.
     */
    fun exit(
        holder: DisplayMatchHolder,
        restore: () -> Boolean,
        resetSurface: () -> Unit,
        settle: (() -> Unit) -> Unit = { it() }
    ) {
        clearSurfaceVote(restore, resetSurface)
        holders -= holder
        settling += holder
        settle {
            settling -= holder
            applyUi()
        }
    }

    fun applyUi() {
        val w = window ?: return
        if (holders.isNotEmpty() || settling.isNotEmpty()) return
        val current = w.currentMode
        val default = defaultRate ?: current?.refreshRate?.also { defaultRate = it }
        val modeId = if (hostStopped || w.playerOnly || current == null || default == null) null
        else UiDisplayModeChooser.choose(current, w.supportedModes, default)
        w.setPreferred(modeId ?: 0, 0f)
    }
}

/** restore() is the final word on a surface; the seamless-only reset is issued only when no restore was. */
internal fun clearSurfaceVote(restore: () -> Boolean, resetSurface: () -> Unit) {
    if (!restore()) resetSurface()
}

internal val UiDisplayMode = UiDisplayModeController()

internal fun UiDisplayModeController.attach(w: AndroidUiModeWindow, playerOnly: Boolean) {
    w.playerOnly = playerOnly
    attach(w)
}

internal class AndroidUiModeWindow(private val window: Window) : UiModeWindow {
    override var playerOnly = false

    private fun display(): Display? =
        (window.context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)

    private fun Display.Mode.info() = ModeInfo(modeId, physicalWidth, physicalHeight, refreshRate)

    override val currentMode: ModeInfo? get() = display()?.mode?.info()

    override val supportedModes: List<ModeInfo> get() = display()?.supportedModes?.map { it.info() }.orEmpty()

    override fun setPreferred(displayModeId: Int, refreshRate: Float) {
        val attrs = window.attributes
        if (attrs.preferredDisplayModeId == displayModeId && attrs.preferredRefreshRate == refreshRate) return
        attrs.preferredDisplayModeId = displayModeId
        attrs.preferredRefreshRate = refreshRate
        window.attributes = attrs
    }
}
