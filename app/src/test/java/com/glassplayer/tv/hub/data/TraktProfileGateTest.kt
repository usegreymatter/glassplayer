package com.glassplayer.tv.hub.data

import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only one adult profile on the TV may read from or write to the Trakt account. */
class TraktProfileGateTest {

    private val sent = mutableListOf<String>()
    private var allowed = true
    private var rejectOld = false
    private var creds = HubCredentials(
        traktAccessToken = "a1", traktRefreshToken = "r1", traktClientId = "cid", traktClientSecret = "sss",
        traktTokenExpiresAtMs = 10_000_000_000L
    )

    private val trakt = TraktClient(
        httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            sent += path
            val old = request.header("Authorization") == "Bearer a1"
            val (code, body) = when {
                path == "/oauth/token" -> {
                    allowed = false // the viewer switches profile while the login is renewed
                    200 to """{"access_token":"a2","refresh_token":"r2","expires_in":7776000}"""
                }
                old && rejectOld -> 401 to ""
                else -> 200 to "[]"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fake")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
    )

    private val session = TvTraktSession(
        trakt = trakt,
        loadCredentials = { creds },
        saveTokens = { access, refresh, _ -> creds = creds.copy(traktAccessToken = access, traktRefreshToken = refresh) },
        clearTokens = { throw AssertionError("a refused profile must not sign the owner out") },
        now = { 1_000_000L },
        isAllowed = { allowed }
    )

    private fun source(rel: String) =
        listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.isFile }.readText()

    private fun failure(block: suspend () -> Unit) = runBlocking { runCatching { block() }.exceptionOrNull() }

    @Test fun anotherProfileSendsNothingAndIsNotToldToSignIn() {
        allowed = false
        val e = failure { session.call { trakt.pullPlaybackProgress("cid", it.traktAccessToken!!) } }
        assertTrue("got $e", e is TraktProfileException)
        assertNull(runBlocking { session.callOrNull { trakt.pullPlaybackProgress("cid", it.traktAccessToken!!) } })
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun aSwitchDuringARenewalStopsTheRetry() {
        rejectOld = true
        val e = failure { session.call { trakt.pullPlaybackProgress("cid", it.traktAccessToken!!) } }
        assertTrue("got $e", e is TraktProfileException)
        assertEquals(listOf("/sync/playback", "/oauth/token"), sent)
    }

    @Test fun theLinkedProfileStillWorks() {
        assertNull(failure { session.call { trakt.pullPlaybackProgress("cid", it.traktAccessToken!!) } })
        assertEquals(listOf("/sync/playback"), sent)
    }

    @Test fun onlyTheLinkedAdultProfileMayUseTrakt() {
        val main = UserProfile(id = ProfileStore.DEFAULT_PROFILE_ID, name = "Main")
        val other = UserProfile(id = "p2", name = "Guest")
        assertTrue(mayUseTrakt(main))
        assertFalse(mayUseTrakt(other))
        assertFalse(mayUseTrakt(main.copy(isKids = true)))
        assertTrue(mayUseTrakt(other, linkedProfileId = "p2"))
        assertFalse(mayUseTrakt(main, linkedProfileId = "p2"))
        assertFalse(mayUseTrakt(other.copy(isKids = true), linkedProfileId = "p2"))
        assertFalse(mayUseTrakt(other.copy(id = ""), linkedProfileId = ""))
    }

    @Test fun theTvUsesTheGateAndExplainsIt() {
        val ui = source("java/com/glassplayer/tv/hub/ui/HubViewModelTrakt.kt")
        val create = ui.substringAfter("fun HubViewModel.createTraktSession(").substringBefore("\n}\n")
        assertTrue(create, "isAllowed = { mayUseTrakt(_activeProfile.value) }" in create)
        val sync = ui.substringAfter("fun HubViewModel.syncTraktNowImpl(").substringBefore("\n}\n")
        val own = sync.indexOf("TraktProfileException")
        assertTrue("Sync now needs its own message", own >= 0 && own < sync.indexOf("catch (e: Exception)"))
        assertTrue(sync, "R.string.home_trakt_other_profile" in sync)
        for (folder in listOf("values", "values-ar")) {
            val line = source("res/$folder/strings_d6_home.xml").lines().single { "\"home_trakt_other_profile\"" in it }
            assertTrue(line, "Trakt" in line)
        }
    }
}
