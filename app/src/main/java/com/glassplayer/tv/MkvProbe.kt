package com.glassplayer.tv

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Media3's Matroska extractor drops chapters and the segment title. This probe reads them with at
 * most two small ranged reads (head + SeekHead target), so Skip Intro/Credits and the Chapters sheet
 * work on the Media3 engine too. Blocking: call from an IO thread. Returns null for non-Matroska input.
 */
object MkvProbe {
    data class Result(val title: String?, val chapters: List<MediaChapter>, val httpFilename: String? = null)

    private const val TAG = "GlassPlayerMkvProbe"
    private const val HEAD_BYTES = 1 shl 20 // 1 MiB covers EBML header, SeekHead, Info and usually Chapters
    private const val TAIL_BYTES = 256 * 1024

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

    private class Element(val id: Long, val dataStart: Int, val size: Long) {
        val end: Long get() = if (size < 0) Long.MAX_VALUE else dataStart + size
    }

    fun probe(context: Context, url: String): Result? {
        return try {
            var filename: String? = null
            val head = read(context, url, 0, HEAD_BYTES) { filename = it } ?: return null
            val parsed = if (readId(head, 0)?.first == ID_EBML) parse(context, url, head) else null
            parsed?.copy(httpFilename = filename) ?: filename?.let { Result(null, emptyList(), it) }
        } catch (e: Exception) {
            Log.w(TAG, "probe failed: ${e.javaClass.simpleName}")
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

    private fun parse(context: Context, url: String, head: ByteArray): Result? {
        val ebml = element(head, 0) ?: return null
        val segment = element(head, ebml.end.toInt()) ?: return null
        if (segment.id != ID_SEGMENT) return null
        val segStart = segment.dataStart.toLong()

        var title: String? = null
        var chapters: List<MediaChapter>? = null
        var chaptersPos: Long? = null
        var infoPos: Long? = null

        var pos = segment.dataStart
        while (pos < head.size) {
            val el = element(head, pos) ?: break
            if (el.id == ID_CLUSTER) break
            val complete = el.end <= head.size
            when (el.id) {
                ID_SEEKHEAD -> if (complete) {
                    children(head, el) { seek ->
                        if (seek.id != ID_SEEK) return@children
                        var target = -1L
                        var where = -1L
                        children(head, seek) { f ->
                            when (f.id) {
                                ID_SEEK_ID -> target = uint(head, f)
                                ID_SEEK_POS -> where = uint(head, f)
                            }
                        }
                        if (target == ID_CHAPTERS && where >= 0) chaptersPos = segStart + where
                        if (target == ID_INFO && where >= 0) infoPos = segStart + where
                    }
                }
                ID_INFO -> if (complete) title = parseTitle(head, el)
                ID_CHAPTERS -> if (complete) chapters = parseChapters(head, el)
            }
            if (el.size < 0) break
            pos = el.end.toInt()
        }

        if (chapters == null) chaptersPos?.let { p ->
            remoteElement(context, url, p, ID_CHAPTERS)?.let { (buf, el) -> chapters = parseChapters(buf, el) }
        }
        if (title == null) infoPos?.let { p ->
            remoteElement(context, url, p, ID_INFO)?.let { (buf, el) -> title = parseTitle(buf, el) }
        }
        Log.i(TAG, "probe: title='$title' chapters=${chapters?.size ?: 0}")
        return Result(title, chapters.orEmpty())
    }

    private fun remoteElement(context: Context, url: String, offset: Long, expectId: Long): Pair<ByteArray, Element>? {
        val buf = read(context, url, offset, TAIL_BYTES) ?: return null
        val el = element(buf, 0) ?: return null
        return if (el.id == expectId && el.end <= buf.size) buf to el else null
    }

    private fun parseTitle(buf: ByteArray, info: Element): String? {
        var title: String? = null
        children(buf, info) { if (it.id == ID_TITLE) title = utf8(buf, it) }
        return title?.takeIf { it.isNotBlank() }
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
        if (at >= buf.size) return null
        val first = buf[at].toInt() and 0xFF
        val len = Integer.numberOfLeadingZeros(first) - 23
        if (len !in 1..4 || at + len > buf.size) return null
        var v = 0L
        for (i in 0 until len) v = (v shl 8) or (buf[at + i].toLong() and 0xFF)
        return v to len
    }

    /** EBML data size: varint with the marker stripped; all-ones means unknown size (-1). */
    private fun readSize(buf: ByteArray, at: Int): Pair<Long, Int>? {
        if (at >= buf.size) return null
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

    private fun read(context: Context, url: String, offset: Long, length: Int, onFilename: ((String?) -> Unit)? = null): ByteArray? {
        val uri = Uri.parse(url)
        return when (uri.scheme?.lowercase()) {
            "http", "https" -> {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Range", "bytes=$offset-${offset + length - 1}")
                }
                try {
                    val status = conn.responseCode
                    if (status in 200..299) onFilename?.invoke(
                        dispositionFilename(conn.getHeaderField("Content-Disposition"))
                            ?: Uri.parse(conn.url.toString()).lastPathSegment
                    )
                    when (status) {
                        206 -> conn.inputStream.use { readUpTo(it, length) }
                        200 -> if (offset == 0L) conn.inputStream.use { readUpTo(it, length) } else null // no Range support
                        else -> null
                    }
                } finally {
                    conn.disconnect()
                }
            }
            "content", "file", null -> context.contentResolver.openInputStream(uri)?.use { input ->
                var skipped = 0L
                while (skipped < offset) {
                    val s = input.skip(offset - skipped)
                    if (s <= 0) return null
                    skipped += s
                }
                readUpTo(input, length)
            }
            else -> null
        }
    }

    private fun readUpTo(input: InputStream, length: Int): ByteArray {
        val out = ByteArray(length)
        var n = 0
        while (n < length) {
            val r = input.read(out, n, length - n)
            if (r < 0) break
            n += r
        }
        return if (n == length) out else out.copyOf(n)
    }
}
