package com.glassplayer.tv.hub.data

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.random.Random

/**
 * Data safety contract for [LibrarySync]: the apps never remove anything on Trakt that the owner did not remove.
 * Everything runs through the real [TraktClient]; only the network is fake, so a removal cannot hide behind a mock.
 */
class TraktDataSafetyTest {
    @get:Rule val folder = TemporaryFolder()
    private val trakt = FakeTrakt()

    @After fun nothingForbiddenWasSent() =
        assertEquals("requests that LibrarySync must never send", emptyList<String>(), trakt.forbidden)

    private fun open(profile: String = MAIN, linked: String? = MAIN) = LibrarySync(
        profileId = profile, linkedProfileId = linked, dir = folder.root,
        trakt = trakt.client, session = trakt.session, clientId = "client"
    )

    private fun LibrarySync.syncNow() = runBlocking { sync() }

    /** Scrobbles directly to the fake Trakt: [LibrarySync] no longer owns playback reporting. */
    private fun scrobble(percent: Int, key: String = "movie:1", stopped: Boolean = true) {
        val (type, id) = key.split(':')
        val entry = WatchProgressEntry(
            tmdbId = id.toInt(), mediaType = type, title = key, positionMs = percent * 60_000L, durationMs = 6_000_000L,
            season = if (type == "tv") 1 else null, episode = if (type == "tv") 1 else null
        )
        runBlocking { trakt.client.scrobble(if (stopped) "stop" else "pause", entry, "client", "access") }
    }

    private fun LibrarySync.tap(add: Boolean, key: String) {
        val (type, id) = key.split(':')
        if (add) tapAdd(type, id.toInt()) else tapRemove(type, id.toInt())
    }

    private fun wipeFiles() = folder.root.listFiles()!!.forEach { it.deleteRecursively() }

    // 1. Lab defect: starting a finished title again deleted it from the watched history.
    @Test fun rewatchingAFinishedTitleKeepsItsHistory() {
        for (key in listOf("movie:1", "tv:1")) {
            trakt.reset()
            val s = open()
            scrobble(85, key, stopped = false)
            assertEquals("a pause must not mark it watched", emptyList<String>(), trakt.history)
            scrobble(95, key); s.syncNow()
            assertEquals("setup: finished", listOf(key), trakt.history)
            scrobble(10, key); s.syncNow()
            open().syncNow()
            assertEquals(listOf(key), trakt.history)
        }
    }

    // 2. Lab defect: watchlist and history shared one list of removals.
    @Test fun removingFromTheWatchlistKeepsHistory() {
        for (type in listOf("movie", "tv")) {
            trakt.reset()
            trakt.history += "$type:1"
            trakt.watchlist += listOf("movie:1", "movie:2", "tv:1", "tv:2")
            val s = open()
            s.syncNow()
            s.tap(add = false, "$type:1"); s.syncNow()
            assertEquals("the tap itself must work", setOf("movie:1", "movie:2", "tv:1", "tv:2") - "$type:1", trakt.watchlist)
            assertEquals(listOf("$type:1"), trakt.history)
        }
    }

    // 3. Lab defect: a removal in another profile (for example Kids) reached the linked Trakt account.
    @Test fun anotherProfilesTapsNeverReachTrakt() {
        val all = setOf("movie:1", "movie:2", "tv:1", "tv:2")
        // The last three names try to reach the linked profile's own files.
        val others = listOf(
            "kids" to MAIN, "guest" to MAIN, MAIN to "owner", MAIN to null, "" to "",
            "../$MAIN" to MAIN, "kids/../$MAIN" to MAIN, "kids/../profile-$MAIN" to MAIN
        )
        for ((profile, linked) in others) {
            wipeFiles(); trakt.reset()
            trakt.watchlist += all
            open().syncNow()
            open("kids").tapAdd("movie", 8) // so that the folder of another profile exists
            trakt.requests.clear()
            // Refusing a bad profile name with an exception is fine.
            for (type in listOf("movie", "tv")) runCatching {
                val other = open(profile, linked)
                other.tapRemove(type, 2); other.tapAdd(type, 9); other.syncNow()
            }
            assertEquals("$profile, linked=$linked", emptyList<String>(), trakt.requests.filterNot { it.startsWith("GET") })
            if (profile != MAIN) open().syncNow()
            assertEquals("$profile, linked=$linked", all, trakt.watchlist)
            assertEquals(emptyList<String>(), trakt.history)
        }
    }

    // 4. Lab defect: a lost or unreadable local file emptied the Trakt watchlist.
    @Test fun lostOrDamagedLocalFilesNeverEmptyTrakt() {
        val all = setOf("movie:1", "movie:2", "tv:3")
        val damage = mapOf<String, (File) -> Unit>(
            "deleted" to { f -> f.delete() },
            "empty" to { f -> f.writeText("") },
            "blank" to { f -> f.writeText("  \n") },
            "empty list" to { f -> f.writeText("[]") },
            "empty object" to { f -> f.writeText("{}") },
            "wrong shape" to { f -> f.writeText("{\"movie:1\":\"\",\"movie\":\"remove\",\"x\":[]}") },
            "unknown word" to { f -> f.writeText(f.readText().replace("add", "bogus")) },
            "cut off" to { f -> f.writeText(f.readText().dropLast(3)) },
            "garbage" to { f -> f.writeText("\u0000not json") }
        )
        fun prepare(): List<File> {
            wipeFiles(); trakt.reset(); trakt.watchlist += all
            open().run { syncNow(); tapAdd("movie", 2) } // one tap is still waiting, so its file is damaged too
            return folder.root.walk().filter { it.isFile }.sortedBy { it.path }.toList()
        }
        val count = prepare().size
        assertTrue("setup: nothing was saved", count > 0)
        for ((name, breakFile) in damage) for (target in 0..count) { // the last round damages every file
            val files = prepare()
            files.filterIndexed { i, _ -> target == count || i == target }.forEach(breakFile)
            val s = open(); s.syncNow(); open().syncNow()
            assertEquals("$name, file $target of $count", all, trakt.watchlist)
            assertEquals("$name: the list comes back", all, s.watchlist())
        }
    }

    // 5. A wrong type must never remove the movie that happens to share the number.
    @Test fun anUnknownTypeRemovesNothing() {
        trakt.watchlist += listOf("movie:1", "tv:1")
        val s = open(); s.syncNow()
        for (type in listOf("show", "series", "")) { runCatching { s.tapRemove(type, 1) }; s.syncNow() }
        assertEquals(setOf("movie:1", "tv:1"), trakt.watchlist)
    }

    // 7. An anomalous empty-200 reply must not wipe a non-empty local watchlist.
    @Test fun anEmptyReplyNeverWipesTheSavedWatchlist() {
        val all = setOf("movie:1", "movie:2", "tv:3")
        trakt.watchlist += all
        val s = open()
        assertTrue(s.syncNow())
        for (failure in listOf("says empty", "blank movies", "blank shows", "blank 200")) {
            trakt.failure = failure
            assertFalse("$failure reported success", s.syncNow())
            assertEquals("$failure changed the list", all, s.watchlist())
            assertEquals("$failure lost the copy", all, open().watchlist())
        }
        trakt.failure = null
        assertTrue(s.syncNow())
        assertEquals(all, trakt.watchlist)
    }

    // 8. Removing the final title by tap still clears the list even with an empty follow-up reply.
    @Test fun removingTheLastTitleByTapStillClearsTheList() {
        trakt.watchlist += "tv:3"
        val s = open()
        assertTrue(s.syncNow())
        s.tap(add = false, "tv:3")
        trakt.failure = "says empty"
        assertTrue(s.syncNow())
        assertEquals(emptySet<String>(), s.watchlist())
        assertEquals(emptySet<String>(), trakt.watchlist)
        trakt.failure = null
        assertTrue(s.syncNow())
        assertEquals(emptySet<String>(), s.watchlist())
    }

    // 6. Random mixes of taps, profiles, other devices, failures and lost files.
    @Test fun noOrderOfEventsRemovesAnythingHeDidNotRemove() {
        repeat(300) { seed ->
            val rnd = Random(seed)
            wipeFiles(); trakt.reset()
            val keys = (1..4).flatMap { listOf("movie:$it", "tv:$it") }
            trakt.watchlist += keys.take(6)
            // One Remove tap allows one confirmed removal. After that, a title that comes back is safe again.
            val allowed = HashSet<String>()
            val finished = ArrayList<String>()
            val log = ArrayList<String>()
            fun trace() = "seed $seed\n" + log.joinToString("\n")
            trakt.onWatchlistRemove = { key, confirmed ->
                if (key !in allowed) trakt.unexplained += "$key ${trace()}"
                if (confirmed) allowed -= key
            }
            var main = open()
            repeat(50) {
                val key = keys.random(rnd)
                when (rnd.nextInt(11)) {
                    0 -> { log += "tap add $key"; allowed -= key; main.tap(add = true, key) }
                    1 -> { log += "tap remove $key"; allowed += key; main.tap(add = false, key) }
                    2 -> {
                        val who = listOf("kids", "guest").random(rnd)
                        log += "$who remove $key"
                        open(who).run { tap(add = false, key); syncNow() }
                    }
                    3 -> { log += "other app adds $key"; trakt.watchlist += key }
                    4 -> { log += "other app removes $key"; trakt.watchlist -= key }
                    5 -> { log += "app restarts"; main = open() }
                    6 -> { log += "files lost"; allowed.clear(); wipeFiles(); main = open() }
                    7 -> {
                        val percent = if (rnd.nextBoolean()) 95 else 10
                        val stopped = rnd.nextBoolean()
                        log += "watch $key to $percent, stopped=$stopped"
                        trakt.failure = null
                        scrobble(percent, key, stopped)
                        if (percent == 95 && stopped) finished += key
                    }
                    else -> {
                        trakt.failure = (listOf(null, null, null, "writes fail", "reply lost", "says empty") + READ_FAILURES).random(rnd)
                        log += "sync, failure=${trakt.failure}"
                        val before = main.watchlist()
                        val ok = main.syncNow()
                        if (trakt.failure in READ_FAILURES) {
                            assertTrue("a failed sync reported success\n${trace()}", !ok)
                            assertEquals("a failed sync changed the list\n${trace()}", before, main.watchlist())
                        }
                    }
                }
                assertEquals("removed without a tap", emptyList<String>(), trakt.unexplained)
                assertEquals("history\n${trace()}", finished, trakt.history)
            }
        }
    }

    private companion object {
        const val MAIN = "main"
        val READ_FAILURES = listOf("http 500", "bad json", "blank 200", "blank movies", "blank shows", "movies fail", "shows fail", "offline")
    }
}

/** Trakt as far as [LibrarySync] may use it. State is what the account really holds. */
internal class FakeTrakt : Interceptor {
    val watchlist = linkedSetOf<String>()
    val history = ArrayList<String>()
    val requests = ArrayList<String>()
    /** Kept outside the reply: an exception here would look like a network failure and be swallowed. */
    val forbidden = ArrayList<String>()
    val unexplained = ArrayList<String>()
    var failure: String? = null
    /** The title, and whether the app will get the confirmation. */
    var onWatchlistRemove: (String, Boolean) -> Unit = { _, _ -> }

    val client = TraktClient(OkHttpClient.Builder().addInterceptor(this).build(), "http://trakt.test", "http://trakt.test")
    val session = TraktSession(client, object : TraktTokenStore {
        override fun load() = TraktTokens("access", "refresh", Long.MAX_VALUE / 2)
        override fun save(tokens: TraktTokens) = Unit
        override fun clear() = Unit
    }, clientId = { "client" })

    fun reset() {
        watchlist.clear(); history.clear(); requests.clear(); unexplained.clear(); failure = null
        onWatchlistRemove = { _, _ -> }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val path = request.url.encodedPath
        requests += "${request.method} $path"
        val write = request.method != "GET"
        return when {
            failure == "offline" -> throw IOException("offline")
            failure == "http 500" || (failure == "writes fail" && write) || (failure == "shows fail" && path.endsWith("/shows")) ||
                (failure == "movies fail" && path.endsWith("/movies")) -> reply(request, 500, "")
            failure == "bad json" && !write -> reply(request, 200, "[{\"movie\":")
            (failure == "blank 200" && !write) || (failure == "blank movies" && path.endsWith("/movies")) ||
                (failure == "blank shows" && path.endsWith("/shows")) -> reply(request, 200, " ")
            failure == "says empty" && !write -> reply(request, 200, "[]")
            else -> {
                val body = handle(request, path)
                if (failure == "reply lost" && write) throw IOException("reply lost")
                reply(request, if (write) 201 else 200, body)
            }
        }
    }

    private fun handle(request: Request, path: String): String {
        val text = request.body?.let { b -> Buffer().also(b::writeTo).readUtf8() }.orEmpty()
        val body = if (text.isBlank()) JSONObject() else JSONObject(text)
        when {
            path == "/sync/watchlist/movies" -> return list("movie")
            path == "/sync/watchlist/shows" -> return list("tv")
            path == "/sync/watchlist" -> watchlist += keys(body)
            path == "/sync/watchlist/remove" -> keys(body).forEach { onWatchlistRemove(it, failure != "reply lost"); watchlist -= it }
            path == "/sync/history" -> history += keys(body)
            path.startsWith("/scrobble/") -> {
                val show = body.optJSONObject("show")
                val key = if (show != null) "tv:" + tmdb(show) else "movie:" + tmdb(body.getJSONObject("movie"))
                if (path.endsWith("/stop") && body.getDouble("progress") >= 80) history += key
            }
            path == "/sync/playback" && request.method == "GET" -> return "[]"
            else -> {
                forbidden += "${request.method} $path"
                if (path == "/sync/history/remove") history -= keys(body).toSet()
            }
        }
        return "{}"
    }

    private fun tmdb(item: JSONObject) = item.getJSONObject("ids").getInt("tmdb")

    private fun list(type: String): String {
        val name = if (type == "tv") "show" else "movie"
        val array = JSONArray()
        watchlist.filter { it.startsWith("$type:") }.forEach {
            array.put(JSONObject().put(name, JSONObject().put("title", it).put("ids", JSONObject().put("tmdb", it.substringAfter(':').toInt()))))
        }
        return array.toString()
    }

    private fun keys(body: JSONObject): List<String> = listOf("movies" to "movie", "shows" to "tv").flatMap { (name, type) ->
        val array = body.optJSONArray(name) ?: JSONArray()
        (0 until array.length()).map { "$type:" + tmdb(array.getJSONObject(it)) }
    }

    private fun reply(request: Request, code: Int, body: String) = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(code).message("fake")
        .body(body.toResponseBody("application/json".toMediaType())).build()
}
