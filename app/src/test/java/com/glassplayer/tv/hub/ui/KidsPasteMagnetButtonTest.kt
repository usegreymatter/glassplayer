package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.glassplayer.tv.ComposeHostActivityRule
import com.glassplayer.tv.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The "no streams" Detail screen offers Kids a retry but no paste-magnet button. */
@RunWith(RobolectricTestRunner::class)
class KidsPasteMagnetButtonTest {

    @get:Rule(order = 0)
    val hostActivity = ComposeHostActivityRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private fun text(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    @Test fun thePasteMagnetButtonIsForAdultsOnly() {
        var kids by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalKidsViewer provides kids) {
                DetailNoStreams(
                    hasConfiguredAddons = true,
                    onRetryStreams = {},
                    onOpenSettings = {},
                    onPasteMagnetQr = {}
                )
            }
        }
        compose.onNodeWithText(text(R.string.detail_paste_magnet)).assertExists()

        compose.runOnIdle { kids = true }

        compose.onNodeWithText(text(R.string.detail_retry_streams)).assertExists()
        compose.onNodeWithText(text(R.string.detail_paste_magnet)).assertDoesNotExist()
    }
}
