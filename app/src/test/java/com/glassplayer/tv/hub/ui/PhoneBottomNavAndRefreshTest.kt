package com.glassplayer.tv.hub.ui

import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.glassplayer.tv.ComposeHostActivityRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PhoneBottomNavAndRefreshTest {
    @get:Rule(order = 0)
    val hostActivity = ComposeHostActivityRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private val compactWidths = listOf(360, 412, 599)
    private val wideWidths = listOf(600, 960, 1920)

    @Test
    fun shouldShowPhoneBottomNav_isTrueOnlyOnCompactNonTvPhones() {
        compactWidths.forEach { width ->
            assertTrue("compact phone width=$width", shouldShowPhoneBottomNav(width, isTv = false))
            assertFalse("TV width=$width", shouldShowPhoneBottomNav(width, isTv = true))
        }
        wideWidths.forEach { width ->
            assertFalse("tablet/TV width=$width", shouldShowPhoneBottomNav(width, isTv = false))
            assertFalse("TV width=$width", shouldShowPhoneBottomNav(width, isTv = true))
        }
    }

    @Test
    fun shouldEnablePullToRefresh_isTrueOnlyOnCompactNonTvPhones() {
        compactWidths.forEach { width ->
            assertTrue("compact phone width=$width", shouldEnablePullToRefresh(width, isTv = false))
            assertFalse("TV width=$width", shouldEnablePullToRefresh(width, isTv = true))
        }
        wideWidths.forEach { width ->
            assertFalse("tablet/TV width=$width", shouldEnablePullToRefresh(width, isTv = false))
            assertFalse("TV width=$width", shouldEnablePullToRefresh(width, isTv = true))
        }
    }

    @Test
    fun phoneNavTabs_preservesBottomBarOrder() {
        assertEquals(
            listOf(PhoneNavTab.HOME, PhoneNavTab.SEARCH, PhoneNavTab.LIBRARY, PhoneNavTab.SETTINGS),
            phoneNavTabs()
        )
    }

    @Test
    fun resolveEffectiveHomeLayout_remainsBackwardsCompatible() {
        assertEquals(HubHomeLayout.TOP_BAR, resolveEffectiveHomeLayout(HubHomeLayout.SPATIAL_STAGE, 360))
        assertEquals(HubHomeLayout.TOP_BAR, resolveEffectiveHomeLayout(HubHomeLayout.LEFT_RAIL, 412))
        assertEquals(HubHomeLayout.TOP_BAR, resolveEffectiveHomeLayout(HubHomeLayout.TOP_BAR, 599))
        assertEquals(HubHomeLayout.SPATIAL_STAGE, resolveEffectiveHomeLayout(HubHomeLayout.SPATIAL_STAGE, 600))
        assertEquals(HubHomeLayout.LEFT_RAIL, resolveEffectiveHomeLayout(HubHomeLayout.LEFT_RAIL, 960))
        assertEquals(HubHomeLayout.TOP_BAR, resolveEffectiveHomeLayout(HubHomeLayout.TOP_BAR, 1920))
    }

    @Test
    fun layoutMetrics_defaultsFollowCompactPhoneFlag() {
        val compact = HubLayoutMetrics(isCompactPhone = true, horizontalPadding = 16.dp, gridGap = 12.dp)
        assertTrue(compact.showBottomNav)
        assertTrue(compact.enablePullToRefresh)

        val tvCompact = HubLayoutMetrics(
            isCompactPhone = true,
            horizontalPadding = 16.dp,
            gridGap = 12.dp,
            showBottomNav = false,
            enablePullToRefresh = false
        )
        assertFalse(tvCompact.showBottomNav)
        assertFalse(tvCompact.enablePullToRefresh)

        val wide = HubLayoutMetrics(isCompactPhone = false, horizontalPadding = 44.dp, gridGap = 18.dp)
        assertFalse(wide.showBottomNav)
        assertFalse(wide.enablePullToRefresh)
    }

    @Test
    fun phoneBottomNavBar_rendersTabsAndDispatchesSelection() {
        val selectedTabs = mutableListOf<PhoneNavTab>()
        compose.setContent {
            PhonePullRefreshContainer(
                enabled = true,
                isRefreshing = false,
                onRefresh = {}
            ) {
                Text("Phone Content")
                PhoneBottomNavBar(
                    selected = PhoneNavTab.HOME,
                    palette = hubThemePalette(HubThemeMode.PURE_OLED),
                    onSelect = { selectedTabs += it }
                )
            }
        }

        compose.onNodeWithText("Phone Content").assertIsDisplayed()
        compose.onNodeWithText("Home").assertIsDisplayed()
        compose.onNodeWithText("Search").assertIsDisplayed().performClick()
        compose.onNodeWithText("Library").assertIsDisplayed().performClick()
        compose.onNodeWithText("Settings").assertIsDisplayed().performClick()

        assertEquals(
            listOf(PhoneNavTab.SEARCH, PhoneNavTab.LIBRARY, PhoneNavTab.SETTINGS),
            selectedTabs
        )
    }
}
