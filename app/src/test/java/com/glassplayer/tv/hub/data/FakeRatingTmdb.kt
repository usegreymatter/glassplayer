package com.glassplayer.tv.hub.data

import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** In-process TMDB: records every request and can hold responses at a gate. */
internal class FakeRatingTmdb : Interceptor {
    @Volatile var code = 200
    @Volatile var body: (tmdbId: Int, type: String) -> String = { id, type -> ratingJson(type, id, "US" to "PG") }
    @Volatile var gate: CountDownLatch? = null
    val arrived = Semaphore(0)
    val requests = CopyOnWriteArrayList<Request>()
    val calls = CopyOnWriteArrayList<Call>()

    fun client(key: String = "test-key") = TmdbClient(
        apiKeyProvider = { key },
        baseUrl = "https://tmdb.test/3",
        httpClient = OkHttpClient.Builder().addInterceptor(this).build()
    )

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        requests.add(request)
        calls.add(chain.call())
        arrived.release()
        gate?.await(10, TimeUnit.SECONDS)
        val segments = request.url.pathSegments
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("x")
            .body(body(segments[2].toInt(), segments[1]).toResponseBody("application/json".toMediaType()))
            .build()
    }

    fun awaitRequests(count: Int): Boolean = arrived.tryAcquire(count, 5, TimeUnit.SECONDS)
}

/** A complete response: each pair is country to label; repeated countries become several releases. */
internal fun ratingJson(
    type: String,
    id: Int,
    vararg labels: Pair<String, String>,
    genres: List<String> = listOf("Family")
): String {
    val results = JSONArray()
    for ((country, group) in labels.groupBy { it.first }) {
        val entry = JSONObject().put("iso_3166_1", country)
        if (type == "movie") {
            entry.put("release_dates", JSONArray(group.map { JSONObject().put("certification", it.second) }))
        } else {
            entry.put("rating", group.first().second)
        }
        results.put(entry)
    }
    return JSONObject()
        .put("id", id)
        .put("genres", JSONArray(genres.map { JSONObject().put("name", it) }))
        .put(if (type == "movie") "release_dates" else "content_ratings", JSONObject().put("results", results))
        .toString()
}
