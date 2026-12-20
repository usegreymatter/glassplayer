package com.glassplayer.tv.hub.ui

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.glassplayer.tv.hub.data.ProfileStore
import com.glassplayer.tv.hub.versions.AudioClass
import com.glassplayer.tv.hub.versions.Availability
import com.glassplayer.tv.hub.versions.HdrType
import com.glassplayer.tv.hub.versions.LabelLang
import com.glassplayer.tv.hub.versions.ResolutionTier
import com.glassplayer.tv.hub.versions.SourceType
import com.glassplayer.tv.hub.versions.VersionDisplayCaps
import com.glassplayer.tv.hub.versions.VersionFilterStore
import com.glassplayer.tv.hub.versions.VersionItem
import com.glassplayer.tv.hub.versions.VersionsEnv
import com.glassplayer.tv.hub.versions.VersionsStyle
import com.glassplayer.tv.hub.versions.VersionsViewMode
import com.glassplayer.tv.hub.versions.rememberVersionsPanel
import com.glassplayer.tv.hub.versions.versionsPanelItems
import com.glassplayer.tv.hub.versions.wholeBoundsIntoView
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * D18 F1 gate: a composed D-pad walk down the Detail page and back up. After every press settles:
 * UP retraces DOWN, the page never scrolls against the pressed direction, and the focused node is fully on screen.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class DetailDpadScrollGateTest {

    /** Declares the host activity here (the ui-test manifest is debug-only) and makes the device a TV. */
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
    private lateinit var host: LazyListState
    private lateinit var inputMode: InputModeManager

    private val expectedDown = listOf(
        "hero", "chips",
        "version_hdr_UHD_REMUX", "version_item_v0", "version_item_v1", "version_item_v2",
        "version_hdr_FHD_REMUX", "version_item_v3", "version_item_v4", "version_item_v5",
        "version_hdr_HD_AND_LOWER", "version_item_v6",
        "cast_0", "similar_0"
    )

    @Test
    fun shipped_host_passes_the_gate() {
        VersionFilterStore(RuntimeEnvironment.getApplication())
            .saveMode(ProfileStore.DEFAULT_PROFILE_ID, VersionsViewMode.FULL)
        rule.setContent {
            inputMode = LocalInputModeManager.current
            host = rememberLazyListState()
            ShippedHost(host)
        }
        focusStart()

        val (down, up) = walkDownThenUp()

        assertEquals(expectedDown, down.map { it.tag })
        assertEquals(emptyList<String>(), violations(down, up))
    }

    // Recorder

    private data class Step(val tag: String, val scroll: Long, val fullyVisible: Boolean)

    private fun focusStart() {
        rule.runOnIdle {
            inputMode.requestInputMode(InputMode.Keyboard) // clickable rows refuse focus in touch mode
            start.requestFocus()
        }
        rule.waitForIdle()
    }

    private fun record(): Step {
        val node = rule.onNode(isFocused()).fetchSemanticsNode()
        val raw = node.config.getOrNull(SemanticsProperties.TestTag).orEmpty().removePrefix("reach:app:")
        // The chip strip is one row of the page, whichever of its chips holds focus.
        val tag = if (raw.startsWith("version_chip_")) "chips" else raw
        // boundsInRoot is clipped by the lists and the screen; size is not.
        val fullyVisible = node.boundsInRoot.height >= node.size.height - 1f
        val scroll = rule.runOnIdle { host.firstVisibleItemIndex * 1_000_000L + host.firstVisibleItemScrollOffset }
        return Step(tag, scroll, fullyVisible)
    }

    private fun press(key: Key): Step {
        rule.onRoot().performKeyInput { pressKey(key) }
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        return record()
    }

    private fun walkDownThenUp(): Pair<List<Step>, List<Step>> {
        val presses = expectedDown.size - 1
        val down = listOf(record()) + List(presses) { press(Key.DirectionDown) }
        val up = listOf(down.last()) + List(presses) { press(Key.DirectionUp) }
        return down to up
    }

    private fun violations(down: List<Step>, up: List<Step>): List<String> {
        val out = ArrayList<String>()
        val retraced = down.map { it.tag }.reversed()
        if (up.map { it.tag } != retraced) out += "UP order ${up.map { it.tag }} is not $retraced"
        down.zipWithNext().filter { (a, b) -> b.scroll < a.scroll }
            .forEach { (a, b) -> out += "DOWN scrolled back: ${a.tag} ${a.scroll} -> ${b.tag} ${b.scroll}" }
        up.zipWithNext().filter { (a, b) -> b.scroll > a.scroll }
            .forEach { (a, b) -> out += "UP scrolled forward: ${a.tag} ${a.scroll} -> ${b.tag} ${b.scroll}" }
        (down + up).filterNot { it.fullyVisible }.forEach { out += "${it.tag} focused off screen" }
        return out
    }

    // Shipped page: real host, real version rows, real row-entry and UP wiring

    @Composable
    private fun ShippedHost(state: LazyListState) {
        val items = remember { versions() }
        val env = remember { VersionsEnv(VersionDisplayCaps.UNLIMITED, LabelLang.of("en")) }
        val panel = rememberVersionsPanel(
            items = items, env = env, style = VersionsStyle.glass(), listState = state,
            hostStartIndex = 1, allowOrder = false, onPlay = {}
        )
        DetailScrollHost(state, PaddingValues(horizontal = 48.dp, vertical = 28.dp)) {
            item(key = "hero") { Hero() }
            versionsPanelItems(panel)
            item(key = "cast_row") { CardRow("cast", 112.dp, 150.dp, remembersEntry = true) { panel.focusLast() } }
            item(key = "similar_row") { CardRow("similar", 150.dp, 220.dp, remembersEntry = true) }
        }
    }

    /** Three groups of at most three copies (nothing collapsed), sizes far enough apart to stay separate rows. */
    private fun versions(): List<VersionItem> = listOf(
        copy(0, ResolutionTier.UHD_4K, 80), copy(1, ResolutionTier.UHD_4K, 70), copy(2, ResolutionTier.UHD_4K, 60),
        copy(3, ResolutionTier.FHD, 40), copy(4, ResolutionTier.FHD, 34), copy(5, ResolutionTier.FHD, 28),
        copy(6, ResolutionTier.HD, 4)
    )

    private fun copy(i: Int, resolution: ResolutionTier, gb: Int) = VersionItem(
        id = "v$i", resolution = resolution, source = SourceType.REMUX, hdr = HdrType.SDR,
        audio = AudioClass.SURROUND, sizeBytes = gb * VersionItem.GB, availability = Availability.READY,
        rawFilename = "v$i.mkv", combinedScore = 100 - i
    )

    // Shared page sections

    @Composable
    private fun Hero() {
        Box(Modifier.fillMaxWidth().height(300.dp).wholeBoundsIntoView()) {
            Box(
                Modifier.align(Alignment.BottomStart).size(160.dp, 44.dp)
                    .focusRequester(start).testTag("hero").focusable()
            )
        }
    }

    @Composable
    private fun CardRow(prefix: String, width: Dp, height: Dp, remembersEntry: Boolean, onUp: (() -> Boolean)? = null) {
        val entry = if (remembersEntry) rememberRowEntry() else null
        LazyRow(
            modifier = Modifier.fillMaxWidth().onUpKey(onUp).then(entry?.row("0") ?: Modifier),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            items((0..7).toList(), key = { it }) { i ->
                Box((entry?.card("$i") ?: Modifier).size(width, height).testTag("${prefix}_$i").focusable())
            }
        }
    }
}
