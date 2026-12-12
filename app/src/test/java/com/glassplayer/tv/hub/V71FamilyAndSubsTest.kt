package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.FamilySkipEngine
import com.glassplayer.tv.hub.data.FamilySkipRange
import com.glassplayer.tv.hub.data.SkipAction
import com.glassplayer.tv.hub.data.SkipCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V71FamilyAndSubsTest {

    @Test
    fun parseEdl_parsesValidSkipMuteWarnLines_andIgnoresMalformedOrInverted() {
        val edl = """
            # Standard MPlayer EDL file
            // Another comment
            ; Semicolon comment

            120.5 145.0 0 # Explicit scene
            30.0  34.25 1 # Strong language
            200.0 210.0 2
            # Invalid / malformed / inverted lines below:
            90.0 90.0 0
            95.0 80.0 0
            -5.0 10.0 0
            10.0 20.0 9
            10.0 20.0
            not_a_number 20.0 0
        """.trimIndent()

        val ranges = FamilySkipEngine.parseEdl(edl)
        assertEquals(3, ranges.size)

        // Sorted by startSec
        assertEquals(30.0, ranges[0].startSec, 0.001)
        assertEquals(34.25, ranges[0].endSec, 0.001)
        assertEquals(SkipAction.MUTE, ranges[0].action)
        assertEquals(SkipCategory.PROFANITY, ranges[0].category)
        assertEquals("Strong language", ranges[0].label)

        assertEquals(120.5, ranges[1].startSec, 0.001)
        assertEquals(145.0, ranges[1].endSec, 0.001)
        assertEquals(SkipAction.SKIP, ranges[1].action)
        assertEquals(SkipCategory.CUSTOM, ranges[1].category)
        assertEquals("Explicit scene", ranges[1].label)

        assertEquals(200.0, ranges[2].startSec, 0.001)
        assertEquals(210.0, ranges[2].endSec, 0.001)
        assertEquals(SkipAction.WARN, ranges[2].action)
        assertEquals(SkipCategory.CUSTOM, ranges[2].category)
        assertEquals("Scene Warning", ranges[2].label)
    }

    @Test
    fun parseSkipJson_parsesArrayAndWrappedSegmentsCleanly() {
        val wrappedJson = """
            {
              "segments": [
                { "start": 300.0, "end": 345.0, "category": "nudity", "action": "skip", "label": "Nudity scene" },
                { "start": 600.0, "end": 640.0, "category": "SEX", "label": "Intimate scene" },
                { "start": 75.5, "end": 82.0, "category": "gore", "action": "warn", "label": "Graphic violence" },
                { "start": 15.0, "end": 18.5, "category": "profanity" },
                { "start": 50.0, "end": 40.0, "category": "nudity" },
                { "start": -1.0, "end": 5.0, "category": "gore" }
              ]
            }
        """.trimIndent()

        val ranges = FamilySkipEngine.parseSkipJson(wrappedJson)
        assertEquals(4, ranges.size)

        // Sorted by startSec
        assertEquals(SkipCategory.PROFANITY, ranges[0].category)
        assertEquals(SkipAction.MUTE, ranges[0].action) // default for PROFANITY
        assertEquals(15.0, ranges[0].startSec, 0.001)
        assertEquals(18.5, ranges[0].endSec, 0.001)

        assertEquals(SkipCategory.GORE, ranges[1].category)
        assertEquals(SkipAction.WARN, ranges[1].action)
        assertEquals("Graphic violence", ranges[1].label)

        assertEquals(SkipCategory.NUDITY, ranges[2].category)
        assertEquals(SkipAction.SKIP, ranges[2].action)
        assertEquals("Nudity scene", ranges[2].label)

        assertEquals(SkipCategory.SEX, ranges[3].category)
        assertEquals(SkipAction.SKIP, ranges[3].action) // default for SEX
        assertEquals("Intimate scene", ranges[3].label)

        // Also supports bare JSON array and safely ignores invalid JSON
        val bareArray = """[{"start": 10, "end": 20, "category": "intro", "action": "skip"}]"""
        val bareRanges = FamilySkipEngine.parseSkipJson(bareArray)
        assertEquals(1, bareRanges.size)
        assertEquals(SkipCategory.INTRO, bareRanges[0].category)

        assertTrue(FamilySkipEngine.parseSkipJson("{not valid json").isEmpty())
    }

    @Test
    fun parseSrtProfanityRanges_detectsProfanityCues_andCensorSubtitleTextMasksCleanly() {
        val srt = """
            1
            00:00:01,000 --> 00:00:03,500
            Welcome to the classic assessment center.

            2
            00:00:10,250 --> 00:00:13,750
            <i>What the fuck was that noise?!</i>

            3
            00:01:02,000 --> 00:01:05,500
            That is total bullshit,
            and we both know it.

            4
            00:01:10,000 --> 00:01:12,000
            Let's grab a coffee and relax.
        """.trimIndent()

        val ranges = FamilySkipEngine.parseSrtProfanityRanges(srt)
        assertEquals(2, ranges.size)

        assertEquals(10.25, ranges[0].startSec, 0.001)
        assertEquals(13.75, ranges[0].endSec, 0.001)
        assertEquals(SkipCategory.PROFANITY, ranges[0].category)
        assertEquals(SkipAction.MUTE, ranges[0].action)
        assertEquals("Profanity", ranges[0].label)

        assertEquals(62.0, ranges[1].startSec, 0.001)
        assertEquals(65.5, ranges[1].endSec, 0.001)
        assertEquals(SkipCategory.PROFANITY, ranges[1].category)
        assertEquals(SkipAction.MUTE, ranges[1].action)

        // Censoring preserves clean dialogue and punctuation
        val cleanDialogue = "The classic assistant assessed the casserole."
        assertEquals(cleanDialogue, FamilySkipEngine.censorSubtitleText(cleanDialogue))

        assertEquals(
            "What the f*** is this s***?!",
            FamilySkipEngine.censorSubtitleText("What the fuck is this shit?!")
        )
        assertEquals(
            "B*******! Stop it.",
            FamilySkipEngine.censorSubtitleText("Bullshit! Stop it.")
        )
    }

    @Test
    fun findActiveRange_respectsEnabledCategoriesAndHalfOpenBoundaries() {
        val ranges = listOf(
            FamilySkipRange(10.0, 20.0, SkipCategory.PROFANITY, SkipAction.MUTE, "Profanity"),
            FamilySkipRange(100.0, 130.0, SkipCategory.NUDITY, SkipAction.SKIP, "Explicit")
        )

        // Before start -> null
        assertNull(FamilySkipEngine.findActiveRange(9.999, ranges, setOf(SkipCategory.PROFANITY)))

        // Exact start -> active
        val atStart = FamilySkipEngine.findActiveRange(10.0, ranges, setOf(SkipCategory.PROFANITY))
        assertEquals(SkipCategory.PROFANITY, atStart?.category)

        // Inside range -> active
        val inside = FamilySkipEngine.findActiveRange(15.5, ranges, setOf(SkipCategory.PROFANITY))
        assertEquals(SkipAction.MUTE, inside?.action)

        // Exact endSec -> null (half-open [startSec, endSec))
        assertNull(FamilySkipEngine.findActiveRange(20.0, ranges, setOf(SkipCategory.PROFANITY)))

        // Category disabled -> null
        assertNull(FamilySkipEngine.findActiveRange(115.0, ranges, setOf(SkipCategory.PROFANITY)))

        // Category enabled -> matches
        val nudityMatch = FamilySkipEngine.findActiveRange(
            115.0,
            ranges,
            setOf(SkipCategory.NUDITY, SkipCategory.SEX)
        )
        assertEquals(SkipCategory.NUDITY, nudityMatch?.category)
        assertEquals(SkipAction.SKIP, nudityMatch?.action)

        // Empty enabled set or NaN position -> null
        assertNull(FamilySkipEngine.findActiveRange(15.0, ranges, emptySet()))
        assertNull(FamilySkipEngine.findActiveRange(Double.NaN, ranges, setOf(SkipCategory.PROFANITY)))
    }
}
