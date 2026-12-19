package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.voice.LocalVoiceCommand
import com.glassplayer.tv.hub.voice.LocalVoiceCommandParser
import com.glassplayer.tv.hub.voice.MediaKind
import com.glassplayer.tv.hub.voice.VoiceMediaCandidate
import com.glassplayer.tv.hub.voice.VoiceSessionController
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

class V79VoiceMpvUnreleasedTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/$relativePath"),
            File("app/src/main/$relativePath")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    private val harryPotterOctology: List<VoiceMediaCandidate> = listOf(
        VoiceMediaCandidate(
            tmdbId = 671,
            title = "Harry Potter and the Philosopher's Stone",
            year = 2001,
            overview = "Harry Potter discovers he is a wizard and attends Hogwarts School of Witchcraft and Wizardry.",
            popularity = 210.0,
            voteCount = 26_000
        ),
        VoiceMediaCandidate(
            tmdbId = 672,
            title = "Harry Potter and the Chamber of Secrets",
            year = 2002,
            overview = "Harry returns to Hogwarts where a mysterious monster inside the Chamber of Secrets petrifies students.",
            popularity = 195.0,
            voteCount = 21_000
        ),
        VoiceMediaCandidate(
            tmdbId = 673,
            title = "Harry Potter and the Prisoner of Azkaban",
            year = 2004,
            overview = "Sirius Black escapes Azkaban and Dementors guard Hogwarts while Harry learns about Buckbeak and the Marauder's Map.",
            popularity = 205.0,
            voteCount = 21_500
        ),
        VoiceMediaCandidate(
            tmdbId = 674,
            title = "Harry Potter and the Goblet of Fire",
            year = 2005,
            overview = "Harry is unexpectedly entered into the Triwizard Tournament and faces dragons, the lake, the maze, and Voldemort in a graveyard.",
            popularity = 190.0,
            voteCount = 20_500
        ),
        VoiceMediaCandidate(
            tmdbId = 675,
            title = "Harry Potter and the Order of the Phoenix",
            year = 2007,
            overview = "With Dolores Umbridge taking over Hogwarts, Harry forms Dumbledore's Army to prepare for the return of Voldemort.",
            popularity = 180.0,
            voteCount = 19_000
        ),
        VoiceMediaCandidate(
            tmdbId = 767,
            title = "Harry Potter and the Half-Blood Prince",
            year = 2009,
            overview = "Harry discovers an old potions book belonging to the Half-Blood Prince as Dumbledore hunts Horcruxes.",
            popularity = 175.0,
            voteCount = 18_500
        ),
        VoiceMediaCandidate(
            tmdbId = 12444,
            title = "Harry Potter and the Deathly Hallows: Part 1",
            year = 2010,
            overview = "Harry, Ron, and Hermione go on the run to destroy Voldemort's Horcruxes and uncover the legend of the Deathly Hallows.",
            popularity = 185.0,
            voteCount = 18_800
        ),
        VoiceMediaCandidate(
            tmdbId = 12445,
            title = "Harry Potter and the Deathly Hallows: Part 2",
            year = 2011,
            overview = "The final battle of Hogwarts erupts as Harry confronts Voldemort to end the war once and for all.",
            popularity = 200.0,
            voteCount = 20_000
        )
    )

    @Test
    fun isReleasedYet_rejectsFutureDatesAcceptsReleasedAndHandlesBlankCleanly() {
        val today = LocalDate.of(2026, 12, 12)

        // Future dates rejected
        assertFalse(TmdbClient.isReleasedYet("2026-12-18", today = today))
        assertFalse(TmdbClient.isReleasedYet("2027-05-01", today = today))
        assertFalse(TmdbClient.isReleasedYet("2027", today = today))
        assertFalse(TmdbClient.isReleasedYet(null, today = today, year = 2027))

        // Released dates (past & exact today) accepted
        assertTrue(TmdbClient.isReleasedYet("2024-03-01", today = today))
        assertTrue(TmdbClient.isReleasedYet("2026-12-12", today = today))
        assertTrue(TmdbClient.isReleasedYet("2026-01-01", today = today))

        // Blank / null dates without future year accepted cleanly
        assertTrue(TmdbClient.isReleasedYet(null, today = today))
        assertTrue(TmdbClient.isReleasedYet("", today = today))
        assertTrue(TmdbClient.isReleasedYet("   ", today = today))
        assertTrue(TmdbClient.isReleasedYet("null", today = today))
        assertTrue(TmdbClient.isReleasedYet(null, today = today, year = 2024))
    }

    @Test
    fun voiceFranchiseSceneDisambiguation_picksGobletOfFireFromEightHarryPotterMovies() {
        val cupWinner = VoiceSessionController.pickBestFranchiseMatch(
            candidates = harryPotterOctology,
            sceneQuery = "where Harry Potter gets the cup"
        )
        assertNotNull(cupWinner)
        assertEquals(674, cupWinner?.tmdbId)
        assertEquals("Harry Potter and the Goblet of Fire", cupWinner?.title)

        val graveyardWinner = VoiceSessionController.pickBestFranchiseMatch(
            candidates = harryPotterOctology,
            sceneQuery = "meets Voldemort in the graveyard"
        )
        assertNotNull(graveyardWinner)
        assertEquals(674, graveyardWinner?.tmdbId)

        val gateDecision = VoiceSessionController.evaluateAmbiguityGate(
            query = "Harry Potter",
            candidates = harryPotterOctology,
            mediaType = MediaKind.MOVIE,
            sceneQuery = "where Harry Potter gets the cup and meets Voldemort in the graveyard"
        )
        assertTrue(
            "Expected AutoPlay for Goblet of Fire, got $gateDecision",
            gateDecision is VoiceSessionController.GateDecision.AutoPlay
        )
        assertEquals(
            674,
            (gateDecision as VoiceSessionController.GateDecision.AutoPlay).winner.tmdbId
        )
    }

    @Test
    fun actorFilmographyHelpers_extractPersonQueriesAndRejectMovieTitles() {
        assertEquals("Tom Cruise", TmdbClient.extractPersonQuery("movies with Tom Cruise"))
        assertEquals("Leonardo DiCaprio", TmdbClient.extractPersonQuery("films starring Leonardo DiCaprio"))
        assertEquals("Tom Cruise", TmdbClient.extractPersonQuery("Tom Cruise movies"))
        assertEquals("Cillian Murphy", TmdbClient.extractPersonQuery("shows with Cillian Murphy"))
        assertEquals("Christopher Nolan", TmdbClient.extractPersonQuery("directed by Christopher Nolan"))

        assertTrue(TmdbClient.hasPersonIntentPhrasing("movies with Tom Cruise"))
        assertTrue(TmdbClient.hasPersonIntentPhrasing("Tom Cruise movies"))
        assertTrue(TmdbClient.isDirectorQuery("directed by Christopher Nolan"))
        assertFalse(TmdbClient.hasPersonIntentPhrasing("Interstellar"))

        assertTrue(TmdbClient.isStrongPersonNameMatch("Tom Cruise", "Tom Cruise"))
        assertTrue(TmdbClient.isStrongPersonNameMatch("Leonardo DiCaprio", "Leonardo DiCaprio"))
        assertFalse(TmdbClient.isStrongPersonNameMatch("Interstellar", "John Smith"))
        assertFalse(TmdbClient.isStrongPersonNameMatch("The Batman", "Matt Reeves"))

        // LocalVoiceCommandParser routes actor queries into SearchQuery cleanly
        assertEquals("Tom Cruise", LocalVoiceCommandParser.extractSearchQuery("movies with Tom Cruise"))
        assertEquals("Cillian Murphy", LocalVoiceCommandParser.extractSearchQuery("films starring Cillian Murphy"))
        assertEquals("Christopher Nolan", LocalVoiceCommandParser.extractSearchQuery("directed by Christopher Nolan"))

        val parsedPlayActor = LocalVoiceCommandParser.parse(
            transcript = "play movies with Tom Cruise",
            hasOpenAiKey = false,
            isInPlayer = false
        )
        assertEquals(LocalVoiceCommand.SearchQuery("movies with Tom Cruise"), parsedPlayActor)
    }

    @Test
    fun searchPersonFilmography_returnsReleasedFilmographyAndDropsUnreleasedAndTalkShows() = runBlocking {
        val fixedToday = LocalDate.of(2026, 12, 12)
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val json = when {
                    url.contains("/search/person") -> """
                        {
                          "results": [
                            {
                              "id": 500,
                              "name": "Tom Cruise",
                              "known_for_department": "Acting",
                              "popularity": 98.5
                            }
                          ]
                        }
                    """.trimIndent()
                    url.contains("/person/500/combined_credits") -> """
                        {
                          "cast": [
                            {
                              "id": 361743,
                              "media_type": "movie",
                              "title": "Top Gun: Maverick",
                              "release_date": "2022-05-24",
                              "vote_average": 8.2,
                              "popularity": 120.0,
                              "character": "Capt. Pete 'Maverick' Mitchell",
                              "genre_ids": [28, 18]
                            },
                            {
                              "id": 999888,
                              "media_type": "movie",
                              "title": "Future Space Mission",
                              "release_date": "2027-07-04",
                              "vote_average": 0.0,
                              "popularity": 150.0,
                              "character": "Commander",
                              "genre_ids": [28, 878]
                            },
                            {
                              "id": 777666,
                              "media_type": "tv",
                              "name": "Late Night Talk Show",
                              "first_air_date": "2018-06-01",
                              "vote_average": 6.5,
                              "popularity": 90.0,
                              "character": "Self",
                              "genre_ids": [10767]
                            }
                          ],
                          "crew": []
                        }
                    """.trimIndent()
                    else -> """{"results":[]}"""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val client = TmdbClient(
            apiKeyProvider = { "test-tmdb-key" },
            baseUrl = "https://mock.tmdb.local/3",
            httpClient = mockHttp,
            todayProvider = { fixedToday }
        )

        val result = client.searchPersonFilmography("movies with Tom Cruise")
        assertNotNull(result)
        assertEquals("Tom Cruise", result?.personName)
        assertEquals(listOf(361743), result?.credits?.map { it.tmdbId })

        val nonPerson = client.searchPersonFilmography("Interstellar")
        assertNull(nonPerson)
    }

    @Test
    fun sourceInvariants_mpvSurfaceDetachAndVeilQuickFixAndFourTierSearchFocusAreWired() {
        val mainActivity = readAppSource("java/com/glassplayer/tv/MainActivity.kt")
        assertTrue(
            "MainActivity must detach old engine surface before release on engine switch",
            mainActivity.contains("old.detachSurface()") && mainActivity.contains("old.release()")
        )
        assertTrue(
            "MainActivity must key AndroidView by session.id and engine",
            mainActivity.contains("key(session.id, engine)")
        )
        assertTrue(
            "MainActivity must include seamless engine-switch transition veil",
            mainActivity.contains("isEngineSwitching") &&
                mainActivity.contains("R.string.player_optimizing") &&
                readAppSource("res/values/strings_d6_player.xml")
                    .contains("<string name=\"player_optimizing\">Optimizing playback")
        )

        val mpvEngine = readAppSource("java/com/glassplayer/tv/MpvEngine.kt")
        assertTrue(
            "MpvEngine must use runtime setPropertyString for vo and recoverVideoSurface watchdog",
            mpvEngine.contains("MPVLib.setPropertyString(\"vo\", \"gpu\")") &&
                mpvEngine.contains("fun recoverVideoSurface()") &&
                mpvEngine.contains("pendingSeekSec")
        )

        val playerSheets = readAppSource("java/com/glassplayer/tv/PlayerSheets.kt")
        // The quick fixes live in the "Something wrong?" group of the settings panel.
        val sheetModel = readAppSource("java/com/glassplayer/tv/PlayerSettingsSheetModel.kt")
        val settingsPanel = readAppSource("java/com/glassplayer/tv/PlayerSettingsPanel.kt")
        val strings = readAppSource("res/values/strings.xml")
        assertTrue(
            "Settings sheet must keep rows for audio delay, video-mode switch and another version",
            sheetModel.contains("SettingsSheetRow.QuickFixAudioDelay") &&
                sheetModel.contains("SettingsSheetRow.QuickFixEngine") &&
                sheetModel.contains("SettingsSheetRow.QuickFixVersion") &&
                settingsPanel.contains("R.string.sheet_sound_title") &&
                settingsPanel.contains("R.string.sheet_picture_title") &&
                settingsPanel.contains("R.string.sheet_version_title") &&
                strings.contains("name=\"sheet_sound_title\"") &&
                strings.contains("name=\"sheet_picture_title\"") &&
                strings.contains("name=\"sheet_version_title\"")
        )
        assertTrue(
            "Video-mode switch must keep its confirm step",
            settingsPanel.contains("R.string.sheet_picture_confirm") &&
                settingsPanel.contains("engineConfirmArmed") &&
                sheetModel.contains("isEngineConfirmArmed")
        )

        // The screen owns the tiers; the controls that link to them live in its header and results files.
        val hubSearch = listOf("HubSearchScreen", "SearchHeader", "SearchFilterRow", "SearchResults")
            .joinToString("\n") { readAppSource("java/com/glassplayer/tv/hub/ui/$it.kt") }
        assertTrue(
            "HubSearchScreen must wire explicit 4-tier focusProperties",
            hubSearch.contains("searchFieldFocus") &&
                hubSearch.contains("modeBarFocus") &&
                hubSearch.contains("activeChipRowFocus") &&
                hubSearch.contains("firstResultFocus") &&
                hubSearch.contains(".focusProperties")
        )
    }
}
