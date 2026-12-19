package com.glassplayer.tv.hub.data

import java.io.IOException
import java.net.Socket

/**
 * The phone setup server either reads a request completely or refuses it. A line or body it cannot hold
 * is never cut short and acted on: a dropped header (Origin) would skip a check, a clamped body would
 * save half a value.
 */
internal object LanRequestHardening {
    /** Sent on every response: pages hold private settings, differ by language and are never framed. */
    const val RESPONSE_HEADERS = "Cache-Control: no-store\r\n" +
        "Vary: Accept-Language\r\n" +
        "X-Content-Type-Options: nosniff\r\n" +
        "X-Frame-Options: DENY\r\n" +
        "Content-Security-Policy: frame-ancestors 'none'\r\n"

    private const val DRAIN_MAX_BYTES = 256 * 1024
    private const val DRAIN_READ_TIMEOUT_MS = 500
    private const val DRAIN_MAX_NANOS = 1_000_000_000L

    class Refusal(val status: Int, val statusText: String, message: String) : IOException(message)

    fun lineTooLong() = Refusal(431, "Request Header Fields Too Large", "Header line too long")

    fun tooManyHeaders() = Refusal(431, "Request Header Fields Too Large", "Too many headers")

    fun truncatedHeaders() = Refusal(400, "Bad Request", "Bad Request")

    /** Two `Content-Length` lines: which one ends the body is unknown, so neither is trusted. */
    fun repeatedContentLength() = Refusal(400, "Bad Request", "Bad Request")

    /**
     * The number of body bytes to read for a `Content-Length` value; an absent header means none.
     * Throws a 400 [Refusal] for a value that is not plain digits (the body's end is then unknown), and a
     * 413 for a length over [maxBytes], including one too large for a Long.
     */
    fun bodyLength(header: String?, maxBytes: Int): Int {
        if (header == null) return 0
        val value = header.trim()
        if (value.isEmpty() || !value.all { it in '0'..'9' }) throw Refusal(400, "Bad Request", "Bad Request")
        val length = value.toLongOrNull() ?: Long.MAX_VALUE
        if (length > maxBytes) throw Refusal(413, "Payload Too Large", "Request body too large")
        return length.toInt()
    }

    /**
     * Call after a refusal has been written. Closing a socket that still holds unread request bytes resets
     * the connection, and the phone would lose the status. So end our side, then discard a bounded rest.
     */
    fun drainAfterRefusal(socket: Socket) {
        runCatching {
            val input = socket.getInputStream()
            socket.shutdownOutput()
            socket.soTimeout = DRAIN_READ_TIMEOUT_MS
            val sink = ByteArray(4 * 1024)
            val deadline = System.nanoTime() + DRAIN_MAX_NANOS
            var total = 0
            while (total < DRAIN_MAX_BYTES && System.nanoTime() < deadline) {
                val read = input.read(sink)
                if (read < 0) break
                total += read
            }
        }
    }
}
