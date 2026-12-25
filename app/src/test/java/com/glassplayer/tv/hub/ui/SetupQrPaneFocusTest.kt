package com.glassplayer.tv.hub.ui

import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source guards: the phone pane's controls are always composed, and the QR above them can be scrolled into view. */
class SetupQrPaneFocusTest {
    private fun ui(name: String): String =
        listOf(File("src/main/java/com/glassplayer/tv/hub/ui/$name"), File("app/src/main/java/com/glassplayer/tv/hub/ui/$name"))
            .first { it.isFile }.readText()

    @Test
    fun everyPaneControlIsComposedInAPlainScrollingColumn() {
        val pane = ui("HubSettingsScreen.kt").substringAfter("private fun SetupQrPane").substringBefore("private fun ProfilesPinPane")
        assertTrue(pane.contains("PhonePaneFrame("))
        assertFalse("a lazy item below the fold is not composed, so D-pad cannot find it", pane.contains("item(key"))

        val frame = ui("SettingsPhoneHeader.kt")
        assertFalse(frame.contains("LazyColumn"))
        assertTrue(frame.contains(".verticalScroll("))
        assertTrue(frame.contains(".safeFocusTarget(firstFocus)"))
    }

    @Test
    fun theCodeSitsOnTopAndTheButtonsFollowInOneColumn() {
        val frame = ui("SettingsPhoneHeader.kt")
        val order = listOf("qr(short)", "reach(\"phone_primary\")", "content()").map { frame.indexOf(it) }
        assertTrue(order.toString(), order.first() >= 0 && order == order.sorted())
        assertFalse("no side-by-side layout", frame.contains("Row("))

        val pane = ui("HubSettingsScreen.kt").substringAfter("private fun SetupQrPane").substringBefore("private fun ProfilesPinPane")
        assertFalse(pane.contains("QrInfoLayout("))
        assertTrue(pane.indexOf("reach(\"phone_status\")") in 0 until pane.indexOf("ResetPhoneLinkRow("))
    }

    @Test
    fun qrScrollsIntoViewOnFocusAndAfterReset() {
        val frame = ui("SettingsPhoneHeader.kt")
        val primary = frame.substringAfter(".safeFocusTarget(firstFocus)").substringBefore(".reach(\"phone_primary\")")
        assertTrue(primary.contains(".onFocusChanged"))
        assertTrue(primary.contains("animateScrollTo(0)"))
        assertTrue(frame.contains("LaunchedEffect(qrKey) { scroll.animateScrollTo(0) }"))
        assertTrue(ui("HubSettingsScreen.kt").contains("qrKey = lanUrl"))
    }

    @Test
    fun shortPaneThreshold() {
        assertTrue(QrFit.shortHeight(400f))
        assertTrue(QrFit.shortHeight(420f))
        assertFalse(QrFit.shortHeight(421f))
    }

    @Test
    fun qrBitmapSizeIsBoundedTo256Px() {
        val tv = qrBitmapSizePx(280.dp)
        val phone = qrBitmapSizePx(156.dp)
        assertTrue("TV QR must be capped for TV", tv <= 256)
        assertTrue("Phone QR must be capped for phone", phone <= 256)
        assertEquals(256, tv)
        assertEquals(156, phone)
    }
}
