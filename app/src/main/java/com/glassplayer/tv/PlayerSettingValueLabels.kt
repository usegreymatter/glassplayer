package com.glassplayer.tv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.res.stringResource

/** Resource-backed wording for the "More options" setting values, so [playerSettingValue] stays pure and localisable. */
@Immutable
internal data class PlayerSettingValueLabels(
    val on: String,
    val off: String,
    val autoBitstream: String,
    val autoPcm: String,
    val onAutomatic: String,
    val offShowButton: String,
    val offPassthroughOn: String,
    val speedTemplate: String
)

@Composable
internal fun rememberPlayerSettingValueLabels(): PlayerSettingValueLabels = PlayerSettingValueLabels(
    on = stringResource(R.string.sheet_value_on),
    off = stringResource(R.string.sheet_value_off),
    autoBitstream = stringResource(R.string.sheet_value_auto_bitstream),
    autoPcm = stringResource(R.string.sheet_value_auto_pcm),
    onAutomatic = stringResource(R.string.sheet_value_on_automatic),
    offShowButton = stringResource(R.string.sheet_value_off_show_button),
    offPassthroughOn = stringResource(R.string.sheet_value_off_passthrough_on),
    speedTemplate = stringResource(R.string.sheet_value_speed)
)
