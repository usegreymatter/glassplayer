package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.HubCredentials
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The "Scan with your phone" layer over Home: waiting for the phone, the short confirmation, or gone. */
internal enum class FirstRunPhase { HIDDEN, SCAN, CONNECTED }

internal object FirstRunFlow {
    /** How long "Connected" stays up before Home. */
    const val CONNECTED_MS = 1_500L

    fun hasSource(creds: HubCredentials): Boolean = creds.hasAnyDebridAuth || creds.scraperBaseUrls.isNotEmpty()
}

/**
 * State of the first-run layer. The scan screen is offered once per install: the persisted flag is set on
 * the first launch, whether or not anything was configured by then. Pure JVM.
 */
internal class FirstRunController(seen: Boolean, markSeen: () -> Unit, hasSource: Boolean) {
    private val _phase = MutableStateFlow(if (!seen && !hasSource) FirstRunPhase.SCAN else FirstRunPhase.HIDDEN)
    val phase: StateFlow<FirstRunPhase> = _phase.asStateFlow()

    init {
        if (!seen) markSeen()
    }

    /** Skip, Back, or the confirmation has been shown. */
    fun dismiss() {
        _phase.value = FirstRunPhase.HIDDEN
    }

    /**
     * A phone submit succeeded. True when the TV should show "Connected" and go Home: the scan screen was
     * waiting for it, or this submit gave a TV without any source its first one from Home or Settings.
     * Playback is never interrupted. A submit that leaves the TV without a source keeps the scan screen up.
     */
    fun onPhoneSaved(hadSource: Boolean, hasSource: Boolean, route: HubRoute): Boolean {
        val current = _phase.value
        if (current == FirstRunPhase.CONNECTED) return false
        if (current == FirstRunPhase.SCAN && !hasSource) return false
        val finishesSetup = current == FirstRunPhase.SCAN ||
            (!hadSource && hasSource && (route == HubRoute.Home || route == HubRoute.Settings))
        val connected = finishesSetup && route !is HubRoute.Player
        _phase.value = if (connected) FirstRunPhase.CONNECTED else FirstRunPhase.HIDDEN
        return connected
    }
}
