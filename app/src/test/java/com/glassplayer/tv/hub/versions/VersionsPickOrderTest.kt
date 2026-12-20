package com.glassplayer.tv.hub.versions

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import com.glassplayer.tv.hub.data.ProfileStore
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * Review MAJORs on the pick card's Order button:
 *  1. the Order row stacks under the card (a Box overlapped both at TopStart);
 *  2. UP from the row after an orderable pick, and focusLast(), must reach Order instead of skipping it.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class VersionsPickOrderTest {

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

    private val env = VersionsEnv(VersionDisplayCaps.UNLIMITED, LabelLang.of("en"))
    private val scope = CoroutineScope(SupervisorJob() + CoroutineExceptionHandler { _, _ -> })

    @After
    fun tearDown() = scope.cancel()

    private fun item(id: String, availability: Availability) = VersionItem(
        id = id, resolution = ResolutionTier.FHD, source = SourceType.REMUX, hdr = HdrType.SDR,
        audio = AudioClass.SURROUND, sizeBytes = 8 * VersionItem.GB, availability = availability,
        rawFilename = "$id.mkv", combinedScore = 1
    )

    private fun panel(rows: List<VersionsRow>, allowOrder: Boolean) = VersionsPanel(
        items = emptyList(), env = env, style = VersionsStyle.glass(),
        state = VersionsPanelState(null, ProfileStore.DEFAULT_PROFILE_ID, env.caps),
        rows = rows, chips = emptyList(), listState = LazyListState(), scope = scope, hostStartIndex = 0,
        entryKey = null, playingId = null, layoutDirection = LayoutDirection.Ltr, allowOrder = allowOrder,
        onPlay = {}, onOrder = {}
    )

    private fun press(panel: VersionsPanel, key: String, code: Int): Boolean =
        panel.onRowKey(KeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, code)), key)

    // 1. layout

    @Test
    fun order_row_sits_below_the_pick_card_not_over_it() {
        VersionFilterStore(RuntimeEnvironment.getApplication())
            .saveMode(ProfileStore.DEFAULT_PROFILE_ID, VersionsViewMode.SIMPLE)
        rule.setContent {
            val list = rememberLazyListState()
            val panel = rememberVersionsPanel(
                items = remember { listOf(item("v0", Availability.NEEDS_DOWNLOAD)) }, env = env,
                style = VersionsStyle.glass(), listState = list, allowOrder = true, onPlay = {}
            )
            LazyColumn(state = list) { versionsPanelItems(panel) }
        }
        rule.waitForIdle()
        val card = rule.onNodeWithTag("reach:app:version_pick_BEST_PICTURE", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val order = rule.onNodeWithTag("reach:app:version_order", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue("Order $order overlaps the card $card", order.top >= card.bottom - 1f)
    }

    // 2. focus reachability

    private val orderablePick = VersionsRow.Pick(PickKind.BEST_PICTURE, item("v0", Availability.NEEDS_DOWNLOAD))
    private val readyPick = VersionsRow.Pick(PickKind.BEST_PICTURE, item("v0", Availability.READY))

    @Test
    fun up_from_the_row_after_an_orderable_pick_is_left_to_reach_order() {
        val p = panel(listOf(orderablePick, VersionsRow.SeeAll(3)), allowOrder = true)
        assertFalse(press(p, VersionsRow.KEY_SEE_ALL, AndroidKeyEvent.KEYCODE_DPAD_UP))
        // DOWN from the pick still reaches Order too (unchanged).
        assertFalse(press(p, orderablePick.key, AndroidKeyEvent.KEYCODE_DPAD_DOWN))
    }

    @Test
    fun up_steps_row_to_row_when_there_is_no_order_button() {
        assertTrue(press(panel(listOf(readyPick, VersionsRow.SeeAll(3)), true), VersionsRow.KEY_SEE_ALL, AndroidKeyEvent.KEYCODE_DPAD_UP))
        // The sheet hides Order (allowOrder = false): nothing sits between the rows.
        assertTrue(press(panel(listOf(orderablePick, VersionsRow.SeeAll(3)), false), VersionsRow.KEY_SEE_ALL, AndroidKeyEvent.KEYCODE_DPAD_UP))
    }

    @Test
    fun focusLast_leaves_the_key_to_the_order_button_under_a_last_orderable_pick() {
        assertFalse(panel(listOf(orderablePick), allowOrder = true).focusLast())
        assertTrue(panel(listOf(readyPick), allowOrder = true).focusLast())
        assertTrue(panel(listOf(orderablePick), allowOrder = false).focusLast())
    }

    @Test
    fun orderBetween_is_symmetric_for_up_and_down() {
        val rows = listOf(orderablePick, VersionsRow.SeeAll(3))
        val can = { i: VersionItem -> AvailabilityResolver.canOrder(i) }
        assertTrue(VersionsNav.orderBetween(rows, 0, 1, can))
        assertTrue(VersionsNav.orderBetween(rows, 1, -1, can))
        assertFalse(VersionsNav.orderBetween(rows, 0, -1, can))
        assertEquals(false, VersionsNav.orderBetween(rows, 1, 1, can))
    }
}
