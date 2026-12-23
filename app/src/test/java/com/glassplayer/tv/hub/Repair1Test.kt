package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.OnlineSubtitleCandidate
import com.glassplayer.tv.hub.data.SubtitleDownloadClient
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A hand-picked subtitle never answers an automatic lookup. */
class Repair1Test {

    @get:Rule
    val folder = TemporaryFolder()

    private fun zipOf(tag: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("sub.srt"))
            zip.write("1\n00:00:01,000 --> 00:00:05,000\nThe $tag subtitle, long enough to be cached.\n".toByteArray())
            zip.closeEntry()
        }
        return bytes.toByteArray()
    }

    @Test
    fun aHandPickedForcedFileDoesNotAnswerAnAutomaticRequest() = runBlocking {
        val requests = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val request = chain.request()
            requests.incrementAndGet()
            val body = when {
                request.url.host == "api.subdl.com" ->
                    """{"status":true,"subtitles":[{"sd_id":"full","lang":"en","url":"/sub/full.zip","release_name":"Film"}]}"""
                        .toByteArray().toResponseBody("application/json".toMediaType())
                else -> zipOf(if (request.url.encodedPath.endsWith("forced.zip")) "forced" else "full")
                    .toResponseBody("application/zip".toMediaType())
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
        }).build()
        val client = SubtitleDownloadClient(
            cacheDir = folder.newFolder("subs"),
            subdlApiKeyProvider = { "key" },
            httpClient = http
        )
        val forced = OnlineSubtitleCandidate(
            "forced", "Film FORCED", "en", "SubDL", "https://dl.subdl.com/sub/forced.zip"
        )
        suspend fun automatic() = client.searchAndDownloadBestSubtitle(imdbId = "tt1", language = "en")!!
        // The automatic lookup must use the very key the hand pick was stored under
        val key = com.glassplayer.tv.hub.data.subtitleCacheKey(imdbId = "tt1")
        val picked = client.downloadCandidate(forced, cacheKey = key)!!
        assertTrue(picked.readText().contains("forced"))

        val auto = automatic()
        assertTrue(auto.readText().contains("full"))

        val spent = requests.get()
        assertEquals(auto, automatic())
        assertEquals(picked, client.downloadCandidate(forced, cacheKey = key))
        assertEquals(spent, requests.get())
    }
}
