package com.glassplayer.tv.hub.data

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The Trakt client never mistakes a blank reply for an empty list, and never guesses a type. */
class TraktClientStrictTest {

    private val sent = mutableListOf<String>()
    private var movies = "[]"
    private var shows = "[]"

    private val client = TraktClient(
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val text = request.body?.let { b -> Buffer().also(b::writeTo).readUtf8() }.orEmpty()
            val path = request.url.encodedPath
            sent += "$path $text"
            val body = if (path.endsWith("/movies")) movies else if (path.endsWith("/shows")) shows else "{}"
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fake")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build(),
        "http://trakt.test", "http://trakt.test"
    )

    private val oneMovie = """[{"movie":{"title":"M","ids":{"tmdb":7}}}]"""

    @Test fun aBlankHalfIsAnErrorWhenAskedToFail() {
        for ((m, s) in listOf("" to "[]", oneMovie to " ", "\n" to "")) {
            movies = m
            shows = s
            try {
                runBlocking { client.pullWatchlist("cid", "at", failOnError = true) }
                fail("movies='$m' shows='$s' was read as a list")
            } catch (e: TraktException) {
                assertTrue(e.message.orEmpty().isNotBlank())
            }
        }
    }

    @Test fun aBlankHalfIsStillSkippedByDefault() {
        movies = oneMovie
        shows = ""
        assertEquals(listOf(7), runBlocking { client.pullWatchlist("cid", "at") }.map { it.tmdbId })
    }

    @Test fun anUnknownTypeIsRefusedBeforeAnythingIsSent() {
        for (type in listOf("show", "series", "person", "")) {
            val calls = listOf<suspend () -> Unit>(
                { client.addToWatchlist("cid", "at", 1, type) },
                { client.removeFromWatchlist("cid", "at", 1, type) },
                { client.markWatched("cid", "at", 1, type) }
            )
            calls.forEachIndexed { i, call ->
                val refused = try {
                    runBlocking { call() }
                    false
                } catch (e: TraktException) {
                    true
                }
                assertTrue("call $i accepted '$type'", refused)
            }
        }
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun knownTypesWorkInAnyCase() {
        runBlocking {
            client.removeFromWatchlist("cid", "at", 1, "Movie")
            client.removeFromWatchlist("cid", "at", 1, "TV")
        }
        assertEquals(2, sent.size)
        assertTrue(sent[0], "\"movies\"" in sent[0])
        assertTrue(sent[1], "\"shows\"" in sent[1])
    }
}
