package com.glassplayer.tv.hub.voice

import com.glassplayer.tv.hub.data.FlightRecorder
import com.glassplayer.tv.hub.ui.VoiceAliasDecision

enum class VoicePressSource(val tag: String) { KEY("key"), STAR("star"), ALIAS("alias"), SEARCH("search") }

/** One `voice_press` line per voice press: where it came from and what became of it. Logging only. */
class VoicePressLog(
    private val clock: () -> Long,
    private val sink: (String) -> Unit
) {
    private var searchKeyAtMs: Long? = null

    fun log(source: VoicePressSource, outcome: String) = sink("source=${source.tag} outcome=$outcome")

    /** A voice key's first down. [searchKey] presses may come back through onSearchRequested. */
    fun key(outcome: String, searchKey: Boolean = false) {
        if (searchKey) searchKeyAtMs = clock()
        log(VoicePressSource.KEY, outcome)
    }

    fun search(outcome: String) {
        val keyAt = searchKeyAtMs
        searchKeyAtMs = null
        if (keyAt == null || clock() - keyAt > SAME_PRESS_MS) log(VoicePressSource.SEARCH, outcome)
    }

    companion object {
        private const val SAME_PRESS_MS = 1_000L

        val default = VoicePressLog(android.os.SystemClock::elapsedRealtime) { FlightRecorder.system("voice_press", it) }

        /** The checks of the key and search handlers, in their order. */
        fun hubOutcome(hubReady: Boolean, voiceIdle: Boolean, inPlayer: Boolean, onProfiles: Boolean): String = when {
            !hubReady -> "no_hub"
            !voiceIdle -> "voice_busy"
            inPlayer -> "player"
            onProfiles -> "profile_picker"
            else -> "started"
        }

        fun starOutcome(
            activityStarted: Boolean,
            fromHistory: Boolean,
            onProfiles: Boolean,
            voiceFree: Boolean,
            sinceLastMs: Long
        ): String = when {
            !activityStarted -> "not_started"
            fromHistory -> "from_history"
            onProfiles -> "profile_picker"
            !voiceFree -> "voice_busy"
            sinceLastMs < 600L -> "debounce"
            else -> "started"
        }

        /** [decision] is what [VoiceAliasGuard] said; START has no outcome yet. */
        fun aliasOutcome(decision: VoiceAliasDecision, pickerLocked: Boolean): String? = when (decision) {
            VoiceAliasDecision.START -> null
            VoiceAliasDecision.DEFER_UNTIL_RESUMED -> "deferred"
            VoiceAliasDecision.DROP -> if (pickerLocked) "profile_picker" else "debounce"
        }

        /** Why a queued alias launch was refused at the launch boundary. */
        fun boundaryDrop(resumed: Boolean, pickerLocked: Boolean, samePause: Boolean): String = when {
            !resumed -> "not_resumed"
            pickerLocked -> "profile_picker"
            !samePause -> "paused_since"
            else -> "newer_press"
        }
    }
}
