package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

/** Provides [LocalKidsExpiries] to [content]. A leaf, so the signal is not collected in the NavHost root. */
@Composable
internal fun ProvideKidsExpiries(viewModel: HubViewModel, content: @Composable () -> Unit) {
    val expiries by viewModel.kidsRatings.expiries.collectAsState()
    CompositionLocalProvider(LocalKidsExpiries provides expiries, content = content)
}
