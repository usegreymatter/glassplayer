package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.sp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** tv4 polish r4: the search field must not trap the D-pad in the IME; content text gets its own paragraph direction. */
@OptIn(ExperimentalFoundationApi::class)
class SearchKeyboardAndContentTextTest {
    private fun source(relative: String): String =
        listOf(File("src/main/java/com/glassplayer/tv/$relative"), File("app/src/main/java/com/glassplayer/tv/$relative"))
            .firstOrNull { it.exists() }?.readText() ?: error("Could not locate $relative")

    // ---- Search keyboard trap ----

    @Test
    fun searchFieldKeepsTheSearchImeAction() {
        assertEquals(ImeAction.Search, searchFieldKeyboardOptions().imeAction)
    }

    @Test
    fun searchFieldDoesNotOpenTheKeyboardJustByTakingFocus() {
        // Focus by D-pad Up/Down must never pop the IME (it traps the arrows); only OK/Enter opens it.
        assertEquals(false, searchFieldKeyboardOptions().showKeyboardOnFocus)
    }

    @Test
    fun searchFieldStillOpensTheKeyboardOnOkAndEnter() {
        val header = source("hub/ui/SearchHeader.kt")
        assertTrue(header.contains("keyboardOptions = searchFieldKeyboardOptions(editing)"))
        val okBranch = header.substringAfter("Key.DirectionCenter ->").substringBefore("Key.Enter")
        assertTrue(okBranch.contains("startEditing()"))
        val enterBranch = header.substringAfter("Key.Enter, Key.NumPadEnter ->").substringBefore("endward ->")
        assertTrue(enterBranch.contains("startEditing()"))
        val clearClick = header.substringAfter(".clickable {").substringBefore(".padding(horizontal = 10.dp)")
        assertTrue(clearClick.contains("onClear()"))
        assertTrue(clearClick.contains("startEditing()"))
    }

    @Test
    fun keyboardOptionsFollowEditingAndPlainFocusNeverShowsIt() {
        assertEquals(false, searchFieldKeyboardOptions().showKeyboardOnFocus)
        assertEquals(false, searchFieldKeyboardOptions(editing = false).showKeyboardOnFocus)
        assertEquals(true, searchFieldKeyboardOptions(editing = true).showKeyboardOnFocus)
        assertEquals(ImeAction.Search, searchFieldKeyboardOptions(editing = true).imeAction)
    }

    @Test
    fun fieldIsReadOnlyUntilEditingSoFocusAloneStartsNoInputSession() {
        // The IME must be owned by the field's own input session (BACK is consumed by it). Raising it through the insets
        // controller or InputMethodManager binds it to no editor, so BACK falls through to the activity.
        val header = source("hub/ui/SearchHeader.kt")
        assertTrue(header.contains("var editing by remember { mutableStateOf(false) }"))
        assertTrue(header.contains("readOnly = !editing"))
        assertTrue(header.contains("keyboardOptions = searchFieldKeyboardOptions(editing)"))
        assertTrue(!header.contains("getWindowInsetsController"))
        assertTrue(!header.contains("InputMethodManager"))
        assertTrue(!header.contains("showIme"))
    }

    @Test
    fun editingEndsOnFocusLossAndOnlyAfterTheImeHasShownAndHidden() {
        val header = source("hub/ui/SearchHeader.kt")
        val focusChanged = header.substringAfter(".onFocusChanged {").substringBefore(".reach(\"search_field\")")
        assertTrue(focusChanged.contains("if (!it.isFocused) editing = false"))
        val effect = header.substringAfter("LaunchedEffect(editing) {").substringBefore("val rtl")
        val shown = effect.indexOf("snapshotFlow { imeVisible }.first { it }")
        val hidden = effect.indexOf("snapshotFlow { imeVisible }.first { !it }")
        val reset = effect.indexOf("editing = false")
        assertTrue(shown in 0 until hidden)
        assertTrue(hidden in 0 until reset)
    }

    // ---- Bidi on content text ----

    @Test
    fun contentTextFollowsItsOwnFirstStrongCharacterNotTheLayout() {
        val style = contentTextStyle(TextStyle(fontSize = 14.sp))
        assertEquals(TextDirection.Content, style.textDirection)
    }

    @Test
    fun contentTextOverridesAnExplicitLayoutDirectionOnTheBase() {
        val style = contentTextStyle(TextStyle(textDirection = TextDirection.Ltr))
        assertEquals(TextDirection.Content, style.textDirection)
    }

    @Test
    fun contentTextKeepsEveryOtherAttributeOfTheBase() {
        val base = TextStyle(color = Color.Red, fontSize = 15.sp, fontWeight = FontWeight.Medium, lineHeight = 22.sp)
        val style = contentTextStyle(base)
        assertEquals(base.color, style.color)
        assertEquals(base.fontSize, style.fontSize)
        assertEquals(base.fontWeight, style.fontWeight)
        assertEquals(base.lineHeight, style.lineHeight)
    }
}
