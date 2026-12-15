package com.glassplayer.tv.hub.data

import okhttp3.OkHttpClient
import okhttp3.Request
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Computes the official 64-bit OpenSubtitles MovieHash (`fileSize + sum(first 64KB LE uint64) +
 * sum(last 64KB LE uint64)` as 16-char lowercase hex) over HTTP Range requests (only 128 KB total)
 * so OpenSubtitles returns frame-exact subtitle matches for the exact video release being played.
 */
object OpenSubtitlesMovieHasher {

    const val HASH_CHUNK_BYTES = 65_536
    private const val RANGE_TIMEOUT_MS = 2_500L

    private val rangeClient: OkHttpClient by lazy {
        HubHttpClient.shared.newBuilder()
            .callTimeout(RANGE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .connectTimeout(1_800L, TimeUnit.MILLISECONDS)
            .readTimeout(2_000L, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /**
     * Pure 64-bit OpenSubtitles MovieHash computation from file size + first/last 64 KB chunks.
     * Returns `null` if [fileSize] < 64 KB or either chunk is shorter than 64 KB.
     */
    fun computeFromChunks(fileSize: Long, head64k: ByteArray, tail64k: ByteArray): String? {
        if (fileSize < HASH_CHUNK_BYTES.toLong()) return null
        if (head64k.size < HASH_CHUNK_BYTES || tail64k.size < HASH_CHUNK_BYTES) return null

        var hash = fileSize
        val headBuf = ByteBuffer.wrap(head64k, 0, HASH_CHUNK_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val tailBuf = ByteBuffer.wrap(tail64k, 0, HASH_CHUNK_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val count = HASH_CHUNK_BYTES / 8
        for (i in 0 until count) {
            hash += headBuf.long
            hash += tailBuf.long
        }
        return String.format(Locale.US, "%016x", hash)
    }

    /**
     * Fetches the first 64 KB and last 64 KB of an HTTP(S) video stream via `Range` headers
     * and returns its 16-char OpenSubtitles MovieHash, or `null` on timeout/unsupported server.
     */
    fun computeForHttpStream(
        streamUrl: String,
        client: OkHttpClient = rangeClient
    ): String? {
        val trimmed = streamUrl.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        return try {
            val headReq = Request.Builder()
                .url(trimmed)
                .get()
                .header("Range", "bytes=0-${HASH_CHUNK_BYTES - 1}")
                .header("User-Agent", "GlassPlayerTV/1.0")
                .build()
            var totalSize: Long? = null
            var headBytes: ByteArray? = null
            client.newCall(headReq).execute().use { resp ->
                if (!resp.isSuccessful) return null
                totalSize = DirectStreamProber.parseTotalLengthBytes(
                    resp.header("Content-Range"),
                    resp.body?.contentLength() ?: -1L
                )
                val raw = resp.body?.bytes() ?: return null
                if (raw.size < HASH_CHUNK_BYTES) return null
                headBytes = raw
            }
            val size = totalSize ?: return null
            val head = headBytes ?: return null
            if (size < HASH_CHUNK_BYTES.toLong() * 2L) return null

            val tailStart = size - HASH_CHUNK_BYTES.toLong()
            val tailReq = Request.Builder()
                .url(trimmed)
                .get()
                .header("Range", "bytes=$tailStart-${size - 1L}")
                .header("User-Agent", "GlassPlayerTV/1.0")
                .build()
            val tailBytes = client.newCall(tailReq).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val raw = resp.body?.bytes() ?: return null
                if (raw.size < HASH_CHUNK_BYTES) return null
                raw
            }
            computeFromChunks(size, head, tailBytes)
        } catch (_: Throwable) {
            null
        }
    }
}
