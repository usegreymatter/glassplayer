package com.glassplayer.tv.hub.data

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.Reader
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class WatchPartyEvent(
    val action: String, // "play", "pause", "seek", "open", "join", "leave"
    val positionSec: Double = 0.0,
    val title: String = "",
    val tmdbId: Int = 0,
    val mediaType: String = "movie",
    val senderId: String = "",
    val timestampMs: Long = System.currentTimeMillis()
)

data class WatchPartyState(
    val roomCode: String? = null,
    val isConnected: Boolean = false,
    val peerCount: Int = 1,
    val lastStatus: String? = null
) {
    val isActive: Boolean get() = !roomCode.isNullOrBlank()
}

/**
 * Lightweight, zero-account online Watch Together sync client.
 * Uses plain HTTPS streaming (ntfy.sh JSON SSE by default, or any self-hosted ntfy relay URL)
 * so friends can sync Play / Pause / Seek globally over Wi-Fi or 5G with zero port-forwarding.
 * Never transmits API keys or stream URLs — only {action, positionSec, title, senderId}.
 */
class WatchPartyClient(
    private val httpClient: OkHttpClient = defaultClient()
) {
    val clientId: String = UUID.randomUUID().toString().take(12)

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var activeRoomCode: String? = null

    @Volatile
    private var activeRelayBase: String = DEFAULT_RELAY_BASE

    /** Monotonic per-room token; rotated on every start/stop so stale IO loops are inert. */
    @Volatile
    private var roomOwner = Any()

    /** The active subscription call, cancelled on stop so a blocking stream read unblocks promptly. */
    @Volatile
    private var activeCall: okhttp3.Call? = null

    private val stateLock = Any()

    /** Replaced to discard sends that are still queued. */
    @Volatile
    private var sendOwner = Any()

    private val sendQueueLock = Any()

    /** FIFO outbound queue drained by a single worker so messages arrive in order. */
    private val pendingSends = ArrayDeque<PendingSend>()

    private var sendWorker: Job? = null

    private data class PendingSend(
        val owner: Any,
        val url: String,
        val payload: String
    )

    fun startRoom(
        scope: CoroutineScope,
        roomCode: String,
        relayBaseUrl: String = DEFAULT_RELAY_BASE,
        onEvent: (WatchPartyEvent) -> Unit,
        onConnectionChanged: (Boolean) -> Unit
    ): String {
        stop()
        val normalized = normalizeRoomCode(roomCode).ifEmpty { generateRoomCode() }
        val base = normalizeRelayBase(relayBaseUrl)
        val owner = Any()
        synchronized(stateLock) {
            roomOwner = owner
            activeRoomCode = normalized
            activeRelayBase = base
        }

        val job = scope.launch(Dispatchers.IO) {
            var sinceCursor: String? = null
            var backoffMs = INITIAL_BACKOFF_MS
            while (isActive) {
                if (owner !== roomOwner || activeRoomCode != normalized) break
                try {
                    val req = Request.Builder()
                        .url(buildSubscribeUrl(base, normalized, sinceCursor))
                        .header("Accept", "application/x-ndjson")
                        .build()
                    val call = httpClient.newCall(req)
                    val registered = synchronized(stateLock) {
                        if (owner === roomOwner && activeRoomCode == normalized) {
                            activeCall = call
                            true
                        } else {
                            false
                        }
                    }
                    if (!registered) {
                        call.cancel()
                        return@launch
                    }
                    try {
                        call.execute().use { resp ->
                            if (!isActive || owner !== roomOwner || activeRoomCode != normalized) {
                                return@use // left while connecting
                            }
                            if (!resp.isSuccessful) {
                                return@use
                            }
                            if (owner === roomOwner && activeRoomCode == normalized) {
                                onConnectionChanged(true)
                            }
                            val body = resp.body ?: return@use
                            BufferedReader(InputStreamReader(body.byteStream(), StandardCharsets.UTF_8)).use { reader ->
                                while (isActive) {
                                    val line = readBoundedLine(reader, MAX_NDJSON_LINE_CHARS) ?: break
                                    if (owner !== roomOwner || activeRoomCode != normalized) break
                                    val cursor = extractNtfySinceCursor(line)
                                    if (cursor != null) {
                                        sinceCursor = cursor
                                        backoffMs = INITIAL_BACKOFF_MS
                                    }
                                    val ev = parseNtfyStreamLine(line) ?: continue
                                    if (ev.senderId == clientId) continue
                                    if (owner === roomOwner && activeRoomCode == normalized) {
                                        onEvent(ev)
                                    }
                                }
                            }
                        }
                    } finally {
                        synchronized(stateLock) {
                            if (activeCall === call) activeCall = null
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!isActive || owner !== roomOwner || activeRoomCode != normalized) {
                        break // left the room: the failure is ours, not a dropped link
                    }
                    runCatching { Log.d(TAG, "WatchParty stream reconnect: ${e.message}") }
                }
                if (!isActive || owner !== roomOwner || activeRoomCode != normalized) break
                if (owner === roomOwner && activeRoomCode == normalized) {
                    onConnectionChanged(false)
                }
                // Clean EOF, HTTP errors, and exceptions all wait out the backoff before retrying.
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
            }
            if (isActive && owner === roomOwner && activeRoomCode == normalized) {
                onConnectionChanged(false)
            }
        }
        synchronized(stateLock) {
            if (roomOwner === owner && activeRoomCode == normalized) {
                activeJob = job
            } else {
                job.cancel()
            }
        }
        return normalized
    }

    fun sendEvent(
        scope: CoroutineScope,
        action: String,
        positionSec: Double = 0.0,
        title: String = "",
        tmdbId: Int = 0,
        mediaType: String = "movie"
    ) {
        val room = activeRoomCode ?: return
        val base = activeRelayBase
        val safePos = if (positionSec.isFinite() && positionSec >= 0.0) positionSec else 0.0
        val payload = JSONObject()
            .put("action", action)
            .put("pos", safePos)
            .put("title", title.take(80))
            .put("tmdbId", tmdbId)
            .put("mediaType", if (mediaType.equals("tv", true)) "tv" else "movie")
            .put("sender", clientId)
            .put("ts", System.currentTimeMillis())
            .toString()

        val owner = sendOwner
        val pending = PendingSend(owner, buildPublishUrl(base, room), payload)
        synchronized(sendQueueLock) {
            if (owner !== sendOwner) return
            pendingSends.addLast(pending)
            if (sendWorker?.isActive == true) return
            val worker = scope.launch(Dispatchers.IO) { drainSendQueue() }
            if (worker.isActive) {
                sendWorker = worker
            } else {
                pendingSends.clear()
                sendWorker = null
            }
        }
    }

    private suspend fun drainSendQueue() {
        val workerJob = currentCoroutineContext()[Job]
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val next: PendingSend? = synchronized(sendQueueLock) {
                    var item = pendingSends.removeFirstOrNull()
                    while (item != null && item.owner !== sendOwner) {
                        item = pendingSends.removeFirstOrNull()
                    }
                    if (item == null) sendWorker = null
                    item
                }
                if (next == null) return
                runCatching {
                    val req = Request.Builder()
                        .url(next.url)
                        .post(next.payload.toRequestBody("text/plain; charset=utf-8".toMediaType()))
                        .header("X-Title", "GlassPlayer Watch Party")
                        .build()
                    httpClient.newCall(req).execute().use { }
                }
            }
        } finally {
            synchronized(sendQueueLock) {
                if (sendWorker === workerJob) sendWorker = null
            }
        }
    }

    /** [dropQueuedSends]: also discard unsent events. A normal leave keeps them, so its "leave" still goes out. */
    fun stop(dropQueuedSends: Boolean = false) {
        if (dropQueuedSends) {
            synchronized(sendQueueLock) {
                sendOwner = Any()
                pendingSends.clear()
            }
        }
        var call: okhttp3.Call? = null
        var job: Job? = null
        synchronized(stateLock) {
            roomOwner = Any()
            call = activeCall
            activeCall = null
            job = activeJob
            activeJob = null
            activeRoomCode = null
        }
        call?.cancel()
        job?.cancel()
    }

    companion object {
        private const val TAG = "WatchPartyClient"
        private const val INITIAL_BACKOFF_MS = 1_500L
        private const val MAX_BACKOFF_MS = 15_000L
        const val DEFAULT_RELAY_BASE = "https://ntfy.sh"
        const val DRIFT_SEEK_THRESHOLD_SEC = 2.5
        const val MAX_NDJSON_LINE_CHARS = 16 * 1024
        private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private val random = SecureRandom()

        fun defaultClient(): OkHttpClient = HubHttpClient.newBuilder()
            .cache(null)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS) // ntfy.sh sends keepalives ~45s; 90s detects dead Wi-Fi sockets cleanly
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()

        fun generateRoomCode(): String {
            val part1 = (1..4).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
            val part2 = (1..4).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
            return "GP-$part1-$part2"
        }

        fun normalizeRoomCode(raw: String?): String {
            val cleaned = raw.orEmpty()
                .uppercase()
                .replace(Regex("[^A-Z0-9]"), "")
                .removePrefix("GP")
            // Require full 8-character entropy (32^8 = 1.1T rooms) so public ntfy topics cannot be guessed
            if (cleaned.length < 8) return ""
            val trimmed = cleaned.take(8)
            return "GP-${trimmed.substring(0, 4)}-${trimmed.substring(4)}"
        }

        fun normalizeRelayBase(raw: String?): String {
            val trimmed = raw.orEmpty().trim().trimEnd('/')
            return if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
                trimmed
            } else {
                DEFAULT_RELAY_BASE
            }
        }

        fun buildTopicName(roomCode: String): String {
            val slug = normalizeRoomCode(roomCode).lowercase().replace("-", "")
            return "glassplayer-party-$slug"
        }

        fun buildPublishUrl(relayBase: String, roomCode: String): String =
            "${normalizeRelayBase(relayBase)}/${buildTopicName(roomCode)}"

        fun buildSubscribeUrl(relayBase: String, roomCode: String, since: String? = null): String {
            val baseUrl = "${normalizeRelayBase(relayBase)}/${buildTopicName(roomCode)}/json"
            val cursor = since?.trim().orEmpty()
            return if (cursor.isEmpty()) {
                baseUrl
            } else {
                "$baseUrl?since=${URLEncoder.encode(cursor, StandardCharsets.UTF_8.name())}"
            }
        }

        fun shouldApplyRemoteSeek(localPosSec: Double, remotePosSec: Double): Boolean =
            remotePosSec >= 0.0 && abs(localPosSec - remotePosSec) >= DRIFT_SEEK_THRESHOLD_SEC

        /**
         * Reads a single `\n`-delimited NDJSON line from [reader], capped at [maxChars].
         * Returns `null` on EOF, or throws [IOException] if a frame exceeds [maxChars]
         * so the caller drops the stream and reconnects instead of risking OOM.
         */
        internal fun readBoundedLine(
            reader: Reader,
            maxChars: Int = MAX_NDJSON_LINE_CHARS
        ): String? {
            val sb = StringBuilder(256)
            while (true) {
                val ch = reader.read()
                if (ch == -1) {
                    return if (sb.isEmpty()) null else sb.toString()
                }
                if (ch == '\n'.code) {
                    if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') {
                        sb.setLength(sb.length - 1)
                    }
                    return sb.toString()
                }
                if (sb.length >= maxChars) {
                    throw IOException("WatchParty NDJSON line exceeded $maxChars chars")
                }
                sb.append(ch.toChar())
            }
        }

        fun parseNtfyStreamLine(line: String): WatchPartyEvent? = runCatching {
            if (line.isBlank()) return null
            val wrapper = JSONObject(line)
            if (wrapper.optString("event") != "message") return null
            val msgText = wrapper.optString("message").takeIf { it.startsWith("{") } ?: return null
            val body = JSONObject(msgText)
            val action = body.optString("action").trim().lowercase()
            if (action !in setOf("play", "pause", "seek", "open", "join", "leave")) return null
            val rawPos = body.optDouble("pos", 0.0)
            val safePos = if (rawPos.isFinite() && rawPos >= 0.0) rawPos else 0.0
            val rawType = body.optString("mediaType", "movie").trim().lowercase()
            WatchPartyEvent(
                action = action,
                positionSec = safePos,
                title = body.optString("title", "").take(80),
                tmdbId = body.optInt("tmdbId", 0).coerceAtLeast(0),
                mediaType = if (rawType == "tv") "tv" else "movie",
                senderId = body.optString("sender", "").take(32),
                timestampMs = body.optLong("ts", System.currentTimeMillis())
            )
        }.getOrNull()

        /** Returns the ntfy resume cursor (message id, else unix seconds) for a streamed message line. */
        internal fun extractNtfySinceCursor(line: String): String? {
            if (line.isBlank()) return null
            return runCatching {
                val wrapper = JSONObject(line)
                if (wrapper.optString("event") != "message") {
                    null
                } else {
                    wrapper.optString("id").trim().takeIf { it.isNotEmpty() }
                        ?: wrapper.optLong("time", 0L).takeIf { it > 0L }?.toString()
                }
            }.getOrNull()
        }
    }
}
