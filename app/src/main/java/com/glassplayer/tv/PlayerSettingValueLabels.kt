package com.glassplayer.tv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext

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
    val speedTemplate: String,
    /** UI language, for full language names in the Language Filter value. */
    val locale: java.util.Locale = java.util.Locale.US,
    /** Translates a stored value token ("Small", "Fit", "Auto"); identity in JVM tests. */
    val value: (String) -> String = { it }
)

/** Resolved once per locale/configuration change, not on every recomposition. */
@Composable
internal fun rememberPlayerSettingValueLabels(): PlayerSettingValueLabels {
    val resources = LocalContext.current.resources
    val configuration = LocalConfiguration.current
    return remember(configuration) {
        PlayerSettingValueLabels(
            on = resources.getString(R.string.settings_value_on),
            off = resources.getString(R.string.settings_value_off),
            autoBitstream = resources.getString(R.string.sheet_value_auto_bitstream),
            autoPcm = resources.getString(R.string.sheet_value_auto_pcm),
            onAutomatic = resources.getString(R.string.sheet_value_on_automatic),
            offShowButton = resources.getString(R.string.sheet_value_off_show_button),
            offPassthroughOn = resources.getString(R.string.sheet_value_off_passthrough_on),
            speedTemplate = resources.getString(R.string.sheet_value_speed),
            locale = configuration.locales[0],
            value = resources::playerValueText
        )
    }
}
