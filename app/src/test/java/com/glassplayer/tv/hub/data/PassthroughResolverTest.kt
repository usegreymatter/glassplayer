package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PassthroughResolverTest {
    private val sink = setOf("ac3", "eac3", "dts", "truehd")
    private val atmosSink = setOf("ac3", "eac3", "eac3-joc")

    private fun r(
        mode: PassthroughMode,
        sinkFormats: Set<String> = sink,
        lateNight: Boolean = false,
        boost: Boolean = false,
        eso: Int = 0
    ) = PassthroughResolver.resolve(mode, sinkFormats, lateNight, boost, eso)

    @Test fun autoBitstreamsOnlyDolbyFormatsWhenNoPcmProcessing() {
        assertEquals(setOf("ac3", "eac3"), r(PassthroughMode.AUTO))
        assertEquals(setOf("ac3", "eac3", "eac3-joc"), r(PassthroughMode.AUTO, atmosSink))
    }

    @Test fun autoFallsBackToPcmWhenLateNightOrDialogueBoost() {
        assertEquals(emptySet<String>(), r(PassthroughMode.AUTO, lateNight = true))
        assertEquals(emptySet<String>(), r(PassthroughMode.AUTO, boost = true))
        assertEquals(emptySet<String>(), r(PassthroughMode.AUTO, lateNight = true, boost = true))
    }

    @Test fun offIsAlwaysPcm() {
        assertEquals(emptySet<String>(), r(PassthroughMode.OFF))
    }

    @Test fun onBitstreamsEverythingSinkReportsIgnoringProcessing() {
        assertEquals(sink, r(PassthroughMode.ON))
        assertEquals(sink, r(PassthroughMode.ON, lateNight = true, boost = true))
    }

    @Test fun encodedSurroundNeverForcesPcmInEveryMode() {
        for (m in PassthroughMode.values()) assertEquals("$m", emptySet<String>(), r(m, eso = 1))
    }

    @Test fun otherEncodedSurroundValuesDoNotBlock() {
        for (eso in listOf(0, 2, 3)) assertEquals(setOf("ac3", "eac3"), r(PassthroughMode.AUTO, eso = eso))
    }

    @Test fun emptySinkIsPcmInEveryMode() {
        for (m in PassthroughMode.values()) assertEquals(emptySet<String>(), r(m, sinkFormats = emptySet()))
    }

    @Test fun dtsOnlySinkGivesPcmInAuto() {
        assertEquals(emptySet<String>(), r(PassthroughMode.AUTO, sinkFormats = setOf("dts", "truehd")))
    }

    @Test fun fullTable() {
        for (m in PassthroughMode.values()) for (ln in listOf(false, true)) for (db in listOf(false, true))
            for (eso in listOf(0, 1, 2)) for (s in listOf(sink, atmosSink, emptySet())) {
                val expected = when {
                    m == PassthroughMode.OFF || eso == 1 -> emptySet()
                    m == PassthroughMode.ON -> s
                    ln || db -> emptySet()
                    else -> s.filter { it in setOf("ac3", "eac3", "eac3-joc") }.toSet()
                }
                assertEquals("$m ln=$ln db=$db eso=$eso s=$s", expected, r(m, s, ln, db, eso))
            }
    }

    @Test fun mpvSpdifMapsAtmosToEac3() {
        assertEquals("ac3,eac3", mpvSpdifList(true, setOf("ac3", "eac3-joc")))
    }

    // --- migration ---
    @Test fun legacyAbsentMigratesToAuto() {
        assertEquals(PassthroughMode.AUTO, PassthroughMode.migrateLegacy(false, false))
    }

    @Test fun legacyExplicitTrueMigratesToOn() {
        assertEquals(PassthroughMode.ON, PassthroughMode.migrateLegacy(true, true))
    }

    @Test fun legacyFalseIsNotProvablyExplicitSoAuto() {
        assertEquals(PassthroughMode.AUTO, PassthroughMode.migrateLegacy(true, false))
    }

    @Test fun parseAndCycle() {
        assertNull(PassthroughMode.parse(null))
        assertNull(PassthroughMode.parse("bogus"))
        assertEquals(PassthroughMode.ON, PassthroughMode.parse("ON"))
        assertEquals(PassthroughMode.ON, PassthroughMode.AUTO.next())
        assertEquals(PassthroughMode.OFF, PassthroughMode.ON.next())
        assertEquals(PassthroughMode.AUTO, PassthroughMode.OFF.next())
    }
}
