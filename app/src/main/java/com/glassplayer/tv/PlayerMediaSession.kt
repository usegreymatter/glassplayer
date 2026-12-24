package com.glassplayer.tv

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.flow.distinctUntilChangedBy

/** Fast-forward / rewind step for system transport commands; matches the remote's FF/REW tap. */
internal const val TRANSPORT_SEEK_SECONDS = 10.0

/** A system transport request (remote, Assistant, headset, `cmd media_session`). */
internal enum class TransportCommand { PLAY, PAUSE, STOP, FAST_FORWARD, REWIND }

/** What the player does for a [TransportCommand], independent of which engine is running. */
internal sealed interface TransportAction {
    data class SetPaused(val paused: Boolean) : TransportAction
    data class SeekBy(val seconds: Double) : TransportAction
    data object Exit : TransportAction
}

internal fun transportAction(command: TransportCommand): TransportAction = when (command) {
    TransportCommand.PLAY -> TransportAction.SetPaused(false)
    TransportCommand.PAUSE -> TransportAction.SetPaused(true)
    TransportCommand.STOP -> TransportAction.Exit
    TransportCommand.FAST_FORWARD -> TransportAction.SeekBy(TRANSPORT_SEEK_SECONDS)
    TransportCommand.REWIND -> TransportAction.SeekBy(-TRANSPORT_SEEK_SECONDS)
}

/**
 * Which transport commands may still reach the player; one per media session. STOP exits once, and waits out an
 * engine swap (the new engine has no position yet). PLAY needs a started activity: without one there is no surface.
 */
internal class TransportGate {
    private var exited = false

    fun admit(command: TransportCommand, foreground: Boolean, engineSwitching: Boolean): Boolean {
        val allowed = !exited && when (command) {
            TransportCommand.PLAY -> foreground
            TransportCommand.STOP -> !engineSwitching
            else -> true
        }
        if (allowed && command == TransportCommand.STOP) exited = true
        return allowed
    }
}

/** Keys the Activity handles itself; play/pause/FF/REW stay with the player overlay. */
internal fun activityKeyCommand(keyCode: Int): TransportCommand? =
    if (keyCode == KeyEvent.KEYCODE_MEDIA_STOP) TransportCommand.STOP else null

internal fun transportStateOf(isPaused: Boolean, isBuffering: Boolean, hasEnded: Boolean): Int = when {
    hasEnded -> PlaybackState.STATE_STOPPED
    isPaused -> PlaybackState.STATE_PAUSED
    isBuffering -> PlaybackState.STATE_BUFFERING
    else -> PlaybackState.STATE_PLAYING
}

private const val TRANSPORT_ACTIONS = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
    PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
    PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND

/** Position is republished at most this often while playing; the system extrapolates between updates. */
private const val POSITION_REFRESH_SEC = 5

/**
 * The one system media session, alive only while the player is on screen. It talks to [PlayerEngine], so it
 * covers both engines and survives engine switches. Framework MediaSession: media3-session is not a dependency.
 */
internal class PlaybackMediaSession(lifecycle: Lifecycle) : DefaultLifecycleObserver {
    private var session: MediaSession? = null
    private var onCommand: ((TransportCommand) -> Unit)? = null
    private var foreground = false

    init {
        lifecycle.addObserver(this)
    }

    // A stopped (not PiP) activity has no surface, so a background "play" must not start audio.
    override fun onStart(owner: LifecycleOwner) {
        foreground = true
        session?.isActive = true
    }

    override fun onStop(owner: LifecycleOwner) {
        foreground = false
        session?.isActive = false
    }

    override fun onDestroy(owner: LifecycleOwner) = release()

    /** True = consumed. Acts on release so the matching UP never falls through to another app's session. */
    fun handleKey(event: KeyEvent): Boolean {
        val command = activityKeyCommand(event.keyCode) ?: return false
        val run = onCommand ?: return false
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) run(command)
        return true
    }

    @Composable
    fun Effect(
        engine: PlayerEngine,
        isEngineSwitching: () -> Boolean,
        onExit: () -> Unit,
        shownTitle: (String) -> String = { it }
    ) {
        // Collected so a viewer change republishes the metadata at once, also while paused.
        val kidsViewer = com.glassplayer.tv.hub.ui.LocalKidsViewer.current
        val latestTitle by rememberUpdatedState(shownTitle)
        val context = LocalContext.current.applicationContext
        val latestEngine by rememberUpdatedState(engine)
        val latestExit by rememberUpdatedState(onExit)
        val latestSwitching by rememberUpdatedState(isEngineSwitching)
        DisposableEffect(this) {
            val mine = start(context, { latestSwitching() }) { command ->
                when (val action = transportAction(command)) {
                    is TransportAction.SetPaused -> latestEngine.setPaused(action.paused)
                    is TransportAction.SeekBy -> latestEngine.seekRelative(action.seconds)
                    TransportAction.Exit -> latestExit()
                }
            }
            onDispose { if (session === mine) release() }
        }
        LaunchedEffect(engine, kidsViewer) {
            engine.state.distinctUntilChangedBy {
                listOf(
                    transportStateOf(it.isPaused, it.isBuffering, it.hasEnded), it.playbackSpeed, it.title,
                    it.durationSec.toLong(), it.positionSec.toLong() / POSITION_REFRESH_SEC
                )
            }.collect { publish(it.copy(title = latestTitle(it.title))) }
        }
    }

    private fun start(
        context: Context,
        isEngineSwitching: () -> Boolean,
        run: (TransportCommand) -> Unit
    ): MediaSession {
        release()
        val created = MediaSession(context, "GlassPlayer")
        val gate = TransportGate()
        // A callback already queued for a replaced or released session must not reach the player.
        val guarded: (TransportCommand) -> Unit = { command ->
            if (session === created && gate.admit(command, foreground, isEngineSwitching())) run(command)
        }
        created.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = guarded(TransportCommand.PLAY)
            override fun onPause() = guarded(TransportCommand.PAUSE)
            override fun onStop() = guarded(TransportCommand.STOP)
            override fun onFastForward() = guarded(TransportCommand.FAST_FORWARD)
            override fun onRewind() = guarded(TransportCommand.REWIND)
        }, Handler(Looper.getMainLooper()))
        session = created
        onCommand = guarded
        created.isActive = foreground
        return created
    }

    private fun publish(state: PlayerUiState) {
        val current = session ?: return
        val status = transportStateOf(state.isPaused, state.isBuffering, state.hasEnded)
        val speed = if (status == PlaybackState.STATE_PLAYING) state.playbackSpeed.toFloat() else 0f
        current.setPlaybackState(
            PlaybackState.Builder()
                .setActions(TRANSPORT_ACTIONS)
                .setState(status, (state.positionSec * 1000).toLong(), speed)
                .build()
        )
        current.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, state.title)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, (state.durationSec * 1000).toLong())
                .build()
        )
    }

    fun release() {
        session?.let {
            it.isActive = false
            it.setCallback(null)
            it.release()
        }
        session = null
        onCommand = null
    }
}
