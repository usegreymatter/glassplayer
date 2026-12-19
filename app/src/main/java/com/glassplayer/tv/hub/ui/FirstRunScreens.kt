package com.glassplayer.tv.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.focus.SafeFocus
import com.glassplayer.tv.hub.focus.SafeFocusTarget
import com.glassplayer.tv.hub.focus.safeFocusTarget
import kotlinx.coroutines.delay

/** Draws the first-run layer instead of Home while it is up; false leaves the normal Hub content in place. */
@Composable
internal fun firstRunShowing(viewModel: HubViewModel, route: HubRoute, settings: HubSettingsUiState): Boolean {
    val phase by viewModel.firstRun.phase.collectAsState()
    if (phase == FirstRunPhase.HIDDEN || route != HubRoute.Home) return false
    if (phase == FirstRunPhase.CONNECTED) {
        FirstRunConnectedScreen(viewModel.firstRun::dismiss)
        LaunchedEffect(Unit) {
            delay(FirstRunFlow.CONNECTED_MS)
            viewModel.firstRun.dismiss()
        }
    } else {
        FirstRunScanScreen(settings.lanServerUrl, settings.lanServerError != null, viewModel.firstRun::dismiss)
    }
    return true
}

/** QR, one sentence and Skip. Skip holds the focus, so one centre press goes to Home; Back does the same. */
@Composable
internal fun FirstRunScanScreen(lanUrl: String?, failed: Boolean, onSkip: () -> Unit) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val skip = remember { SafeFocusTarget() }
    LaunchedEffect(Unit) { SafeFocus.requestWhenAttached(skip) }
    BackHandler(onBack = onSkip)
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
    ) {
        Text(
            text = stringResource(R.string.onboarding_scan_title),
            color = palette.textPrimary,
            fontSize = 26.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
        Text(
            text = stringResource(R.string.onboarding_scan_sentence),
            color = palette.textSecondary,
            fontSize = 14.sp,
            textAlign = TextAlign.Center
        )
        if (lanUrl != null) {
            QrCodeCard(content = lanUrl, size = 280.dp) // ScreenFitRules never draws a QR smaller than this
        } else {
            Text(
                text = stringResource(if (failed) R.string.phone_server_error else R.string.phone_starting),
                color = palette.textMuted,
                fontSize = 14.sp,
                textAlign = TextAlign.Center
            )
        }
        HubGlassPill(
            label = stringResource(R.string.onboarding_skip),
            onClick = onSkip,
            modifier = Modifier.safeFocusTarget(skip).reach("skip")
        )
    }
}

/** Shown for a moment after the phone's submit; it holds the focus so no key press lands elsewhere. */
@Composable
internal fun FirstRunConnectedScreen(onDismiss: () -> Unit) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val target = remember { SafeFocusTarget() }
    LaunchedEffect(Unit) { SafeFocus.requestWhenAttached(target) }
    BackHandler(onBack = onDismiss)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = stringResource(R.string.onboarding_connected),
            color = palette.textPrimary,
            fontSize = 30.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.safeFocusTarget(target).reach("connected").focusable().padding(24.dp)
        )
    }
}
