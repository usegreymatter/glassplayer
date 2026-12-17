package com.glassplayer.tv

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Media3's Matroska extractor drops chapters and the segment title. This probe reads them with at
 * a few small ranged reads (64 KiB head, then one SeekHead-targeted read per missing Chapters/Info/Tracks
 * element, each with at most one continuation read, plus at most one 192 KiB head continuation: typically 1-4
 * requests, worst case 14), so Skip Intro/Credits and the Chapters sheet work on the Media3 engine too. Blocking: call from an IO thread. Returns null for non-Matroska input.
 */
object MkvProbe {
    data class Result(
        val title: String?,
        val chapters: List<MediaChapter>,
        val httpFilename: String? = null,
        /** Video TrackEntry DefaultDuration (ns per frame) keyed by TrackNumber (= Media3 Format.id); absent = undeclared. */
        val videoDefaultDurationsNs: Map<Long, Long> = emptyMap()
    )

    private const val TAG = "GlassPlayerMkvProbe"
    internal const val HEAD_BYTES = 64 * 1024 // 64 KiB initial probe (93.75% smaller than 1 MiB)
    internal const val TARGETED_BYTES = 64 * 1024 // 64 KiB targeted SeekHead range read
    internal const val FALLBACK_HEAD_BYTES = 256 * 1024 // 256 KiB max fallback if header exceeds 64 KiB without SeekHead
    private val NON_MKV_EXTENSIONS = setOf("mp4", "m4v", "mov", "avi", "ts", "m2ts", "m3u8", "mpd")

    private const val ID_EBML = 0x1A45DFA3L
    private const val ID_SEGMENT = 0x18538067L
    private const val ID_SEEKHEAD = 0x114D9B74L
    private const val ID_SEEK = 0x4DBBL
    private const val ID_SEEK_ID = 0x53ABL
    private const val ID_SEEK_POS = 0x53ACL
    private const val ID_INFO = 0x1549A966L
    private const val ID_TITLE = 0x7BA9L
    private const val ID_CHAPTERS = 0x1043A770L
    private const val ID_EDITION = 0x45B9L
    private const val ID_ATOM = 0xB6L
    private const val ID_TIME_START = 0x91L
    private const val ID_HIDDEN = 0x98L
    private const val ID_DISPLAY = 0x80L
    private const val ID_STRING = 0x85L
    private const val ID_CLUSTER = 0x1F43B675L
    private const val ID_TRACKS = 0x1654AE6BL
    private const val ID_TRACK_ENTRY = 0xAEL
    private const val ID_TRACK_NUMBER = 0xD7L
    private const val ID_TRACK_TYPE = 0x83L
    private const val ID_DEFAULT_DURATION = 0x23E383L
    private const val TRACK_TYPE_VIDEO = 1L

    private class Element(val id: Long, val dataStart: Int, val size: Long) {
        val end: Long get() = if (size < 0) Long.MAX_VALUE else dataStart + size
    }

    fun probe(context: Context?, url: String): Result? {
        return try {
            val ext = url.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase()
            if (ext in NON_MKV_EXTENSIONS) {
                val filename = probeFilenameOnly(url)
                return filename?.let { Result(null, emptyList(), it) }
            }
            var filename: String? = null
            val head = read(context, url, 0, HEAD_BYTES, requireEbmlMagic = true) { filename = it }
            val parsed = if (head != null && readId(head, 0)?.first == ID_EBML) parse(context, url, head) else null
            parsed?.copy(httpFilename = filename) ?: filename?.let { Result(null, emptyList(), it) }
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "probe failed: ${e.javaClass.simpleName}") }
            null
        }
    }

    /** Lightweight HEAD-only lookup for Content-Disposition / final redirect filename (zero body download). */
    fun probeFilenameOnly(url: String): String? {
        val scheme = urlScheme(url)
        if (scheme != "http" && scheme != "https") return null
        return try {
            var currentUrl = url
            var redirects = 0
            while (redirects <= 5) {
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "HEAD"
                    connectTimeout = 5_000
                    readTimeout = 5_000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", USER_AGENT)
                }
                var nextUrl: String? = null
                try {
                    val status = conn.responseCode
                    if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                        val loc = conn.getHeaderField("Location")
                        if (!loc.isNullOrBlank() && redirects < 5) {
                            val resolved = URL(URL(currentUrl), loc)
                            val proto = resolved.protocol.lowercase()
                            if (proto == "http" || proto == "https") nextUrl = resolved.toString()
                        }
                    } else if (status in 200..299) {
                        return dispositionFilename(conn.getHeaderField("Content-Disposition"))
                            ?: urlLastPathSegment(conn.url.toString())
                    } else {
                        return null
                    }
                } finally {
                    conn.disconnect()
                }
                if (nextUrl != null) {
                    currentUrl = nextUrl
                    redirects++
                } else {
                    break
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    internal fun dispositionFilename(header: String?): String? {
        if (header == null) return null
        val params = Regex(""";\s*(filename\*?)\s*=\s*(?:"((?:\\.|[^"\\])*)"|([^;]*))""", RegexOption.IGNORE_CASE)
            .findAll(header).associate { match ->
                match.groupValues[1].lowercase() to (match.groups[2]?.value ?: match.groupValues[3].trim())
            }
        val parts = params["filename*"]?.split('\'', limit = 3)
        val extended = parts?.takeIf { it.size == 3 }?.let {
            runCatching { java.net.URLDecoder.decode(it[2].replace("+", "%2B"), it[0]) }.getOrNull()
        }
        return (extended?.takeIf { it.isNotBlank() } ?: params["filename"])
            ?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf { it.isNotBlank() }
    }

    private fun parse(context: Context?, url: String, head: ByteArray): Result? {
        val ebml = element(head, 0) ?: return null
        if (ebml.size < 0 || ebml.end > head.size) return null
        val segment = element(head, ebml.end.toInt()) ?: return null
        if (segment.id != ID_SEGMENT) return null
        val segStart = segment.dataStart.toLong()

        var title: String? = null
        var chapters: List<MediaChapter>? = null
        var chaptersPos: Long? = null
        var infoPos: Long? = null
        var tracksPos: Long? = null
        var videoDurations: Map<Long, Long>? = null
        var hitCluster = false
        var truncatedBeforeCluster = false

        fun scanBuffer(buf: ByteArray) {
            hitCluster = false
            truncatedBeforeCluster = false
            var pos = segment.dataStart
            while (pos < buf.size) {
                val el = element(buf, pos)
                if (el == null) {
                    truncatedBeforeCluster = true
                    break
                }
                if (el.id == ID_CLUSTER) {
                    hitCluster = true
                    break
                }
                val complete = el.end <= buf.size
                when (el.id) {
                    ID_SEEKHEAD -> if (complete) {
                        children(buf, el) { seek ->
                            if (seek.id != ID_SEEK) return@children
                            var target = -1L
                            var where = -1L
                            children(buf, seek) { f ->
                                when (f.id) {
                                    ID_SEEK_ID -> target = uint(buf, f)
                                    ID_SEEK_POS -> where = uint(buf, f)
                                }
                            }
                            if (target == ID_CHAPTERS && where >= 0) chaptersPos = segStart + where
                            if (target == ID_INFO && where >= 0) infoPos = segStart + where
                            if (target == ID_TRACKS && where >= 0) tracksPos = segStart + where
                        }
                    }
                    ID_INFO -> if (complete && title == null) title = parseTitle(buf, el)
                    ID_CHAPTERS -> if (complete && chapters == null) chapters = parseChapters(buf, el)
                    ID_TRACKS -> if (complete && videoDurations == null) videoDurations = parseVideoDefaultDurations(buf, el)
                }
                if (el.size < 0 || el.end > buf.size) {
                    truncatedBeforeCluster = true
                    break
                }
                pos = el.end.toInt()
            }
        }

        scanBuffer(head)

        // If Chapters or Info were not in the first 64 KiB, use targeted 64 KiB SeekHead offsets first.
        if (chapters == null) chaptersPos?.let { p ->
            remoteElement(context, url, p, ID_CHAPTERS)?.let { (buf, el) -> chapters = parseChapters(buf, el) }
        }
        if (title == null) infoPos?.let { p ->
            remoteElement(context, url, p, ID_INFO)?.let { (buf, el) -> title = parseTitle(buf, el) }
        }

        // Fallback: if we were truncated before the first Cluster and still lack Chapters/Info without
        // a SeekHead pointer, fetch only the remaining continuation up to FALLBACK_HEAD_BYTES (256 KiB max).
        if (videoDurations == null) tracksPos?.let { p ->
            remoteElement(context, url, p, ID_TRACKS)?.let { (buf, el) -> videoDurations = parseVideoDefaultDurations(buf, el) }
        }
        val needsMoreHead = (chapters == null && chaptersPos == null) || (title == null && infoPos == null) ||
            (videoDurations == null && tracksPos == null)
        if (needsMoreHead && !hitCluster && truncatedBeforeCluster && head.size == HEAD_BYTES) {
            val extra = read(context, url, HEAD_BYTES.toLong(), FALLBACK_HEAD_BYTES - HEAD_BYTES)
            if (extra != null && extra.isNotEmpty()) {
                val combined = ByteArray(head.size + extra.size)
                System.arraycopy(head, 0, combined, 0, head.size)
                System.arraycopy(extra, 0, combined, head.size, extra.size)
                scanBuffer(combined)
                if (chapters == null) chaptersPos?.let { p ->
                    remoteElement(context, url, p, ID_CHAPTERS)?.let { (buf, el) -> chapters = parseChapters(buf, el) }
                }
                if (title == null) infoPos?.let { p ->
                    remoteElement(context, url, p, ID_INFO)?.let { (buf, el) -> title = parseTitle(buf, el) }
                }
                if (videoDurations == null) tracksPos?.let { p ->
                    remoteElement(context, url, p, ID_TRACKS)?.let { (buf, el) -> videoDurations = parseVideoDefaultDurations(buf, el) }
                }
            }
        }

        runCatching { Log.i(TAG, "probe: title='$title' chapters=${chapters?.size ?: 0}") }
        return Result(title, chapters.orEmpty(), videoDefaultDurationsNs = videoDurations.orEmpty())
    }

    private fun remoteElement(context: Context?, url: String, offset: Long, expectId: Long): Pair<ByteArray, Element>? {
        val buf = read(context, url, offset, TARGETED_BYTES) ?: return null
        val el = element(buf, 0) ?: return null
        if (el.id != expectId || el.size < 0) return null
        if (el.end <= buf.size) return buf to el
        // Element is larger than 64 KiB; fetch only the remaining bytes up to FALLBACK_HEAD_BYTES.
        val needed = el.end.toInt()
        if (needed > FALLBACK_HEAD_BYTES) return null
        val tail = read(context, url, offset + buf.size, needed - buf.size) ?: return null
        val combined = ByteArray(buf.size + tail.size)
        System.arraycopy(buf, 0, combined, 0, buf.size)
        System.arraycopy(tail, 0, combined, buf.size, tail.size)
        return if (el.end <= combined.size) combined to el else null
    }

    private fun parseTitle(buf: ByteArray, info: Element): String? {
        var title: String? = null
        children(buf, info) { if (it.id == ID_TITLE) title = utf8(buf, it) }
        return title?.takeIf { it.isNotBlank() }
    }

    /** Parses a complete Tracks element starting at offset 0 of [buf] (test seam); empty when malformed. */
    internal fun videoDefaultDurationsOf(buf: ByteArray): Map<Long, Long> {
        val el = element(buf, 0) ?: return emptyMap()
        if (el.id != ID_TRACKS || el.size < 0 || el.end > buf.size) return emptyMap()
        return parseVideoDefaultDurations(buf, el)
    }

    /** TrackNumber -> DefaultDuration (ns) of every VIDEO TrackEntry that declares one. */
    private fun parseVideoDefaultDurations(buf: ByteArray, tracks: Element): Map<Long, Long> {
        val out = linkedMapOf<Long, Long>()
        children(buf, tracks) { entry ->
            if (entry.id != ID_TRACK_ENTRY) return@children
            var number = -1L
            var type = -1L
            var durationNs = -1L
            children(buf, entry) { f ->
                when (f.id) {
                    ID_TRACK_NUMBER -> number = uint(buf, f)
                    ID_TRACK_TYPE -> type = uint(buf, f)
                    ID_DEFAULT_DURATION -> durationNs = uint(buf, f)
                }
            }
            if (type == TRACK_TYPE_VIDEO && number >= 0 && durationNs > 0) out[number] = durationNs
        }
        return out
    }

    private fun parseChapters(buf: ByteArray, chaptersEl: Element): List<MediaChapter> {
        val out = mutableListOf<MediaChapter>()
        var editionDone = false
        children(buf, chaptersEl) { edition ->
            if (edition.id != ID_EDITION || editionDone) return@children
            editionDone = true // first edition only, matching mpv's default edition
            children(buf, edition) { atom ->
                if (atom.id != ID_ATOM) return@children
                var startNs = -1L
                var hidden = false
                var name: String? = null
                children(buf, atom) { f ->
                    when (f.id) {
                        ID_TIME_START -> startNs = uint(buf, f)
                        ID_HIDDEN -> hidden = uint(buf, f) != 0L
                        ID_DISPLAY -> if (name == null) children(buf, f) { d -> if (d.id == ID_STRING) name = utf8(buf, d) }
                    }
                }
                if (startNs >= 0 && !hidden) {
                    val idx = out.size
                    out += MediaChapter(idx, name?.takeIf { it.isNotBlank() } ?: "Chapter ${idx + 1}", startNs / 1e9)
                }
            }
        }
        return out.sortedBy { it.timeSec }.mapIndexed { i, c -> c.copy(index = i) }
    }

    private inline fun children(buf: ByteArray, parent: Element, block: (Element) -> Unit) {
        var p = parent.dataStart
        val end = minOf(parent.end, buf.size.toLong()).toInt()
        while (p < end) {
            val child = element(buf, p) ?: return
            if (child.size < 0 || child.end > end) return
            block(child)
            p = child.end.toInt()
        }
    }

    private fun element(buf: ByteArray, at: Int): Element? {
        val (id, idLen) = readId(buf, at) ?: return null
        val (size, sizeLen) = readSize(buf, at + idLen) ?: return null
        return Element(id, at + idLen + sizeLen, size)
    }

    /** EBML element ID: varint with the length marker kept. */
    private fun readId(buf: ByteArray, at: Int): Pair<Long, Int>? {
        if (at < 0 || at >= buf.size) return null
        val first = buf[at].toInt() and 0xFF
        val len = Integer.numberOfLeadingZeros(first) - 23
        if (len !in 1..4 || at + len > buf.size) return null
        var v = 0L
        for (i in 0 until len) v = (v shl 8) or (buf[at + i].toLong() and 0xFF)
        return v to len
    }

    /** EBML data size: varint with the marker stripped; all-ones means unknown size (-1). */
    private fun readSize(buf: ByteArray, at: Int): Pair<Long, Int>? {
        if (at < 0 || at >= buf.size) return null
        val first = buf[at].toInt() and 0xFF
        val len = Integer.numberOfLeadingZeros(first) - 23
        if (len !in 1..8 || at + len > buf.size) return null
        var v = (first and (0xFF ushr len)).toLong()
        var allOnes = v == (0xFF ushr len).toLong()
        for (i in 1 until len) {
            val b = buf[at + i].toLong() and 0xFF
            if (b != 0xFFL) allOnes = false
            v = (v shl 8) or b
        }
        return (if (allOnes) -1L else v) to len
    }

    private fun uint(buf: ByteArray, el: Element): Long {
        var v = 0L
        for (i in 0 until el.size.toInt().coerceAtMost(8)) v = (v shl 8) or (buf[el.dataStart + i].toLong() and 0xFF)
        return v
    }

    private fun utf8(buf: ByteArray, el: Element): String =
        String(buf, el.dataStart, el.size.toInt(), Charsets.UTF_8).trimEnd('\u0000')

    private fun read(
        context: Context?,
        url: String,
        offset: Long,
        length: Int,
        requireEbmlMagic: Boolean = false,
        onFilename: ((String?) -> Unit)? = null
    ): ByteArray? {
        return when (urlScheme(url)) {
            "http", "https" -> {
                var currentUrl = url
                var redirects = 0
                var result: ByteArray? = null
                while (redirects <= 5) {
                    val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10_000
                        readTimeout = 10_000
                        instanceFollowRedirects = false
                        setRequestProperty("User-Agent", USER_AGENT)
                        setRequestProperty("Range", "bytes=$offset-${offset + length - 1}")
                    }
                    var nextUrl: String? = null
                    try {
                        val status = conn.responseCode
                        if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                            val loc = conn.getHeaderField("Location")
                            if (!loc.isNullOrBlank() && redirects < 5) {
                                val resolved = URL(URL(currentUrl), loc)
                                val scheme = resolved.protocol.lowercase()
                                if (scheme == "http" || scheme == "https") {
                                    nextUrl = resolved.toString()
                                }
                            }
                        } else {
                            if (status in 200..299) onFilename?.invoke(
                                dispositionFilename(conn.getHeaderField("Content-Disposition"))
                                    ?: urlLastPathSegment(conn.url.toString())
                            )
                            result = when (status) {
                                206 -> conn.inputStream.use { readUpTo(it, length, requireEbmlMagic && offset == 0L) }
                                200 -> if (offset == 0L) conn.inputStream.use { readUpTo(it, length, requireEbmlMagic) } else null // no Range support
                                else -> null
                            }
                        }
                    } finally {
                        conn.disconnect()
                    }
                    if (nextUrl != null) {
                        currentUrl = nextUrl
                        redirects++
                    } else {
                        break
                    }
                }
                result
            }
            "content", "file", null -> context?.contentResolver?.openInputStream(Uri.parse(url))?.use { input ->
                var skipped = 0L
                while (skipped < offset) {
                    val s = input.skip(offset - skipped)
                    if (s <= 0) return null
                    skipped += s
                }
                readUpTo(input, length, requireEbmlMagic && offset == 0L)
            }
            else -> null
        }
    }

    private fun urlScheme(url: String): String? =
        runCatching { java.net.URI(url).scheme?.lowercase() }.getOrNull()
            ?: url.substringBefore(':', "").lowercase().takeIf { it.isNotEmpty() && !it.contains('/') }

    private fun urlLastPathSegment(url: String): String? =
        runCatching {
            val raw = URL(url).path.substringAfterLast('/').takeIf { it.isNotBlank() } ?: return@runCatching null
            java.net.URLDecoder.decode(raw, "UTF-8")
        }.getOrNull()

    private fun readUpTo(input: InputStream, length: Int, requireEbmlMagic: Boolean = false): ByteArray? {
        val out = ByteArray(length)
        var n = 0
        if (requireEbmlMagic && length >= 4) {
            while (n < 4) {
                val r = input.read(out, n, 4 - n)
                if (r < 0) return null
                n += r
            }
            val magic = ((out[0].toLong() and 0xFF) shl 24) or
                ((out[1].toLong() and 0xFF) shl 16) or
                ((out[2].toLong() and 0xFF) shl 8) or
                (out[3].toLong() and 0xFF)
            if (magic != ID_EBML) return null
        }
        while (n < length) {
            val r = input.read(out, n, length - n)
            if (r < 0) break
            n += r
        }
        return if (n == length) out else out.copyOf(n)
    }
}
