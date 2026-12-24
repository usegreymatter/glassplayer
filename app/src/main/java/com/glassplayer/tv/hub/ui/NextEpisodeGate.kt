package com.glassplayer.tv.hub.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/*
 * A session's next episode is shown or offered only when the play path would start it for the viewer of this moment
 * (admitsPlayback, KidsTitleGate.kt). UI reads it through [upNextLabel]; no label means no card, countdown or Next.
 */

/** Carried by a session. Equal to every other gate: it is not part of which session this is. */
class NextEpisodeGate internal constructor(private val ask: (HubPlaybackSession) -> Boolean) {
    internal fun allows(session: HubPlaybackSession): Boolean = ask(session)
    override fun equals(other: Any?): Boolean = other is NextEpisodeGate
    override fun hashCode(): Int = 0

    companion object {
        /** A session that has not been bound to a view model. */
        internal val OPEN = NextEpisodeGate { true }
    }
}

/** Stamped by navigateTo. Adults: always allowed, with no rating request. Kids: in-memory evidence only. */
internal fun HubViewModel.gateNextEpisode(session: HubPlaybackSession): HubPlaybackSession =
    session.copy(nextGate = NextEpisodeGate { admitsPlayback(it.meta, it) })

private val NoEvidence: StateFlow<Int> = MutableStateFlow(0)

/** [upNextLabel] for a composition: asked again on a viewer switch, a rating expiry and newly arrived evidence. */
@Composable
internal fun upNextLabelOnScreen(session: HubPlaybackSession?, viewModel: HubViewModel?, context: Context): String? {
    val evidence = (viewModel?.kidsRatings?.store?.revision ?: NoEvidence).collectAsState()
    return key(LocalKidsViewer.current, LocalKidsExpiries.current, evidence.value) { session?.upNextLabel(context) }
}
