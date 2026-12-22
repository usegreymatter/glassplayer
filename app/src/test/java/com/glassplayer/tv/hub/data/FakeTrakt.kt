package com.glassplayer.tv.hub.data

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections

/** A stateful Trakt behind OkHttp. No request leaves the process. Shared by the tests; holds no tests itself. */
internal class FakeTrakt {
    val watchlist: MutableSet<String> = Collections.synchronizedSet(linkedSetOf())
    val watched: MutableSet<String> = Collections.synchronizedSet(linkedSetOf())
    /** "METHOD /path" in order. */
    val seen: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val failing: MutableMap<String, Int> = Collections.synchronizedMap(mutableMapOf())
    val garbage: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    var showHistoryTouched = false
    @Volatile var before: (String) -> Unit = {}
    @Volatile var validToken = "a1"
    @Volatile var renewStatus = 200

    val http: OkHttpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val request = chain.request()
        val path = request.url.encodedPath
        val line = "${request.method} $path"
        seen += line
        before(line)
        val text = okio.Buffer().also { request.body?.writeTo(it) }.readUtf8()
        val bearer = request.header("Authorization").orEmpty().removePrefix("Bearer ")
        val (code, reply) = when {
            path == "/oauth/token" -> {
                if (renewStatus == 200) validToken = "a2"
                renewStatus to """{"access_token":"a2","refresh_token":"r2","expires_in":7776000}"""
            }
            bearer != validToken -> 401 to ""
            failing[path] != null -> failing.getValue(path) to ""
            path in garbage -> 200 to "<html>maintenance</html>"
            else -> 200 to answer(line, text)
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("x")
            .body(reply.toResponseBody("application/json".toMediaType())).build()
    }).build()

    val client = TraktClient(httpClient = http)

    private fun answer(line: String, body: String): String = when (line) {
        "GET /sync/watchlist/movies" -> list(watchlist, "movie", "movie")
        "GET /sync/watchlist/shows" -> list(watchlist, "tv", "show")
        "GET /sync/watched/movies" -> list(watched, "movie", "movie")
        "POST /sync/watchlist" -> { watchlist += keys(body); "{}" }
        "POST /sync/watchlist/remove" -> { watchlist -= keys(body); "{}" }
        "POST /sync/history" -> { watched += history(body); "{}" }
        "POST /sync/history/remove" -> { watched -= history(body); "{}" }
        else -> "[]"
    }

    private fun history(body: String) = keys(body).also { all -> if (all.any { it.startsWith("tv:") }) showHistoryTouched = true }

    private fun list(from: Set<String>, type: String, field: String): String {
        val out = JSONArray()
        for (key in from.toList().filter { it.startsWith("$type:") }) {
            val id = key.substringAfter(':').toInt()
            out.put(JSONObject().put(field, JSONObject().put("title", "Trakt $id").put("year", 2001).put("ids", JSONObject().put("tmdb", id))))
        }
        return out.toString()
    }

    private fun keys(body: String): Set<String> {
        val json = JSONObject(body)
        val out = linkedSetOf<String>()
        for ((field, type) in listOf("movies" to "movie", "shows" to "tv")) {
            val items = json.optJSONArray(field) ?: continue
            for (i in 0 until items.length()) out += "$type:${items.getJSONObject(i).getJSONObject("ids").getInt("tmdb")}"
        }
        return out
    }
}

/** Trakt credentials held in memory. */
internal class FakeLogin(expiresAtMs: Long = 10_000_000_000L) {
    @Volatile var creds = HubCredentials(
        traktAccessToken = "a1", traktRefreshToken = "r1", traktClientId = "cid", traktTokenExpiresAtMs = expiresAtMs
    )
    fun save(access: String, refresh: String, seconds: Long) {
        creds = creds.copy(traktAccessToken = access, traktRefreshToken = refresh, traktTokenExpiresAtMs = NOW + seconds * 1000)
    }
    fun clear() { creds = creds.copy(traktAccessToken = null, traktRefreshToken = null, traktTokenExpiresAtMs = 0L) }
    companion object { const val NOW = 1_000_000L }
}
