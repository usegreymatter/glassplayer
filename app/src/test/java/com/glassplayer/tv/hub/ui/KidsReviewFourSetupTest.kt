package com.glassplayer.tv.hub.ui

import android.os.Looper
import com.glassplayer.tv.StandaloneViewerGate
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.AppUpdateChecker
import com.glassplayer.tv.hub.data.AppUpdateInfo
import com.glassplayer.tv.hub.data.DeviceSettingGate
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.SecureKeyStore
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.buffer
import okio.source
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Phone setup writes and pages across a Kids change, and update downloads across a cancelled attempt. */
@RunWith(RobolectricTestRunner::class)
class KidsReviewFourSetupTest {

    private val opened = mutableListOf<HubViewModel>()
    private val servers = mutableListOf<LanConfigServer>()
    private val clients = Executors.newCachedThreadPool()
    private lateinit var originalLocale: Locale
    private val rdKey = "ABCDEFGHIJ0123456789ABCDEFGHIJ"
    private val backup = """{"schema":"glassplayer-setup-v1","preferredSubtitleLang":"ar"}"""

    @Before fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        FakeAndroidKeyStore.install()
    }

    @After fun tearDown() {
        servers.forEach { it.stop() }
        opened.forEach { it.close() }
        clients.shutdownNow()
        FakeAndroidKeyStore.uninstall()
        Locale.setDefault(originalLocale)
    }

    private fun pumpUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
    }

    private fun viewModel(): HubViewModel = HubViewModel(RuntimeEnvironment.getApplication()).also { vm ->
        opened += vm
        vm.keyStore.setPreferredSubtitleLang("off")
        pumpUntil { vm.lanConfigServer?.isRunning == true }
    }

    private fun HubViewModel.toggleKids() {
        assertTrue(toggleProfileKidsMode(activeProfile.value.id))
    }

    private fun HubViewModel.kidsAndBack() {
        toggleKids()
        toggleKids()
    }

    private class Reply(val status: Int, val body: String)

    /** With [meanwhile], the body is held back until the request is stamped and [meanwhile] has run. */
    private fun LanConfigServer.send(
        method: String,
        path: String,
        body: String = "",
        language: String = "en",
        meanwhile: (() -> Unit)? = null
    ): Reply {
        val bytes = body.toByteArray()
        val type = if (body.startsWith("{")) "application/json" else "application/x-www-form-urlencoded"
        val head = "$method $path HTTP/1.1\r\nHost: 127.0.0.1:$boundPort\r\nAccept-Language: $language\r\n" +
            "x-glassplayer-token: $sessionToken\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\n\r\n"
        return Socket(InetAddress.getLoopbackAddress(), boundPort).use { socket ->
            val out = socket.getOutputStream()
            val stamped = CountDownLatch(1)
            if (meanwhile != null) onStamped = { stamped.countDown() }
            out.write(head.toByteArray())
            out.flush()
            if (meanwhile != null) {
                assertTrue(stamped.await(10, TimeUnit.SECONDS))
                onStamped = null
                meanwhile()
            }
            out.write(bytes)
            out.flush()
            val answer = clients.submit(Callable { socket.getInputStream().readBytes().toString(Charsets.UTF_8) })
            pumpUntil { answer.isDone }
            val text = answer.get()
            Reply(text.substringAfter(' ').substringBefore(' ').toInt(), text.substringAfter("\r\n\r\n"))
        }
    }

    private fun HubViewModel.saveArabic(meanwhile: (() -> Unit)? = null): Reply {
        val body = "revision=${keyStore.getConfigRevision()}&preferred_sub_lang=ar"
        return lanConfigServer!!.send("POST", "/save", body, meanwhile = meanwhile)
    }

    @Test fun aSaveHeldWhileKidsCameAndWentWritesNothingButAFreshOneWorks() {
        val vm = viewModel()
        assertNotEquals(200, vm.saveArabic { vm.kidsAndBack() }.status)
        assertEquals("off", vm.keyStore.getPreferredSubtitleLang())

        assertEquals(200, vm.saveArabic().status)
        assertEquals("ar", vm.keyStore.getPreferredSubtitleLang())
    }

    @Test fun aSaveStartedUnderKidsWritesNothingOnceAnAdultIsBack() {
        val vm = viewModel()
        vm.toggleKids()
        assertNotEquals(200, vm.saveArabic { vm.toggleKids() }.status)
        assertEquals("off", vm.keyStore.getPreferredSubtitleLang())
    }

    @Test fun aKeyHeldWhileKidsCameAndWentIsNotStored() {
        val vm = viewModel()
        val reply = vm.lanConfigServer!!.send("POST", "/connect", "value=$rdKey") { vm.kidsAndBack() }
        assertNotEquals(200, reply.status)
        assertNull(vm.keyStore.getCredentials().rdAccessToken)
    }

    @Test fun aRestoreHeldWhileKidsCameAndWentWritesNothing() {
        val vm = viewModel()
        val reply = vm.lanConfigServer!!.send("POST", "/api/import-setup", backup) { vm.kidsAndBack() }
        assertNotEquals(200, reply.status)
        assertEquals("off", vm.keyStore.getPreferredSubtitleLang())
    }

    private fun standalone(gate: StandaloneViewerGate, store: SecureKeyStore): LanConfigServer =
        LanConfigServer(keyStore = store, port = 0, viewer = gate).also {
            servers += it
            it.start()
        }

    @Test fun standaloneKidsEnteredBetweenTheViewerReadAndTheWriteStoresNothing() {
        val store = SecureKeyStore(RuntimeEnvironment.getApplication())
        var kids = false
        val armed = AtomicBoolean(false)
        // The PIN lock is read after the Kids flag, so entering Kids here lands between check and write.
        val gate = StandaloneViewerGate({ kids }, {
            if (armed.getAndSet(false)) {
                kids = true
                DeviceSettingGate.PROCESS.enteredKids()
            }
            false
        })
        val server = standalone(gate, store)
        val reply = server.send("POST", "/connect", "value=$rdKey") { armed.set(true) }
        assertNotEquals(200, reply.status)
        assertNull(store.getCredentials().rdAccessToken)
    }

    @Test fun standaloneAdultStillConnects() {
        val store = SecureKeyStore(RuntimeEnvironment.getApplication())
        val server = standalone(StandaloneViewerGate({ false }, { false }), store)
        assertEquals(200, server.send("POST", "/connect", "value=$rdKey").status)
        assertEquals(rdKey, store.getCredentials().rdAccessToken)
    }

    @Test fun kidsSetupPagesHaveNoControls() {
        val vm = viewModel()
        val server = vm.lanConfigServer!!
        assertTrue(server.send("GET", "/").body.contains("action=\"/connect\""))
        assertTrue(server.send("GET", "/more").body.contains("name=\"rd_api_key\""))

        vm.toggleKids()
        val replies = listOf(
            server.send("GET", "/"),
            server.send("GET", "/more"),
            server.send("POST", "/connect", "value=x")
        )
        for (reply in replies) {
            assertFalse(reply.body.contains("<form"))
            assertFalse(reply.body.contains("<input"))
            assertFalse(reply.body.contains("<button"))
            assertTrue(reply.body.contains("A grown-up is needed"))
        }
        assertTrue(server.send("GET", "/", language = "ar").body.contains("نحتاج إلى شخص بالغ"))
    }

    /** Hands out its first half at once and the rest only after [release]. */
    private class HeldStream(private val first: ByteArray, private val rest: ByteArray) : InputStream() {
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        private var step = 0

        override fun read(): Int = throw UnsupportedOperationException()

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val chunk = when (step) {
                0 -> first
                1 -> {
                    held.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    rest
                }
                else -> return -1
            }
            step++
            chunk.copyInto(b, off)
            return chunk.size
        }
    }

    private fun checkerOver(vararg streams: HeldStream): AppUpdateChecker {
        val queue = ConcurrentLinkedQueue(streams.toList())
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val stream = queue.remove()
            val body = object : ResponseBody() {
                private val buffered = stream.source().buffer()
                override fun contentType(): MediaType? = null
                override fun contentLength() = -1L
                override fun source() = buffered
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body).build()
        }.build()
        return AppUpdateChecker("http://127.0.0.1:1/latest", client)
    }

    @Test fun aSecondUpdateAttemptRequestsNothingWhileTheCancelledOneStillRuns() {
        val requests = AtomicInteger()
        val release = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests.incrementAndGet()
            check(release.await(10, TimeUnit.SECONDS))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("not an apk".toResponseBody()).build()
        }.build()
        val vm = viewModel()
        HubViewModel::class.java.getDeclaredField("updateChecker").apply { isAccessible = true }
            .set(vm, AppUpdateChecker(httpClient = client))
        val info = AppUpdateInfo(
            versionTag = "v99.0",
            versionName = "99.0",
            apkDownloadUrl = "https://github.com/usegreymatter/glassplayer/releases/download/v99.0/app.apk",
            releaseNotes = ""
        )
        fun install() {
            vm._availableUpdate.value = info
            vm.downloadAndInstallUpdate(RuntimeEnvironment.getApplication())
        }
        try {
            install()
            val first = vm.updateDownloadJob!!
            pumpUntil { requests.get() == 1 }
            vm.stopDeviceSettingWork()
            install()
            val second = vm.updateDownloadJob!!
            assertNotEquals(first, second)
            val window = System.nanoTime() + 300_000_000L
            pumpUntil { System.nanoTime() > window }
            assertEquals(1, requests.get())

            release.countDown()
            pumpUntil { first.isCompleted && second.isCompleted }
            assertEquals(2, requests.get())
        } finally {
            release.countDown()
        }
    }

    @Test fun aCancelledDownloadNeverTouchesTheNextAttemptsFiles() {
        val dir = Files.createTempDirectory("updates").toFile()
        val dest = File(dir, "glassplayer-9.0.0.apk")
        val old = HeldStream("aaaa".toByteArray(), "AAAA".toByteArray())
        val new = HeldStream("bbbb".toByteArray(), "BBBB".toByteArray())
        val checker = checkerOver(old, new)
        val url = "http://127.0.0.1:1/app.apk"
        try {
            runBlocking {
                val cancelled = launch(Dispatchers.IO) { checker.downloadApk(url, dest) }
                assertTrue(old.held.await(10, TimeUnit.SECONDS))
                cancelled.cancel()
                val next = async(Dispatchers.IO) { checker.downloadApk(url, dest) }
                assertTrue(new.held.await(10, TimeUnit.SECONDS))
                old.release.countDown()
                cancelled.join()
                assertFalse("the cancelled attempt published a file", dest.exists())
                new.release.countDown()
                assertTrue(next.await().isSuccess)
            }
            assertEquals("bbbbBBBB", dest.readText())
            assertEquals(listOf(dest.name), dir.list()!!.toList())
        } finally {
            dir.deleteRecursively()
        }
    }
}
