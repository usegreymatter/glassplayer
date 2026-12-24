package com.glassplayer.tv

import android.content.Context
import android.os.Bundle
import com.glassplayer.tv.hub.data.LanExposureHold
import com.glassplayer.tv.hub.data.ProfileChanges
import com.glassplayer.tv.hub.data.ProfileStore
import com.glassplayer.tv.hub.ui.PinAttemptLimiter
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * A video opened by another app while the active profile is Kids needs an adult's PIN. Nothing of the player
 * exists until the gate says Allowed. Plain classes: no Compose, so the rules are tested directly.
 */

internal sealed interface GateDecision {
    data object Allow : GateDecision
    data object Refuse : GateDecision
    data class AskPin(val adult: GateProfile) : GateDecision
}

internal fun externalDecision(snapshot: ProfileSnapshot): GateDecision = when (snapshot) {
    ProfileSnapshot.Absent -> GateDecision.Allow
    ProfileSnapshot.Unknown -> GateDecision.Refuse
    is ProfileSnapshot.Known -> {
        val active = snapshot.profiles.firstOrNull { it.id == snapshot.activeId }
        val adult = snapshot.profiles.firstOrNull { !it.isKids && it.pinRecord != null }
        when {
            active == null -> GateDecision.Refuse
            !active.isKids -> GateDecision.Allow
            adult == null -> GateDecision.Refuse
            else -> GateDecision.AskPin(adult)
        }
    }
}

internal sealed interface GateState {
    data object Checking : GateState
    data class AskPin(
        val adultId: String,
        val adultName: String,
        val wrong: Boolean = false,
        val lockedMs: Long = 0L,
        val verifying: Boolean = false
    ) : GateState
    data object Refused : GateState
    data class Allowed(val byPin: Boolean) : GateState
}

/** PIN grants, in memory only: they survive an activity recreation and nothing else. */
internal class ExternalGrants {
    private class Grant(val request: String, val snapshot: ProfileSnapshot)

    private val grants = HashMap<String, Grant>()

    @Synchronized
    fun put(token: String, request: String, snapshot: ProfileSnapshot) {
        grants[token] = Grant(request, snapshot)
    }

    @Synchronized
    fun holds(token: String, request: String): Boolean = grants[token]?.request == request

    /** True only while the profiles and PINs are still the ones the adult was asked about. */
    @Synchronized
    fun covers(token: String, request: String, snapshot: ProfileSnapshot): Boolean =
        grants[token]?.let { it.request == request && it.snapshot == snapshot } == true

    @Synchronized
    fun remove(token: String) {
        grants.remove(token)
    }

    companion object {
        val process = ExternalGrants()
    }
}

/**
 * The gate of one external request. Main-thread confined; [io] does the reads and the PIN check. Every result is
 * dropped unless the gate is still open and nothing newer was started.
 */
internal class ExternalVideoGate(
    val token: String,
    private val request: String,
    private val read: () -> ProfileSnapshot,
    private val limiter: () -> PinAttemptLimiter,
    private val grants: ExternalGrants,
    main: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val io: CoroutineDispatcher = Dispatchers.IO
) {
    private sealed interface Verified {
        data class Recheck(val snapshot: ProfileSnapshot) : Verified
        data class Wrong(val lockedMs: Long) : Verified
        data class Granted(val snapshot: ProfileSnapshot) : Verified
    }

    private val scope = CoroutineScope(SupervisorJob() + main)
    private val _state = MutableStateFlow<GateState>(GateState.Checking)
    val state: StateFlow<GateState> = _state
    private var epoch = 0
    private var closed = false

    init {
        LanExposureHold.hold(this)
        // An answer is only good for the profiles it was read from. A new check also drops any read or PIN
        // check still in flight, so an older answer is never published after a change.
        val since = ProfileChanges.revision.value
        scope.launch {
            ProfileChanges.revision.collect { if (it != since) check() }
        }
    }

    fun check() {
        if (closed) return
        val mine = ++epoch
        scope.launch {
            val (snapshot, lockedMs) = withContext(io) {
                val found = read()
                val ask = externalDecision(found) as? GateDecision.AskPin
                found to (ask?.let { limiter().remainingLockMs(it.adult.id) } ?: 0L)
            }
            if (mine == epoch && !closed) settle(snapshot, lockedMs)
        }
    }

    /** A new intent reached the activity: any PIN entry or grant of this request is over. */
    fun invalidate() {
        if (closed) return
        grants.remove(token)
        // A grown-up's playback needs no grant: it stays on screen while the profiles are read again.
        if (_state.value != GateState.Allowed(byPin = false)) publish(GateState.Checking)
        check()
    }

    fun submit(pin: String) {
        val ask = _state.value as? GateState.AskPin ?: return
        if (closed || ask.verifying || pin.length != 4 || !pin.all { it in '0'..'9' }) return
        publish(ask.copy(verifying = true))
        val mine = ++epoch
        scope.launch {
            val result = withContext(io) { verify(ask.adultId, pin) }
            if (mine != epoch || closed) return@launch
            when (result) {
                is Verified.Recheck -> settle(result.snapshot, 0L)
                is Verified.Wrong -> publish(ask.copy(wrong = true, lockedMs = result.lockedMs, verifying = false))
                is Verified.Granted -> {
                    grants.put(token, request, result.snapshot)
                    publish(GateState.Allowed(byPin = true))
                }
            }
        }
    }

    private fun verify(adultId: String, pin: String): Verified {
        val before = read()
        val adult = (externalDecision(before) as? GateDecision.AskPin)?.adult
        val record = adult?.takeIf { it.id == adultId }?.pinRecord ?: return Verified.Recheck(before)
        val outcome = limiter().attempt(adultId) { ProfileStore.pinMatches(record, pin) }
        if (!outcome.verified) return Verified.Wrong(outcome.lockedForMs)
        val after = read()
        return if (after == before) Verified.Granted(before) else Verified.Recheck(after)
    }

    private fun settle(snapshot: ProfileSnapshot, lockedMs: Long) {
        when (val decision = externalDecision(snapshot)) {
            GateDecision.Allow -> publish(GateState.Allowed(byPin = false))
            GateDecision.Refuse -> {
                grants.remove(token)
                publish(GateState.Refused)
            }
            is GateDecision.AskPin -> if (grants.covers(token, request, snapshot)) {
                publish(GateState.Allowed(byPin = true))
            } else {
                grants.remove(token)
                publish(GateState.AskPin(decision.adult.id, decision.adult.name, lockedMs = lockedMs))
            }
        }
    }

    private fun publish(next: GateState) {
        // The phone server's hold changes first, so whatever reacts to the state finds it already right.
        if (next is GateState.Allowed) LanExposureHold.release(this) else LanExposureHold.hold(this)
        _state.value = next
    }

    /** [revoke] false keeps the grant for the recreated activity. */
    fun close(revoke: Boolean) {
        closed = true
        scope.cancel()
        if (revoke) grants.remove(token)
        LanExposureHold.release(this)
    }
}

/** The activity's one current external request. */
internal class ExternalVideoGates(
    private val grants: ExternalGrants,
    private val create: (token: String, request: String) -> ExternalVideoGate
) {
    var current: ExternalVideoGate? = null
        private set
    private var restored: String? = null

    /** The token comes from saved instance state only, never from an intent. */
    fun restore(saved: Bundle?) {
        restored = saved?.getString(KEY_TOKEN)
    }

    fun save(out: Bundle) {
        current?.let { out.putString(KEY_TOKEN, it.token) }
    }

    /** Replaces the previous request. A blank [mediaUrl] is not an external video: null. */
    fun open(mediaUrl: String, mimeType: String?): ExternalVideoGate? {
        current?.close(revoke = true)
        current = null
        val saved = restored
        restored = null
        if (mediaUrl.isBlank()) return null
        val request = "$mediaUrl\n${mimeType.orEmpty()}"
        val token = saved?.takeIf { grants.holds(it, request) } ?: UUID.randomUUID().toString()
        return create(token, request).also {
            current = it
            it.check()
        }
    }

    fun onNewIntent() {
        restored = null
        current?.invalidate()
    }

    fun destroy(finishing: Boolean) {
        current?.close(revoke = finishing)
        current = null
    }

    private companion object {
        const val KEY_TOKEN = "external_video_token"
    }
}

internal fun externalVideoGates(context: Context): ExternalVideoGates {
    val app = context.applicationContext
    return ExternalVideoGates(ExternalGrants.process) { token, request ->
        ExternalVideoGate(
            token, request,
            read = { readProfileSnapshot(app) },
            limiter = { PinAttemptLimiter.forFilesDir(app.filesDir) },
            grants = ExternalGrants.process
        )
    }
}
