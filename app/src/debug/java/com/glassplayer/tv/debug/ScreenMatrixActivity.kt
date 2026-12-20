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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.ExperimentalComposeUiApi
import com.glassplayer.tv.hub.ui.LocalReachScreen
import com.glassplayer.tv.MinimalGlassOverlay
import com.glassplayer.tv.hub.focus.SafeFocus
import com.glassplayer.tv.hub.focus.SafeFocusTarget
import com.glassplayer.tv.hub.focus.safeFocusTarget
import kotlinx.coroutines.delay
import com.glassplayer.tv.PlaybackPosition
import com.glassplayer.tv.PlayerUiState
import com.glassplayer.tv.hub.browse.BrowseCatalog
import com.glassplayer.tv.hub.ui.BrowseScreen
import com.glassplayer.tv.hub.data.CastMember
import com.glassplayer.tv.hub.data.CollectionInfo
import com.glassplayer.tv.hub.data.MediaDetailsResult
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.ProfileStore
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.ui.AmbientScreensaverOverlay
import com.glassplayer.tv.hub.ui.FirstRunConnectedScreen
import com.glassplayer.tv.hub.ui.FirstRunScanScreen
import com.glassplayer.tv.hub.ui.HubDetailScreen
import com.glassplayer.tv.hub.ui.HubDetailUiState
import com.glassplayer.tv.hub.ui.HubHomeScreen
import com.glassplayer.tv.hub.ui.HubHomeUiState
import com.glassplayer.tv.hub.ui.HubLibraryScreen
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
 * with name = home|detail|versions_simple|versions_full|player|settings|profiles|kids|qr|qr_modal|screensaver|first_run|first_run_connected|search|browse.
 * `search` also takes `--es state …`, see [SearchFixtureScreen].
 * `--es variant full` on detail adds similar, cast and collection; `--es variant library` on home shows the library.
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
                CompositionLocalProvider(LocalReachScreen provides screen) {
                    FocusRing(screen) { Screen(screen) }
                }
            }
        }
    }

    /**
     * A screen's own initial focus request can fire before its target is placed (fixture data, no loading phase),
     * leaving no ring for a D-pad walk. If nothing holds focus shortly after launch, focus the first focusable.
     */
    @OptIn(ExperimentalComposeUiApi::class)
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
                // Test tags become uiautomator resource-ids ("reach:<screen>:<name>"), debug builds only.
                .semantics { testTagsAsResourceId = true }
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
            "home" -> if (intent.getStringExtra("variant") == "library") HubLibraryScreen(
                watchlist = movies.take(8),
                continueWatching = movies.drop(8).take(4),
                onOpenItem = {},
                onPlayItem = {},
                onToggleWatchlist = {},
                onRemoveContinueWatching = {},
                onMarkWatched = {},
                onBack = { finish() }
            ) else Home(UserProfile(id = "adult", name = "Sam"), movies)
            "kids" -> Home(UserProfile(id = "kid", name = "Kid", isKids = true), emptyList())
            "detail" -> Detail(showVersions = false, full = intent.getStringExtra("variant") == "full")
            "versions_simple", "versions_full" -> Detail(showVersions = true)
            "player" -> Player()
            "settings" -> Settings()
            "profiles" -> Profiles()
            "qr" -> Settings(SettingsCategory.SETUP_QR)
            "qr_modal" -> OrderMagnetQrModal(lanServerUrl = LAN, lanServerError = null, titleHint = LONG_TITLE, onDismiss = { finish() })
            "screensaver" -> AmbientScreensaverOverlay(items = movies, onOpenItem = {}, onDismiss = { finish() })
            "first_run" -> FirstRunScanScreen(lanUrl = LAN, failed = false, onSkip = { finish() })
            "first_run_connected" -> FirstRunConnectedScreen(onDismiss = { finish() })
            "search" -> SearchFixtureScreen(intent.getStringExtra("state") ?: "person", PERSON, LONG_TITLE, onClose = { finish() })
            "browse" -> BrowseScreen(
                rows = BrowseCatalog.rows(kids = false),
                genreNames = BrowseCatalog.ADULT_GENRE_IDS.associateWith { "Sample Genre $it" },
                art = emptyMap(),
                savedFocus = null,
                onFocused = {},
                onTile = {},
                onJustPlay = {},
                onHelpPick = {}
            )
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
    private fun Detail(showVersions: Boolean, full: Boolean = false) {
        val ranked = remember { StreamRanker.rank(streams()) }
        val details = if (!full) null else MediaDetailsResult(
            meta = movies.first(),
            similar = movies.drop(1).take(10),
            cast = (1..10).map { CastMember(personId = it, name = "Sample Actor $it", character = "Role $it") },
            director = "Sample Director"
        )
        HubDetailScreen(
            state = HubDetailUiState(meta = movies.first(), rankedStreams = ranked, details = details),
            collectionInfo = if (full) CollectionInfo(id = 1, name = "Sample Collection", parts = movies.take(6)) else null,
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
        /**
         * The controls a D-pad walk on a TV must be able to focus, per screen: resource-id "reach:<screen>:<name>".
         * Dump with `adb shell uiautomator dump` and look for `focused="true"` on each. Phone layouts differ: controls
         * drawn only under `if (isCompact)` (the on-screen Back button) do not belong here; a TV uses the BACK key.
         */
        @Suppress("unused") // read by the walk script and ReachabilitySourceTest
        val REQUIRED_TAGS: Map<String, List<String>> = mapOf(
            "home" to listOf("finish_setup", "browse", "search", "voice", "surprise", "library", "settings", "profile"),
            "kids" to listOf("finish_setup", "browse", "search", "voice", "surprise", "library", "settings", "profile"),
            "detail" to listOf("play", "versions", "my_list", "more"),
            "versions_simple" to listOf("version_pick_BEST_PICTURE", "version_seeall"),
            "versions_full" to listOf("version_chip_simple", "version_chip_sort"),
            "player" to listOf("surface"),
            "settings" to listOf(
                "watch_party", "movie_night_qr", "sidebar_picture_sound", "sidebar_subtitles_lang",
                "sidebar_profiles_pin", "sidebar_accounts_addons", "sidebar_help", "sidebar_setup_qr"
            ),
            "profiles" to listOf("profile_0", "profile_1", "profile_add", "profile_continue"),
            "qr" to listOf("sidebar_setup_qr", "phone_primary", "phone_status", "phone_reset_link"),
            "qr_modal" to listOf("close"),
            "screensaver" to listOf("surface"),
            "first_run" to listOf("skip"),
            "first_run_connected" to listOf("connected"),
            "search" to listOf("back", "search_field", "voice", "type_all", "type_movie", "type_tv", "filters", "result_0"),
            "browse" to listOf(
                "just_play", "help_pick", "tile_genre_18", "tile_decade_1980", "tile_mood_FEEL_GOOD", "tile_service_NETFLIX"
            )
        )

        const val LAN = "http://example.invalid:8765"
        const val PERSON = "John Goodman"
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
