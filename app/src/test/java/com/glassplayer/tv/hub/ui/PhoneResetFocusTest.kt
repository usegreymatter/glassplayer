package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneResetFocusTest {
    private fun ui(name: String): String =
        listOf(File("src/main/java/com/glassplayer/tv/hub/ui/$name"), File("app/src/main/java/com/glassplayer/tv/hub/ui/$name"))
            .first { it.isFile }.readText()

    @Test
    fun afterResetFocusTargetsThePrimaryButtonAndScrollsToTheNewQr() {
        val plan = phoneResetPlan()
        assertEquals("phone_primary", plan.focusTag)
        assertNotEquals("phone_reset_link", plan.focusTag)
        assertTrue(plan.scrollToTop)
    }

    @Test
    fun applyingThePlanFocusesThenScrolls() {
        val calls = mutableListOf<String>()
        applyPhoneResetPlan(focus = { calls += "focus:$it" }, scrollToTop = { calls += "scrollToTop" })
        assertEquals(listOf("focus:phone_primary", "scrollToTop"), calls)
    }

    @Test
    fun theResetButtonLeavesItselfBeforeResetting() {
        val row = ui("SettingsPhoneLink.kt")
        assertTrue(row.indexOf("leaveResetButton()") in 0 until row.indexOf("onReset()\n"))
        assertTrue(ui("SettingsPhoneHeader.kt").contains("LocalAfterPhoneReset provides afterReset"))
    }
}
