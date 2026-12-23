package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.OnlineSubtitleCandidate
import com.glassplayer.tv.hub.data.SubtitleDownloadClient
import com.glassplayer.tv.hub.voice.moveSrt
import com.glassplayer.tv.hub.voice.publishFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** One client's cache cleanup never removes another client's publish in flight. */
class Repair5Test {

    @get:Rule
    val folder = TemporaryFolder()

    private val srt = "1\n00:00:01,000 --> 00:00:05,000\nA subtitle long enough to be cached by the client.\n"

    private fun zip(): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use {
            it.putNextEntry(ZipEntry("sub.srt"))
            it.write(srt.toByteArray())
            it.closeEntry()
        }
        return bytes.toByteArray()
    }

    @Test
    fun cleanupKeepsAnotherClientsActiveTempAndDropsAnAbandonedOne() {
        val dir = folder.newFolder("subs")
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(zip().toResponseBody("application/zip".toMediaType())).build()
        }).build()
        val writer = SubtitleDownloadClient(cacheDir = dir, subdlApiKeyProvider = { "key" }, httpClient = http)
        val cleaner = SubtitleDownloadClient(cacheDir = dir, subdlApiKeyProvider = { null }, httpClient = http)

        val written = CountDownLatch(1)
        val release = CountDownLatch(1)
        writer.filePublisher = { out, write ->
            publishFile(out, move = { source, target, atomic ->
                written.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                moveSrt(source, target, atomic)
            }, write = write)
        }
        val pool = Executors.newSingleThreadExecutor()
        try {
            val download = pool.submit<File?> {
                runBlocking {
                    writer.downloadCandidate(
                        OnlineSubtitleCandidate("1", "Film", "en", "SubDL", "https://dl.subdl.com/sub/1.zip"),
                        cacheKey = "film"
                    )
                }
            }
            assertTrue(written.await(10, TimeUnit.SECONDS))
            val abandoned = File(dir, "srt-abandoned.tmp").apply { writeText("partial") }
            assertTrue(abandoned.setLastModified(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)))

            // A second client's first lookup runs its cleanup on the shared folder.
            runBlocking { cleaner.searchAndDownloadBestSubtitle(imdbId = "tt2", language = "en") }
            assertFalse(abandoned.exists())

            release.countDown()
            assertTrue(download.get(20, TimeUnit.SECONDS)!!.readText() == srt)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }
}
