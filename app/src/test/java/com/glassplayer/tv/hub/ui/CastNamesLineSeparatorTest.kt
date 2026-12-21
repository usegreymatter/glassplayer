package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.CastMember
import com.glassplayer.tv.hub.versions.LabelLang
import com.glassplayer.tv.hub.versions.listSeparator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** tv4 r6: the cast names line joins through the language's list separator (no middle dot in Arabic). */
class CastNamesLineSeparatorTest {
    private val cast = listOf(CastMember(1, "Ada"), CastMember(2, "Bo"), CastMember(3, "Cy"))

    @Test
    fun arabicJoinUsesTheArabicSeparatorAndNoMiddleDot() {
        val line = castNamesLine(cast, lang = LabelLang.AR)
        assertFalse(line.contains('\u00B7'))
        assertTrue(line.contains(listSeparator(LabelLang.AR)))
        assertEquals("Ada \u060C Bo \u060C Cy", line)
    }

    @Test
    fun englishStillUsesTheMiddleDot() {
        assertEquals("Ada \u00B7 Bo \u00B7 Cy", castNamesLine(cast, lang = LabelLang.EN))
        assertEquals("Ada \u00B7 Bo \u00B7 Cy", castNamesLine(cast))
    }
}
