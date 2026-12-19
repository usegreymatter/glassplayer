package com.glassplayer.phone.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.glassplayer.phone.AppGraph
import com.glassplayer.phone.PhoneApp
import com.glassplayer.tv.hub.data.MediaItemMeta

@Composable
fun PhoneRoot(app: PhoneApp) {
    if (!app.config.isConfigured) {
        SetupNeededScreen()
        return
    }
    val graph = app.graph
    val session = viewModel { SignInViewModel(graph.auth) }
    // Also flips when a token refresh is refused, which brings the sign-in page back.
    val signedIn by graph.auth.signedIn.collectAsStateWithLifecycle()
    if (signedIn) SignedInPages(graph, session.session, session::signOut) else SignInRoute(session)
}

@Composable
private fun SignInRoute(session: SignInViewModel) {
    val context = LocalContext.current
    val state by session.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { session.start() }
    SignInScreen(
        state,
        onOpenBrowser = { url ->
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (e: ActivityNotFoundException) {
                // No browser: the address is on screen to type on another device.
            }
        },
        onRetry = session::retry
    )
}

/** The three tabs, with Detail taking the whole screen over them. */
@Composable
private fun SignedInPages(graph: AppGraph, session: Int, onSignOut: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    var open by rememberSaveable { mutableStateOf<String?>(null) } // "movie:123"
    var query by rememberSaveable { mutableStateOf("") }
    val pages = rememberSaveableStateHolder()
    val snackbar = remember { SnackbarHostState() }
    val onOpen: (MediaItemMeta) -> Unit = { open = "${it.mediaType}:${it.tmdbId}" }

    val detail = open
    if (detail != null) {
        val (type, id) = detail.split(':')
        DetailRoute(graph, session, id.toInt(), type, onBack = { open = null })
        return
    }
    PhoneScaffold(tab, { tab = it }, snackbar) {
        pages.SaveableStateProvider(tab.name) {
            when (tab) {
                Tab.HOME -> HomeRoute(graph, session, onOpen, onSignOut)
                Tab.WATCHLIST -> WatchlistRoute(graph, session, onOpen, snackbar)
                Tab.SEARCH -> SearchRoute(graph, session, query, { query = it }, onOpen)
            }
        }
    }
}
