package com.glassplayer.tv.hub.ui

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.glassplayer.tv.hub.data.ProfileStore
import com.glassplayer.tv.hub.versions.AudioClass
import com.glassplayer.tv.hub.versions.Availability
import com.glassplayer.tv.hub.versions.HdrType
import com.glassplayer.tv.hub.versions.LabelLang
import com.glassplayer.tv.hub.versions.ResolutionTier
import com.glassplayer.tv.hub.versions.SourceType
import com.glassplayer.tv.hub.versions.VersionDisplayCaps
import com.glassplayer.tv.hub.versions.VersionFilterState
import com.glassplayer.tv.hub.versions.VersionFilterStore
import com.glassplayer.tv.hub.versions.VersionItem
import com.glassplayer.tv.hub.versions.VersionsEnv
import com.glassplayer.tv.hub.versions.VersionsPanel
import com.glassplayer.tv.hub.versions.VersionsPanelState
import com.glassplayer.tv.hub.versions.VersionsRow
import com.glassplayer.tv.hub.versions.VersionsStyle
import com.glassplayer.tv.hub.versions.VersionsViewMode
import com.glassplayer.tv.hub.versions.rememberVersionsPanel
import com.glassplayer.tv.hub.versions.versionsPanelItems
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** UP from the section under the versions must always move focus: a key nothing acted on is never consumed. */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class UpOutOfVersionsTest {

    @get:Rule(order = 0)
    val tvDevice = object : ExternalResource() {
        override fun before() {
            val app = RuntimeEnvironment.getApplication()
            val packages = shadowOf(app.packageManager)
            packages.addActivityIfNotPresent(ComponentName(app.packageName, ComponentActivity::class.java.name))
            packages.setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        }
    }

    @get:Rule(order = 1)
    val rule = createComposeRule()

    private val start = FocusRequester()
    private lateinit var inputMode: InputModeManager

    /**
     * A panel with no focus target (NoMatch alone). Built by hand: VersionsRows.build always puts the chip strip
     * first, so this pins the contract, not a state the app reaches today.
     */
    @Test
    fun up_is_not_consumed_when_the_panel_has_no_focus_target() {
        rule.setContent {
            inputMode = LocalInputModeManager.current
            val scope = rememberCoroutineScope()
            val panel = remember {
                VersionsPanel(
                    items = emptyList(), env = env, style = VersionsStyle.glass(),
                    state = VersionsPanelState(null, ProfileStore.DEFAULT_PROFILE_ID, env.caps),
                    rows = listOf(VersionsRow.NoMatch), chips = emptyList(), listState = LazyListState(),
                    scope = scope, hostStartIndex = 0, entryKey = null, playingId = null,
                    layoutDirection = LayoutDirection.Ltr, allowOrder = false, onPlay = {}, onOrder = {}
                )
            }
            Column {
                Box(Modifier.size(100.dp).testTag("above").focusable())
                Below(Modifier.onUpKey { panel.focusLast() })
            }
        }
        focusBelow()
        pressUp()
        assertEquals("above", focusedTag())
    }

    /** The reachable case: filters hide every copy, and UP lands on the chip strip, which can undo them. */
    @Test
    fun up_reaches_the_chip_strip_when_filters_match_nothing() {
        val store = VersionFilterStore(RuntimeEnvironment.getApplication())
        store.saveMode(ProfileStore.DEFAULT_PROFILE_ID, VersionsViewMode.FULL)
        store.save(ProfileStore.DEFAULT_PROFILE_ID, VersionFilterState(arabicOnly = true))
        rule.setContent {
            inputMode = LocalInputModeManager.current
            val list = rememberLazyListState()
            val panel = rememberVersionsPanel(
                items = remember { listOf(englishOnly()) }, env = env, style = VersionsStyle.glass(),
                listState = list, allowOrder = false, onPlay = {}
            )
            DetailScrollHost(list, PaddingValues(28.dp)) {
                versionsPanelItems(panel)
                item(key = "below") { Below(Modifier.onUpKey { panel.focusLast() }) }
            }
        }
        focusBelow()
        pressUp()
        assertEquals("reach:app:version_chip_sort", focusedTag())
    }

    /** [upKey] is built by the caller as `onUpKey { panel.focusLast() }`, exactly as the screen wires it. */
    @Composable
    private fun Below(upKey: Modifier) {
        Box(upKey.size(100.dp).focusRequester(start).testTag("below").focusable())
    }

    private fun focusBelow() {
        rule.runOnIdle {
            inputMode.requestInputMode(InputMode.Keyboard)
            start.requestFocus()
        }
        rule.waitForIdle()
        assertEquals("below", focusedTag())
    }

    private fun pressUp() {
        rule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
    }

    private fun focusedTag(): String =
        rule.onNode(isFocused()).fetchSemanticsNode().config.getOrNull(SemanticsProperties.TestTag).orEmpty()

    private val env = VersionsEnv(VersionDisplayCaps.UNLIMITED, LabelLang.of("en"))

    private fun englishOnly() = VersionItem(
        id = "v0", resolution = ResolutionTier.FHD, source = SourceType.REMUX, hdr = HdrType.SDR,
        audio = AudioClass.SURROUND, sizeBytes = 8 * VersionItem.GB, availability = Availability.READY,
        rawFilename = "v0.mkv", combinedScore = 1
    )
}
