package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.res.stringResource
import com.glassplayer.tv.ENGINE_MEDIA3
import com.glassplayer.tv.ENGINE_MPV
import com.glassplayer.tv.PlayerPrefs
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.HdrMode
import com.glassplayer.tv.hub.data.PassthroughMode

/**
 * The everyday automatic rows that lead the "Picture & sound" pane. Each shows its current value as a one-line
 * summary in the title and offers one pill to change it. They reuse the existing prefs/callbacks only; the detailed
 * controls (HDR profile, clarity, ...) stay in the pane below.
 */
internal fun passthroughValueRes(mode: PassthroughMode): Int = when (mode) {
    PassthroughMode.AUTO -> R.string.settings_value_automatic
    PassthroughMode.ON -> R.string.settings_value_on
    PassthroughMode.OFF -> R.string.settings_value_off
}

/** MEDIA3 is the automatic engine; MPV is the compatibility player for files that will not start. */
internal fun engineValueRes(engine: String): Int =
    if (engine == ENGINE_MPV) R.string.settings_value_compat else R.string.settings_value_automatic

internal fun nextEngine(engine: String): String = if (engine == ENGINE_MPV) ENGINE_MEDIA3 else ENGINE_MPV

@Composable
private fun EverydayRow(
    title: String,
    subtitle: String,
    pillLabel: String,
    leftFocus: FocusRequester,
    onClick: () -> Unit
) {
    SettingsRowSection(title = title, subtitle = subtitle) {
        HubGlassPill(
            label = pillLabel,
            onClick = onClick,
            modifier = Modifier.focusProperties { start = leftFocus }
        )
    }
}

@Composable
internal fun EverydayPictureRow(
    hdrModeKey: String,
    detectedHdrLabel: String,
    leftFocus: FocusRequester,
    onSelectHdrMode: (String) -> Unit
) {
    val active = HdrMode.fromKey(hdrModeKey)
    val value = if (active == HdrMode.AUTO) {
        stringResource(R.string.settings_value_automatic_detected, detectedHdrLabel)
    } else {
        active.label
    }
    EverydayRow(
        title = stringResource(R.string.settings_row_picture, value),
        subtitle = stringResource(R.string.settings_row_picture_sub),
        pillLabel = stringResource(R.string.settings_everyday_change),
        leftFocus = leftFocus
    ) { onSelectHdrMode(HdrMode.entries[(active.ordinal + 1) % HdrMode.entries.size].key) }
}

@Composable
internal fun EverydaySoundRow(playerPrefs: PlayerPrefs, leftFocus: FocusRequester) {
    var mode by remember(playerPrefs) { mutableStateOf(playerPrefs.passthroughMode) }
    EverydayRow(
        title = stringResource(R.string.settings_row_sound, stringResource(passthroughValueRes(mode))),
        subtitle = stringResource(R.string.settings_row_sound_sub),
        pillLabel = stringResource(R.string.settings_everyday_change),
        leftFocus = leftFocus
    ) {
        mode = mode.next()
        playerPrefs.passthroughMode = mode
    }
}

@Composable
internal fun EverydayToggleRow(
    titleRes: Int,
    subtitleRes: Int,
    initial: Boolean,
    leftFocus: FocusRequester,
    onChange: (Boolean) -> Unit
) {
    var on by remember(initial) { mutableStateOf(initial) }
    EverydayRow(
        title = stringResource(titleRes, stringResource(onOffRes(on))),
        subtitle = stringResource(subtitleRes),
        pillLabel = stringResource(if (on) R.string.settings_everyday_turn_off else R.string.settings_everyday_turn_on),
        leftFocus = leftFocus
    ) {
        on = !on
        onChange(on)
    }
}

@Composable
internal fun EverydayEngineRow(playerPrefs: PlayerPrefs, leftFocus: FocusRequester) {
    var engine by remember(playerPrefs) { mutableStateOf(playerPrefs.engine) }
    EverydayRow(
        title = stringResource(R.string.settings_row_engine, stringResource(engineValueRes(engine))),
        subtitle = stringResource(R.string.settings_row_engine_sub),
        pillLabel = stringResource(R.string.settings_everyday_change),
        leftFocus = leftFocus
    ) {
        engine = nextEngine(engine)
        playerPrefs.engine = engine
    }
}
