package com.glassplayer.tv.hub.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * tv4 r6: content text keeps [TextDirection.Content] for bidi ordering, but its alignment is pinned to the layout start
 * edge. `TextAlign.Start` resolves against the resolved text direction, so an English line (LTR under Content) would
 * otherwise sit at the left even in the Arabic (RTL) layout, away from the poster.
 */
class ContentTextAlignmentTest {
    @Test
    fun unspecifiedAlignIsRightUnderRtl() {
        assertEquals(TextAlign.Right, contentTextStyle(TextStyle(), LayoutDirection.Rtl).textAlign)
    }

    @Test
    fun unspecifiedAlignIsLeftUnderLtr() {
        assertEquals(TextAlign.Left, contentTextStyle(TextStyle(), LayoutDirection.Ltr).textAlign)
    }

    @Test
    fun defaultLayoutDirectionIsLtr() {
        assertEquals(TextAlign.Left, contentTextStyle(TextStyle()).textAlign)
    }

    @Test
    fun explicitStartBehavesLikeUnspecified() {
        val base = TextStyle(textAlign = TextAlign.Start)
        assertEquals(TextAlign.Right, contentTextStyle(base, LayoutDirection.Rtl).textAlign)
        assertEquals(TextAlign.Left, contentTextStyle(base, LayoutDirection.Ltr).textAlign)
    }

    @Test
    fun centerStaysCenterInBothDirections() {
        val base = TextStyle(textAlign = TextAlign.Center)
        assertEquals(TextAlign.Center, contentTextStyle(base, LayoutDirection.Rtl).textAlign)
        assertEquals(TextAlign.Center, contentTextStyle(base, LayoutDirection.Ltr).textAlign)
    }

    @Test
    fun otherExplicitAlignmentsAreKept() {
        for (align in listOf(TextAlign.End, TextAlign.Left, TextAlign.Right, TextAlign.Justify)) {
            assertEquals(align, contentTextStyle(TextStyle(textAlign = align), LayoutDirection.Rtl).textAlign)
            assertEquals(align, contentTextStyle(TextStyle(textAlign = align), LayoutDirection.Ltr).textAlign)
        }
    }

    @Test
    fun textDirectionIsContentInEveryCase() {
        for (dir in LayoutDirection.values()) {
            for (align in listOf(TextAlign.Unspecified, TextAlign.Start, TextAlign.Center, TextAlign.End)) {
                val style = contentTextStyle(TextStyle(textAlign = align, textDirection = TextDirection.Ltr), dir)
                assertEquals(TextDirection.Content, style.textDirection)
            }
        }
    }

    @Test
    fun otherAttributesAreKept() {
        val base = TextStyle(color = Color.Red, fontSize = 15.sp, lineHeight = 22.sp)
        val style = contentTextStyle(base, LayoutDirection.Rtl)
        assertEquals(base.color, style.color)
        assertEquals(base.fontSize, style.fontSize)
        assertEquals(base.lineHeight, style.lineHeight)
    }

    @Test
    fun textDirectionContentLivesOnlyInTheSharedHelper() {
        val root = listOf(File("src/main"), File("app/src/main")).firstOrNull { it.isDirectory }
            ?: error("Could not locate src/main")
        val offenders = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.readText().contains("TextDirection.Content") }
            .map { it.name }
            .toList()
        assertEquals(listOf("HubDesignTokens.kt"), offenders)
        assertTrue(offenders.isNotEmpty())
    }
}
