package com.glassplayer.tv.hub.data

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import org.json.JSONObject

/*
 * A phone request belongs to the viewer who was on the TV when it arrived. The server takes that stamp once per
 * request; only the TV decides whether it may still act. A server with no [LanViewerGate] (the standalone external
 * player) has no viewers and is not gated.
 */

/** What a phone request wants from the TV. */
enum class LanAction { ORDER, REMOTE_PLAY, ASK_AI, PLAYER_CONTROLS, MOVIE_NIGHT, WATCH_PARTY, KEY_EXPORT, SETUP, DIAGNOSTICS }

/** Why the TV refused. The wording carries no title or query; [LanPageArabic] holds the Arabic. */
enum class LanRefusal(val status: Int, val statusText: String, val message: String) {
    KIDS(403, "Forbidden", "Kids Mode is on. Turn it off on the TV to do this."),
    STALE(409, "Conflict", "Try again"),
    /** The active profile has a PIN nobody has entered yet: the phone may not read it or act for it. */
    LOCKED(403, "Forbidden", "Unlock the profile on the TV first.")
}

class LanRefusedException(val refusal: LanRefusal) : Exception(refusal.message)

/** Carries the request's stamp into the suspending callbacks, which check it again after each suspension. */
class LanRequestStamp(val generation: Long) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<LanRequestStamp>
}

interface LanViewerGate {
    /** The current viewer generation; any thread. */
    fun generation(): Long

    /**
     * Runs [effect] in one TV main-thread turn, only if [stamp] is current and the active viewer may do [action].
     * Null means it ran. Blocks the calling server worker.
     */
    fun act(stamp: Long, action: LanAction, effect: () -> Unit): LanRefusal?

    /**
     * A phone setup write already landed (it is device-wide and stays). [publish] gets the CURRENT stored
     * credentials if [stamp] is still current; otherwise the TV only refreshes quietly. Does not block.
     */
    fun setupSaved(stamp: Long, publish: (HubCredentials) -> Unit)

    /**
     * False while the viewer is Kids or unknown. Asked when a request is accepted and when a setup page is rendered;
     * any thread, never dispatches to Main. It admits nothing by itself: writes still go through [commitSetup].
     */
    fun adultViewer(): Boolean = true

    /** For page decoration only (links to the activity log); any thread, never blocks. The log routes use [act]. */
    fun diagnosticsHidden(): Boolean = false

    /** True while the launch PIN lock holds: setup, backup and restore answer nothing. Any thread, never blocks. */
    fun locked(): Boolean = false

    /**
     * Runs [effect] on the calling thread (which may hold the settings lock) only if unlocked at that moment.
     * Staleness is not judged: a setup write is device-wide. Null means it ran.
     */
    fun commit(effect: () -> Unit): LanRefusal? {
        if (locked()) return LanRefusal.LOCKED
        effect()
        return null
    }

    /**
     * [commit] for an [effect] that saves or restores setup: a gate with viewers also refuses one who may not.
     */
    fun commitSetup(effect: () -> Unit): LanRefusal? = commit(effect)
}

internal fun LanRefusal.json(): String = JSONObject().put("ok", false).put("message", message).toString()

internal fun LanRefusal.page(): String = LanConnectPages.shell(
    title = "GlassPlayer TV",
    extraCss = "",
    body = "<p class=\"sub\">$message</p>",
    tail = ""
)

/** Transport state only: no title, episode, cast or other metadata. */
internal fun NowPlayingSnapshot.withoutTitles() = NowPlayingSnapshot(
    title = "GlassPlayer TV",
    subtitle = "",
    positionMs = positionMs,
    durationMs = durationMs,
    isPaused = isPaused,
    nightMode = nightMode,
    cast = emptyList()
)
