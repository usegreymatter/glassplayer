package com.glassplayer.tv.hub.ui

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.ProfileStore
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.versions.VersionFilterStore
import com.glassplayer.tv.hub.versions.VersionsViewMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * D18 F1 gate on the real [HubDetailScreen]: DOWN through the Full versions list and back UP. Every DOWN lands on
 * the next row, UP retraces DOWN, neither the page nor the focus ring moves against the key, and focus stays on screen.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class DetailScreenDpadGateTest {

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

    private lateinit var inputMode: InputModeManager

    /**
     * One settled state. Tops are unclipped root pixels. [previousTop] is where the row focused before this press
     * sits now (null when it is no longer composed), [skipped] the version rows lying between it and the focused one.
     */
    private data class Step(
        val tag: String,
        val top: Float,
        val onScreen: Boolean,
        val previousTop: Float?,
        val skipped: List<String>
    ) {
        override fun toString() = "${tag.removePrefix(PREFIX)}@${top.toInt()}" +
            "(prev@${previousTop?.toInt()}${if (skipped.isEmpty()) "" else " skipped=$skipped"}${if (onScreen) "" else " OFF"})"
    }

    @Test
    fun dpad_walk_through_real_detail_versions_is_stable_and_reversible() {
        VersionFilterStore(RuntimeEnvironment.getApplication())
            .saveMode(ProfileStore.DEFAULT_PROFILE_ID, VersionsViewMode.FULL)
        rule.setContent {
            inputMode = LocalInputModeManager.current
            // Clickable rows refuse focus in touch mode, and the screen asks for focus as soon as it composes.
            remember { inputMode.requestInputMode(InputMode.Keyboard) }
            Screen()
        }
        focusFirstRow()

        val down = arrayListOf(record(null))
        while (down.size <= MAX_PRESSES) {
            val next = press(Key.DirectionDown, down.last())
            if (next.tag == down.last().tag) break
            down += next
        }
        val up = arrayListOf(down.last())
        repeat(down.size - 1) { up += press(Key.DirectionUp, up.last()) }

        val trace = "\nDOWN $down\nUP   $up"
        println(trace) // kept on a pass too, to compare a base run with a fixed one
        val found = violations(down, up)
        assertTrue("fewer than $MIN_ROWS version rows walked$trace", down.size >= MIN_ROWS)
        assertEquals(trace, emptyList<String>(), found)
    }

    @androidx.compose.runtime.Composable
    private fun Screen() {
        val ranked = remember { StreamRanker.rank(streams()) }
        // Only parameters the debug ScreenMatrixActivity passes, so this file also compiles on the pre-fix screen.
        HubDetailScreen(
            state = HubDetailUiState(meta = movie, rankedStreams = ranked),
            lanServerUrl = "http://example.invalid:8765",
            lanServerError = null,
            focusSourcesOnOpen = true,
            onBack = {},
            onSmartPlay = { _, _, _, _ -> },
            onCancelSmartPlay = {},
            onPlayStream = { _, _, _, _, _ -> },
            onOrderUncachedStream = {},
            onToggleWatchlist = {},
            onRequestRecap = { _, _, _, _, _ -> },
            onDismissRecap = {},
            onEnsureLanServer = {},
            onSelectSeason = {},
            onSelectEpisode = { _, _ -> },
            onOpenSimilar = {}
        )
    }

    // Recorder

    private val versionRow = SemanticsMatcher("version row") { isVersionRow(tagOf(it)) }

    private fun tagOf(node: SemanticsNode): String = node.config.getOrNull(SemanticsProperties.TestTag).orEmpty()

    private fun isVersionRow(tag: String) = tag.startsWith("${PREFIX}hdr_") || tag.startsWith("${PREFIX}item_")

    private fun rows(): List<SemanticsNode> =
        rule.onAllNodes(versionRow).fetchSemanticsNodes().sortedBy { it.positionInRoot.y }

    private fun settle() {
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
    }

    private fun focusFirstRow() {
        settle()
        val focused = rule.onAllNodes(isFocused()).fetchSemanticsNodes()
        if (focused.none { isVersionRow(tagOf(it)) }) {
            rule.onNodeWithTag(tagOf(rows().first())).performSemanticsAction(SemanticsActions.RequestFocus)
            settle()
        }
        val start = tagOf(rule.onNode(isFocused()).fetchSemanticsNode())
        assertTrue("walk must start on the first group header, not '$start'", start.startsWith("${PREFIX}hdr_"))
    }

    private fun record(previous: Step?): Step {
        val node = rule.onNode(isFocused()).fetchSemanticsNode()
        val screenHeight = rule.onRoot().fetchSemanticsNode().size.height
        val top = node.positionInRoot.y
        val rows = rows()
        val previousTop = previous?.let { p -> rows.firstOrNull { tagOf(it) == p.tag }?.positionInRoot?.y }
        val skipped = if (previousTop == null) emptyList() else rows
            .filter { it.positionInRoot.y > minOf(previousTop, top) && it.positionInRoot.y < maxOf(previousTop, top) }
            .map { tagOf(it).removePrefix(PREFIX) }
        return Step(
            tag = tagOf(node),
            top = top,
            onScreen = top >= -TOLERANCE_PX && top + node.size.height <= screenHeight + TOLERANCE_PX,
            previousTop = previousTop,
            skipped = skipped
        )
    }

    private fun press(key: Key, from: Step): Step {
        rule.onRoot().performKeyInput { pressKey(key) }
        settle()
        return record(from)
    }

    private fun violations(down: List<Step>, up: List<Step>): List<String> {
        val out = ArrayList<String>()
        val retraced = down.map { it.tag }.reversed()
        if (up.map { it.tag } != retraced) out += "UP order is not the reverse of DOWN"
        out += moves("DOWN", down, 1f)
        out += moves("UP", up, -1f)
        (down + up).forEach {
            if (!isVersionRow(it.tag)) out += "focus left the version rows: ${it.tag}"
            if (!it.onScreen) out += "${it.tag} focused off screen"
        }
        return out
    }

    /** [direction] is +1 for DOWN, -1 for UP. */
    private fun moves(name: String, walk: List<Step>, direction: Float): List<String> {
        val out = ArrayList<String>()
        walk.zipWithNext().forEach { (from, to) ->
            val step = "$name ${from.tag.removePrefix(PREFIX)} -> ${to.tag.removePrefix(PREFIX)}"
            val previousNow = to.previousTop
            if (previousNow == null) {
                out += "$step: the row just left is gone from the screen"
                return@forEach
            }
            if ((to.top - previousNow) * direction <= 0f) out += "$step: went the wrong way in the list"
            if (to.skipped.isNotEmpty()) out += "$step: skipped ${to.skipped}"
            if ((to.top - from.top) * direction < -TOLERANCE_PX) out += "$step: focus ring moved against the key"
            if ((from.top - previousNow) * direction < -TOLERANCE_PX) out += "$step: page scrolled against the key"
        }
        return out
    }

    // Fixture: the shape of ScreenMatrixActivity's (the debug source set is not visible to unit tests)

    private val movie = MediaItemMeta(
        tmdbId = 1, mediaType = "movie",
        title = "A Deliberately Very Long Sample Film Title That Must Ellipsize On Every Screen Size",
        year = 2024, overview = "Fixture overview.", rating = 7.5, runtimeMin = 128
    )

    private fun streams(): List<ScraperStream> = (1..12).map {
        val res = if (it % 3 == 0) "1080p" else "2160p"
        ScraperStream(
            infoHash = "matrix$it", title = "Sample.Film.$res.WEB-DL-FX$it", resolution = res,
            hdrTag = if (it % 2 == 0) "HDR10" else null, sizeBytes = (4L + it) * 1024 * 1024 * 1024,
            directUrl = "https://example.invalid/$it.mkv"
        )
    }

    private companion object {
        const val PREFIX = "reach:app:version_"
        const val MIN_ROWS = 8
        const val MAX_PRESSES = 20
        const val TOLERANCE_PX = 8f
    }
}
