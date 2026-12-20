package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.LanKeyExportConfirmation
import kotlinx.coroutines.delay

/**
 * Small TV banner for the LAN "export API keys" confirmation. Hidden unless a phone asked for keys.
 * Shows Approve/Deny, then the one-time code (never logged) the user types on the phone.
 */
@Composable
fun LanKeyExportBanner(viewModel: HubViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.lanKeyExportState.collectAsState()
    val s = state
    if (s is LanKeyExportConfirmation.State.Idle) return

    val expiresAt = when (s) {
        is LanKeyExportConfirmation.State.AwaitingApproval -> s.expiresAtMs
        is LanKeyExportConfirmation.State.Approved -> s.expiresAtMs
        else -> 0L
    }
    // Lazily applies expiry so the banner disappears on its own after the TTL.
    LaunchedEffect(s) {
        delay((expiresAt - com.glassplayer.tv.hub.data.MonotonicClock.nowMs()).coerceAtLeast(0L) + 250L)
        viewModel.expireLanKeyExport()
    }

    val shape = HubShape.Card
    Column(
        modifier = modifier
            .clip(shape)
            .background(HubTokens.GlassFillFocused)
            .border(HubStroke.Hairline, Color(0x77FFFFFF), shape)
            .padding(horizontal = 24.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        when (s) {
            is LanKeyExportConfirmation.State.AwaitingApproval -> {
                val focus = androidx.compose.runtime.remember { FocusRequester() }
                LaunchedEffect(Unit) { com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(focus) }
                Text(
                    stringResource(R.string.settings_lan_export_title),
                    color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold
                )
                Text(stringResource(R.string.settings_lan_export_body), color = Color(0xCCFFFFFF), fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BannerButton(stringResource(R.string.settings_lan_export_approve), Modifier) { viewModel.approveLanKeyExport() }
                    // Default focus is Deny so a stray remote OK press can never authorize an export.
                    BannerButton(stringResource(R.string.settings_lan_export_deny), Modifier.focusRequester(focus)) { viewModel.denyLanKeyExport() }
                }
            }
            is LanKeyExportConfirmation.State.Approved -> {
                Text(stringResource(R.string.settings_lan_export_code), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(s.code, color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Bold)
                BannerButton(stringResource(R.string.profile_cancel), Modifier) { viewModel.denyLanKeyExport() }
            }
            else -> Unit
        }
    }
}

@Composable
private fun BannerButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    val shape = HubShape.Pill
    // The banner is always dark, so focus uses the dark palette whatever the theme.
    val dark = hubThemePalette(HubThemeMode.PURE_OLED)
    var focused by remember { mutableStateOf(false) }
    Text(
        text = label,
        color = if (focused) dark.focusText else Color.White,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        modifier = modifier
            .clip(shape)
            .then(
                if (focused) Modifier.background(dark.focusFill)
                else Modifier.border(HubStroke.Hairline, Color(0x99FFFFFF), shape)
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 8.dp)
    )
}
