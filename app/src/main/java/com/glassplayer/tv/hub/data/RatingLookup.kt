package com.glassplayer.tv.hub.data

import com.glassplayer.tv.hub.policy.RatingMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.resume

/**
 * One request per title for its real age rating and genres. Never goes through [TmdbClient.getJson], so a
 * stale cached body can never stand in as a rating. Any failure returns null and is not stored.
 */
class RatingLookup(
    private val tmdb: TmdbClient,
    private val store: RatingStore
) {
    /** Stored evidence only; never touches the network. */
    fun cached(mediaType: String, tmdbId: Int): RatingEvidence? =
        if (tmdbId <= 0) null else store.get(mediaType, tmdbId)

    /** Stored evidence, else one shared request per title. Null = no evidence. */
    suspend fun lookup(mediaType: String, tmdbId: Int): RatingEvidence? {
        val type = ratingMediaType(mediaType) ?: return null
        if (tmdbId <= 0) return null
        cached(type, tmdbId)?.let { return it }
        val key = "$type:$tmdbId"
        val flight = synchronized(flights) {
            val current = flights[key]?.takeIf { !it.result.isCompleted }
                ?: Flight(
                    scope.async(start = CoroutineStart.LAZY) {
                        permits.withPermit { cached(type, tmdbId) ?: fetchAndStore(type, tmdbId) }
                    }
                ).also { flights[key] = it }
            current.also { it.waiters++ }
        }
        try {
            return flight.result.await()
        } finally {
            synchronized(flights) {
                // The last caller to leave cancels the request (no-op when it already finished).
                if (--flight.waiters == 0) {
                    flight.result.cancel()
                    if (flights[key] === flight) flights.remove(key)
                }
            }
        }
    }

    private suspend fun fetchAndStore(type: String, tmdbId: Int): RatingEvidence? {
        val evidence = try {
            fetch(type, tmdbId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
        if (evidence != null) store.put(type, tmdbId, evidence)
        return evidence
    }

    private suspend fun fetch(type: String, tmdbId: Int): RatingEvidence? {
        val call = tmdb.newRatingCall(
            "/$type/$tmdbId",
            // Always English: genre names are persisted and must stay recognisable to the age gate.
            mapOf("append_to_response" to section(type), "language" to "en-US")
        ) ?: return null
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = cont.resume(null)
                override fun onResponse(call: Call, response: Response) {
                    val parsed = runCatching {
                        response.use {
                            if (!it.isSuccessful) null
                            else parse(type, tmdbId, JSONObject(it.peekBody(MAX_BYTES).string()))
                        }
                    }.getOrNull()
                    cont.resume(parsed)
                }
            })
        }
    }

    /** Throws on anything missing or mistyped: an incomplete answer is a failure, never "no rating". */
    private fun parse(type: String, tmdbId: Int, json: JSONObject): RatingEvidence {
        require(json.getInt("id") == tmdbId)
        val genres = json.getJSONArray("genres").objects().map { genre ->
            (genre.get("name") as String).also { require(it.isNotBlank()) }
        }
        val labels = HashMap<String, MutableList<String>>()
        for (entry in json.getJSONObject(section(type)).getJSONArray("results").objects()) {
            val country = labels.getOrPut(entry.get("iso_3166_1") as String) { mutableListOf() }
            if (type == "movie") {
                entry.getJSONArray("release_dates").objects()
                    .forEach { country.add(it.get("certification") as String) }
            } else {
                country.add(entry.get("rating") as String)
            }
        }
        return RatingEvidence(RatingMap.certification(labels), genres)
    }

    private fun section(type: String): String = if (type == "movie") "release_dates" else "content_ratings"

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    private class Flight(val result: Deferred<RatingEvidence?>) {
        var waiters = 0
    }

    private companion object {
        const val MAX_IN_FLIGHT = 4
        const val MAX_BYTES = 4L * 1024L * 1024L

        // Process-wide, so two instances cannot exceed the ceiling or ask for one title twice.
        val permits = Semaphore(MAX_IN_FLIGHT)
        val flights = HashMap<String, Flight>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
