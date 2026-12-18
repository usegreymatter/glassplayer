package com.glassplayer.tv.hub.versions

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VersionFilterStoreAndGateTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val kidsState = VersionFilterState(sizes = setOf(SizeBucket.UNDER_10), sort = VersionSort.SMALLEST)
    private val mainState = VersionFilterState(qualities = setOf(ResolutionTier.UHD_4K), arabicOnly = true)

    @Test
    fun filtersPersistPerProfileAndDoNotLeakBetweenProfiles() {
        val dir: File = tmp.newFolder("files")
        val store = VersionFilterStore(dir)
        store.save("default", mainState)
        store.save("kids-1", kidsState)
        // a fresh instance (process restart) reads the same values back
        val again = VersionFilterStore(dir)
        assertEquals(mainState, again.load("default"))
        assertEquals(kidsState, again.load("kids-1"))
        assertEquals(VersionFilterState.DEFAULT, again.load("someone-else"))
        assertTrue(File(File(File(dir, "profiles"), "kids-1"), VersionFilterStore.FILE_NAME).isFile)
    }

    @Test
    fun savingDefaultsClearsTheFileAndCorruptFilesFallBackToDefaults() {
        val dir: File = tmp.newFolder("files2")
        val store = VersionFilterStore(dir)
        store.save("default", mainState)
        store.save("default", VersionFilterState.DEFAULT)
        assertFalse(File(dir, VersionFilterStore.FILE_NAME).exists())
        File(dir, VersionFilterStore.FILE_NAME).writeText("\u0000\u0001 not a filter ;;== ")
        assertEquals(VersionFilterState.DEFAULT, store.load("default"))
    }

    @Test
    fun hostileProfileIdsStayInsideTheStorageFolder() {
        val dir: File = tmp.newFolder("files3")
        val store = VersionFilterStore(dir)
        store.save("../../etc/evil", mainState)
        val inside = dir.walkTopDown().filter { it.isFile }.toList()
        assertEquals(1, inside.size)
        assertTrue(inside.single().canonicalPath.startsWith(dir.canonicalPath))
        assertEquals(mainState, store.load("../../etc/evil"))
    }

    // ---- screensaver wake gate ----

    @Test
    fun firstKeyThatWakesTheScreensaverIsSwallowedAndTheSecondPasses() {
        val gate = ScreensaverWakeGate()
        assertEquals(Consumed.YES, gate.onKey(screensaverShowing = true))
        // second key, overlay not yet recomposed away: must pass, not be eaten again
        assertEquals(Consumed.NO, gate.onKey(screensaverShowing = true))
        assertEquals(Consumed.NO, gate.onKey(screensaverShowing = false))
    }

    @Test
    fun keysWithNoScreensaverAlwaysPass() {
        val gate = ScreensaverWakeGate()
        repeat(5) { assertEquals(Consumed.NO, gate.onKey(false)) }
    }

    @Test
    fun aNewScreensaverSessionSwallowsItsWakeKeyAgain() {
        val gate = ScreensaverWakeGate()
        assertEquals(Consumed.YES, gate.onKey(true))
        assertEquals(Consumed.NO, gate.onKey(false)) // user is back in the UI
        assertEquals(Consumed.YES, gate.onKey(true)) // screensaver came up again
        assertEquals(Consumed.NO, gate.onKey(false))
    }
}
