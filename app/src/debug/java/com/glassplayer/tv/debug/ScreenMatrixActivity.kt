package com.glassplayer.tv.debug

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import com.glassplayer.tv.MinimalGlassOverlay
import com.glassplayer.tv.hub.focus.SafeFocus
import com.glassplayer.tv.hub.focus.SafeFocusTarget
import com.glassplayer.tv.hub.focus.safeFocusTarget
import kotlinx.coroutines.delay
import com.glassplayer.tv.PlaybackPosition
import com.glassplayer.tv.PlayerUiState
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.ProfileStore
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.ui.AmbientScreensaverOverlay
import com.glassplayer.tv.hub.ui.HubDetailScreen
import com.glassplayer.tv.hub.ui.HubDetailUiState
import com.glassplayer.tv.hub.ui.HubHomeScreen
import com.glassplayer.tv.hub.ui.HubHomeUiState
import com.glassplayer.tv.hub.ui.HubProfileScreen
import com.glassplayer.tv.hub.ui.HubSettingsScreen
import com.glassplayer.tv.hub.ui.HubSettingsUiState
import com.glassplayer.tv.hub.ui.OrderMagnetQrModal
import com.glassplayer.tv.hub.ui.ScreenFit
import com.glassplayer.tv.hub.ui.SettingsCategory
import com.glassplayer.tv.hub.versions.VersionFilterStore
import com.glassplayer.tv.hub.versions.VersionsViewMode

/**
 * DEBUG ONLY (src/debug): one screen at a time over fixture data, no network and no keys.
 * `adb shell am start -n <applicationId>/com.glassplayer.tv.debug.ScreenMatrixActivity --es screen <name>`
 * with name = home|detail|versions_simple|versions_full|player|settings|profiles|kids|qr|qr_modal|screensaver.
 */
class ScreenMatrixActivity : ComponentActivity() {
    private var savedMode: VersionsViewMode? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val screen = intent.getStringExtra("screen") ?: "home"
        if (screen.startsWith("versions_")) {
            // The panel reads its Simple/Full choice from disk; restored in onDestroy.
            val store = VersionFilterStore(this)
            savedMode = store.loadMode(ProfileStore.DEFAULT_PROFILE_ID)
            val wanted = if (screen == "versions_full") VersionsViewMode.FULL else VersionsViewMode.SIMPLE
            store.saveMode(ProfileStore.DEFAULT_PROFILE_ID, wanted)
        }
        setContent {
            ScreenFit(screen) {
                FocusRing(screen) { Screen(screen) }
            }
        }
    }

    /**
     * A screen's own initial focus request can fire before its target is placed (fixture data, no loading phase),
     * leaving no ring for a D-pad walk. If nothing holds focus shortly after launch, focus the first focusable.
     */
    @Composable
    private fun FocusRing(screen: String, content: @Composable () -> Unit) {
        val target = remember { SafeFocusTarget() }
        var hasFocus by remember { mutableStateOf(false) }
        LaunchedEffect(screen) {
            if (screen == "player" || screen == "screensaver") return@LaunchedEffect
            delay(600)
            if (!hasFocus) SafeFocus.requestWhenAttached(target)
        }
        Box(
            Modifier.fillMaxSize().background(Color(0xFF0D1119))
                .onFocusChanged { hasFocus = it.hasFocus }.safeFocusTarget(target).focusGroup()
        ) { content() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recreate()
    }

    override fun onDestroy() {
        savedMode?.let { VersionFilterStore(this).saveMode(ProfileStore.DEFAULT_PROFILE_ID, it) }
        super.onDestroy()
    }

    @Composable
    private fun Screen(name: String) {
        when (name) {
            "home" -> Home(UserProfile(id = "adult", name = "Sam"), movies)
            "kids" -> Home(UserProfile(id = "kid", name = "Kid", isKids = true), emptyList())
            "detail" -> Detail(showVersions = false)
            "versions_simple", "versions_full" -> Detail(showVersions = true)
            "player" -> Player()
            "settings" -> Settings()
            "profiles" -> Profiles()
            "qr" -> Settings(SettingsCategory.SETUP_QR)
            "qr_modal" -> OrderMagnetQrModal(lanServerUrl = LAN, lanServerError = null, titleHint = LONG_TITLE, onDismiss = { finish() })
            "screensaver" -> AmbientScreensaverOverlay(items = movies, onOpenItem = {}, onDismiss = { finish() })
            else -> Home(UserProfile(id = "adult", name = "Sam"), movies)
        }
    }

    @Composable
    private fun Home(profile: UserProfile, items: List<MediaItemMeta>) {
        HubHomeScreen(
            state = HubHomeUiState(trendingMovies = items, trendingShows = items),
            watchlist = emptyList(),
            activeProfile = profile,
            onNavigateSearch = {},
            onNavigateSettings = {},
            onHeroDebouncedFocus = {},
            onSelectProvider = {},
            onSelectProviderMediaType = {},
            onOpenProviderGrid = {},
            onSmartPlay = {},
            onOpenDetails = {},
            onResumeWatching = {},
            onDismissContinueWatching = {},
            onRefresh = {}
        )
    }

    @Composable
    private fun Detail(showVersions: Boolean) {
        val ranked = remember { StreamRanker.rank(streams()) }
        HubDetailScreen(
            state = HubDetailUiState(meta = movies.first(), rankedStreams = ranked),
            lanServerUrl = LAN,
            lanServerError = null,
            focusSourcesOnOpen = showVersions,
            onBack = { finish() },
            onSmartPlay = { _, _, _, _ -> },
            onCancelSmartPlay = {},
            onPlayStream = { _, _, _, _, _ -> },
            onOrderUncachedStream = {},
            onToggleWatchlist = {},
            onRequestRecap = { _, _, _, _, _ -> },
            onDismissRecap = {},
            onEnsureLanServer = {},
            onSelectSeason = {},
            onSelectEpisode = { _, _ -> },
            onOpenSimilar = {}
        )
    }

    @Composable
    private fun Player() {
        val position = remember { mutableStateOf(PlaybackPosition(positionSec = 1234.0)) }
        MinimalGlassOverlay(
            state = PlayerUiState(title = LONG_TITLE, durationSec = 7200.0, isBuffering = false),
            position = position,
            onSetPaused = {},
            onTogglePlayPause = {},
            onSeekRelative = {},
            onSeekAbsolute = {},
            onSelectAudio = {},
            onSelectSubtitle = {},
            onCycleSetting = {},
            onToggleLanguage = {},
            onAdjustSubDelay = {},
            onExit = { finish() }
        )
    }

    @Composable
    private fun Settings(category: SettingsCategory? = null) {
        HubSettingsScreen(
            initialCategory = category,
            state = HubSettingsUiState(lanServerUrl = LAN),
            onBack = { finish() },
            onStartLanServer = {},
            onStopLanServer = {},
            onStartRdAuth = {},
            onDisconnectRd = {},
            onStartTraktAuth = {},
            onDisconnectTrakt = {},
            onSelectRegion = {},
            onSelectSubtitleLang = {},
            onSelectDolbyVision = {}
        )
    }

    @Composable
    private fun Profiles() {
        val adult = UserProfile(id = "adult", name = "Sam")
        HubProfileScreen(
            profiles = listOf(adult, UserProfile(id = "kid", name = "Kid", isKids = true)),
            activeProfile = adult,
            onSelectProfile = { _, _ -> true },
            onCreateProfile = { _, _, _ -> },
            onClose = { finish() }
        )
    }

    private companion object {
        const val LAN = "http://example.invalid:8765"
        const val LONG_TITLE = "A Deliberately Very Long Sample Film Title That Must Ellipsize On Every Screen Size"

        val movies = (1..12).map {
            MediaItemMeta(
                tmdbId = it, mediaType = "movie", title = if (it == 1) LONG_TITLE else "Sample Film $it",
                year = 2024, overview = "Fixture overview.", rating = 7.5, runtimeMin = 128,
                backdropPath = "https://example.invalid/backdrop$it.jpg"
            )
        }

        fun streams(): List<ScraperStream> = (1..12).map {
            val res = if (it % 3 == 0) "1080p" else "2160p"
            ScraperStream(
                infoHash = "matrix$it", title = "Sample.Film.$res.WEB-DL-FX$it", resolution = res,
                hdrTag = if (it % 2 == 0) "HDR10" else null, sizeBytes = (4L + it) * 1024 * 1024 * 1024,
                directUrl = "https://example.invalid/$it.mkv"
            )
        }
    }
}
