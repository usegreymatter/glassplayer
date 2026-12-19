package com.glassplayer.phone

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import com.glassplayer.phone.auth.SignInState
import com.glassplayer.phone.data.ContinueItem
import com.glassplayer.phone.ui.DetailModel
import com.glassplayer.phone.ui.DetailScreen
import com.glassplayer.phone.ui.HomeScreen
import com.glassplayer.phone.ui.PhoneScaffold
import com.glassplayer.phone.ui.PhoneTheme
import com.glassplayer.phone.ui.SearchScreen
import com.glassplayer.phone.ui.SetupNeededScreen
import com.glassplayer.phone.ui.SignInScreen
import com.glassplayer.phone.ui.Tab
import com.glassplayer.phone.ui.UiState
import com.glassplayer.phone.ui.WatchlistScreen
import com.glassplayer.tv.hub.data.MediaItemMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Draws every screen with made-up data, checks that no text is cut off, and saves a PNG. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class ScreenshotCases(private val language: String) {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    // No poster paths, so posters draw as solid boxes and nothing touches the network.
    private val films = listOf("Dusk Road", "Salt Coast", "Paper Bay", "North Wind").mapIndexed { i, title ->
        MediaItemMeta(tmdbId = i + 1, mediaType = if (i % 2 == 0) "movie" else "tv", title = title, year = 2023 + i)
    }

    @Test
    fun signIn() = shoot("signin") {
        SignInScreen(SignInState.AwaitingUser("5F4A9C2D", "https://auth.trakt.tv/activate"), {}, {})
    }

    @Test
    fun setupNeeded() = shoot("setup-needed") { SetupNeededScreen() }

    @Test
    fun home() = shoot("home", tabs = true) {
        val items = films.map {
            if (it.mediaType == "tv") ContinueItem(it, 72f, season = 1, episode = 6) else ContinueItem(it, 40f)
        }
        PhoneScaffold(Tab.HOME, {}) { HomeScreen(UiState.Ready(items), false, {}, {}, {}) }
    }

    @Test
    fun watchlist() = shoot("watchlist", tabs = true) {
        PhoneScaffold(Tab.WATCHLIST, {}) { WatchlistScreen(UiState.Ready(films), false, {}, {}, {}) }
    }

    @Test
    fun search() = shoot("search", tabs = true) {
        PhoneScaffold(Tab.SEARCH, {}) { SearchScreen("a", UiState.Ready(films), false, {}, {}, {}) }
    }

    @Test
    fun detail() = shoot("detail") {
        val media = films[1].copy(overview = "A quiet harbour town waits for a boat that is a year late.")
        DetailScreen(UiState.Ready(DetailModel(media, inWatchlist = false)), {}, {}, {}, {})
    }

    private fun shoot(name: String, tabs: Boolean = false, content: @Composable () -> Unit) {
        rule.setContent { PhoneTheme(content) }
        rule.waitForIdle()

        val direction = rule.activity.resources.configuration.layoutDirection
        assertEquals(if (language == "ar") View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR, direction)
        save("${name}_$language")
        assertNoClippedText()
        if (tabs) assertTabsVisible()
    }

    private fun assertInsideRoot(node: SemanticsNode, what: String) {
        val root = rule.onRoot().fetchSemanticsNode().size
        // Position and size are unclipped, unlike boundsInRoot.
        val at = node.positionInRoot
        assertTrue(
            "$what is outside the screen at $at, size ${node.size}",
            at.x >= -1 && at.y >= -1 && at.x + node.size.width <= root.width + 1 && at.y + node.size.height <= root.height + 1
        )
    }

    private fun assertNoClippedText() {
        val texts = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
            .fetchSemanticsNodes()
        assertTrue("no text on screen", texts.isNotEmpty())
        texts.forEach { node ->
            val results = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
            val layout = results.first()
            val text = layout.layoutInput.text.text
            assertInsideRoot(node, "\"$text\"")
            // Measured line by line: didOverflowWidth compares against the maximum width offered,
            // so it can report true for a short Text that simply wraps its content.
            assertFalse("\"$text\" has too many lines", layout.multiParagraph.didExceedMaxLines)
            assertTrue("\"$text\" is cut off at the bottom", layout.multiParagraph.height <= layout.size.height + 1)
            repeat(layout.lineCount) { line ->
                assertFalse("\"$text\" is shortened", layout.isLineEllipsized(line))
                val width = layout.getLineRight(line) - layout.getLineLeft(line)
                assertTrue("\"$text\" is too wide", width <= layout.size.width + 1)
            }
        }
    }

    private fun assertTabsVisible() {
        Tab.entries.forEach {
            val tab = rule.onNodeWithTag("tab_${it.name}")
            tab.assertIsDisplayed()
            assertInsideRoot(tab.fetchSemanticsNode(), "the ${it.name} tab")
        }
    }

    private fun save(name: String) {
        val folder = File(System.getProperty("gp.png.dir") ?: "build/outputs/phone-png").apply { mkdirs() }
        rule.runOnUiThread {
            // Drawn straight from the view: captureToImage waits for a frame Robolectric may never send.
            val view = rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}

@Config(sdk = [34], qualifiers = "en-w360dp-h800dp-xxhdpi", application = Application::class)
class EnglishScreenshotTest : ScreenshotCases("en")

@Config(sdk = [34], qualifiers = "ar-w360dp-h800dp-xxhdpi", application = Application::class)
class ArabicScreenshotTest : ScreenshotCases("ar")
