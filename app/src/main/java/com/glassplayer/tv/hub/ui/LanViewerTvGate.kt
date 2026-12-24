package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.LivePlayerBridge
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanAction
import com.glassplayer.tv.hub.data.LanRefusal
import com.glassplayer.tv.hub.data.LanRefusedException
import com.glassplayer.tv.hub.data.LanRequestStamp
import com.glassplayer.tv.hub.data.LanViewerGate
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/* The TV's side of phone requests: one check, on Main, before every TV or player effect. */

internal fun LanAction.kidsFeature(): KidsFeature = when (this) {
    LanAction.ORDER -> KidsFeature.PHONE_ORDER
    LanAction.REMOTE_PLAY -> KidsFeature.PHONE_REMOTE_PLAY
    LanAction.ASK_AI -> KidsFeature.PHONE_ASK_AI
    LanAction.PLAYER_CONTROLS -> KidsFeature.PHONE_PLAYER_CONTROLS
    LanAction.MOVIE_NIGHT -> KidsFeature.MOVIE_NIGHT
    LanAction.WATCH_PARTY -> KidsFeature.WATCH_PARTY
    LanAction.KEY_EXPORT -> KidsFeature.PHONE_KEY_EXPORT
    LanAction.SETUP -> KidsFeature.PHONE_SETUP_SAVE
    LanAction.DIAGNOSTICS -> KidsFeature.DIAGNOSTICS
}

/** Main only: is [stamp] still the viewer, and may the profile active in this same turn do [action]? */
internal fun HubViewModel.lanRefusal(stamp: Long, action: LanAction): LanRefusal? {
    val confirmed = confirmStoredViewer() // first: following the store makes [stamp] stale
    val current = confirmed && profileGeneration.get() == stamp
    // The launch PIN lock covers the phone too.
    return viewerRefusal(viewerAllows(action.kidsFeature()), current) { continueRequiresPin() }
}

/** The one ordering of refusals, shared by both phone servers. */
internal fun viewerRefusal(allowed: Boolean, current: Boolean, locked: () -> Boolean): LanRefusal? = when {
    !allowed -> LanRefusal.KIDS
    !current -> LanRefusal.STALE
    locked() -> LanRefusal.LOCKED
    else -> null
}

/** Runs [effect] in one Main turn for the current phone request, after [lanRefusal]. Call again after a suspension. */
internal suspend fun <T> HubViewModel.forPhone(action: LanAction, effect: () -> Result<T>): Result<T> {
    val stamp = currentCoroutineContext()[LanRequestStamp]?.generation ?: profileGeneration.get()
    return withContext(Dispatchers.Main.immediate) {
        val refusal = lanRefusal(stamp, action)
        if (refusal != null) Result.failure(LanRefusedException(refusal)) else effect()
    }
}

/** A phone player button: [wake] the TV, then [effect] on the live player, both only once accepted. */
internal suspend fun HubViewModel.phonePlayerButton(
    wake: () -> Unit,
    effect: (LivePlayerBridge) -> Unit,
    reply: () -> String
): Result<String> = forPhone(LanAction.PLAYER_CONTROLS) {
    wake()
    val bridge = livePlayerBridge
    if (bridge == null) {
        Result.failure(IllegalStateException(phoneStr(R.string.phone_nothing_playing)))
    } else {
        effect(bridge)
        Result.success(reply())
    }
}

internal fun HubViewModel.lanViewerGate(): LanViewerGate = object : LanViewerGate {
    override fun generation(): Long = profileGeneration.get()

    override fun diagnosticsHidden(): Boolean = !viewerAllows(KidsFeature.DIAGNOSTICS)

    override fun adultViewer(): Boolean =
        viewerAllows(KidsFeature.PHONE_SETUP_SAVE) && profileStore.isStoredActiveAdult()

    override fun locked(): Boolean = continueRequiresPin()

    override fun act(stamp: Long, action: LanAction, effect: () -> Unit): LanRefusal? = runBlocking {
        withContext(Dispatchers.Main.immediate) {
            lanRefusal(stamp, action).also { if (it == null) effect() }
        }
    }

    /**
     * Main is held for the duration of [effect], so no relock can interleave, while [effect] stays on the thread
     * that owns the settings lock. [effect] must never dispatch to Main.
     */
    override fun commit(effect: () -> Unit): LanRefusal? = holdingMain(effect) {
        if (continueRequiresPin() || storedViewerIsLocked()) LanRefusal.LOCKED else null
    }

    /** The stored viewer is read but not followed: the caller holds the settings lock. Either copy being Kids counts. */
    override fun commitSetup(effect: () -> Unit): LanRefusal? = holdingMain(effect) {
        val locked = continueRequiresPin() || storedViewerIsLocked() // reloads the store
        val allowed = viewerAllows(KidsFeature.PHONE_SETUP_SAVE) &&
            (!profileStore.activeEntry().isKids || kidsAllows(KidsFeature.PHONE_SETUP_SAVE))
        viewerRefusal(allowed, current = true) { locked }
    }

    private fun holdingMain(effect: () -> Unit, check: () -> LanRefusal?): LanRefusal? = runBlocking {
        val caller = Thread.currentThread()
        val verdict = CompletableDeferred<LanRefusal?>()
        val handOff = CompletableDeferred<Boolean>()
        val done = CountDownLatch(1)
        // immediate: a caller already on Main runs this inline instead of waiting on the Main it is blocking.
        launch(Dispatchers.Main.immediate) {
            val refusal = check()
            val elsewhere = Thread.currentThread() !== caller
            if (refusal == null && !elsewhere) effect()
            verdict.complete(refusal)
            handOff.complete(refusal == null && elsewhere)
            if (refusal == null && elsewhere) done.await()
        }
        try {
            if (handOff.await()) effect()
            verdict.await()
        } finally {
            done.countDown()
        }
    }

    override fun setupSaved(stamp: Long, publish: (HubCredentials) -> Unit) {
        scope.launch(Dispatchers.Main.immediate) {
            // Read now, not when the request wrote: a later save must never be overwritten on screen.
            if (lanRefusal(stamp, LanAction.SETUP) == null) publish(keyStore.getCredentials()) else refreshAfterStaleSetup()
        }
    }
}

/** A stale setup write: show the stored configuration with no navigation, toast or first-run change. */
private fun HubViewModel.refreshAfterStaleSetup() {
    publishStoredCredentials()
    lanConfigServer?.localUrl()?.let { url -> _settingsState.value = _settingsState.value.copy(lanServerUrl = url) }
    refreshRdAccountStatus(forceRefresh = true)
    refreshHome()
}
