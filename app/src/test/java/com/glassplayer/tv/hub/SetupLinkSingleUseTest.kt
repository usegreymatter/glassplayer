package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Root cause: the QR token was a reusable bearer token whose TTL slid on every read, so a copied link or
 * cookie stayed valid for as long as anyone kept using it.
 */
class SetupLinkSingleUseTest {

    private class Store : CredentialStore {
        @Volatile var creds = HubCredentials()
        @Volatile var rev = 0L
        @Volatile var onHomeCacheWrite: (() -> Unit)? = null
        override fun getCredentials(): HubCredentials = creds
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun setRdApiKey(apiKey: String) { creds = creds.copy(rdAccessToken = apiKey) }
        override fun getConfigRevision(): Long = rev
        override fun bumpConfigRevision() { rev++ }
        override fun updateFromLanConfig(
            openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
            scraperUrls: List<String>?, watchRegion: String?
        ) {}
        override fun setHomeCacheServerUrl(url: String) {
            onHomeCacheWrite?.invoke()
            creds = creds.copy(homeCacheServerUrl = url)
        }
    }

    private val now = AtomicLong(1_000_000L)
    private val store = Store()
    private val http = OkHttpClient()

    private fun withServer(block: (LanConfigServer) -> Unit) {
        val s = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),keyStore = store, port = 0, clock = { now.get() })
        try {
            s.start()
            block(s)
        } finally {
            s.stop()
        }
    }

    private fun call(
        s: LanConfigServer,
        path: String,
        headers: Map<String, String>,
        body: String? = null,
        type: String = "application/x-www-form-urlencoded"
    ): Pair<Int, String?> {
        val request = Request.Builder().url("http://127.0.0.1:${s.boundPort}$path")
        headers.forEach { (k, v) -> request.header(k, v) }
        if (body != null) request.post(body.toRequestBody(type.toMediaType()))
        return http.newCall(request.build()).execute().use { it.code to it.header("Set-Cookie") }
    }

    private fun token(value: String) = mapOf("X-GlassPlayer-Token" to value)

    private fun import(s: LanConfigServer, headers: Map<String, String>, json: String) =
        call(s, "/api/import-setup", headers, json, "application/json").first

    private val goodImport = """{"schema":"glassplayer-setup-v1","keysIncluded":true,"rdApiKey":"RD_IMPORT"}"""

    @Test
    fun afterASuccessfulSave_theTokenAndItsCookieAreDead() = withServer { s ->
        val scanned = s.sessionToken
        val (scanCode, setCookie) = call(s, "/?token=$scanned", emptyMap())
        assertEquals(200, scanCode)
        assertTrue(setCookie!!.startsWith("gp_session=$scanned;"))
        val cookie = mapOf("Cookie" to "gp_session=$scanned")

        assertEquals(200, call(s, "/save", cookie, "revision=0&rd_api_key=FIRST").first)
        assertNotEquals(scanned, s.sessionToken)
        assertEquals(403, call(s, "/save", cookie, "revision=${store.rev}&rd_api_key=SECOND").first)
        assertEquals(403, call(s, "/save?token=$scanned", emptyMap(), "revision=${store.rev}&rd_api_key=SECOND").first)
        assertEquals(403, call(s, "/api/remote-cmd", cookie, "cmd=play_pause").first)
        assertEquals(401, call(s, "/?token=$scanned", emptyMap()).first)
        assertEquals("FIRST", store.creds.rdAccessToken)
    }

    /** The reply that used the link up renewed its dead cookie for another ten minutes. */
    @Test
    fun theReplyThatSpendsTheLinkDoesNotReissueItsCookie() = withServer { s ->
        val scanned = s.sessionToken
        val cookie = mapOf("Cookie" to "gp_session=$scanned")
        val (rejected, kept) = call(s, "/save", cookie, "revision=99")
        assertEquals(409, rejected)
        assertEquals(null, kept)
        assertTrue(call(s, "/more", cookie).second!!.startsWith("gp_session=$scanned;"))
        val (code, reissued) = call(s, "/save", cookie, "revision=0&rd_api_key=FIRST")
        assertEquals(200, code)
        assertEquals(null, reissued)
    }

    @Test
    fun aRejectedSaveDoesNotConsume() = withServer { s ->
        val scanned = s.sessionToken
        assertEquals(409, call(s, "/save", token(scanned), "revision=99&rd_api_key=STALE").first)
        assertEquals(scanned, s.sessionToken)
        assertEquals(200, call(s, "/save", token(scanned), "revision=0&rd_api_key=GOOD").first)
    }

    @Test
    fun aSaveWithAnIgnoredValueKeepsTheLinkForTheCorrection() = withServer { s ->
        val scanned = s.sessionToken
        val form = "revision=0&scraper_list_present=1&scraper_urls=not%20a%20url"
        assertEquals(200, call(s, "/save", token(scanned), form).first)
        assertEquals(scanned, s.sessionToken)
    }

    @Test
    fun anInvalidImportDoesNotConsume_aValidOneDoes() = withServer { s ->
        val scanned = s.sessionToken
        assertEquals(400, import(s, token(scanned), """{"schema":"wrong"}"""))
        assertEquals(scanned, s.sessionToken)
        assertEquals(200, import(s, token(scanned), goodImport))
        assertEquals(403, import(s, token(scanned), goodImport))
    }

    /** Both pass the first session check; only the one that reaches the write first may apply. */
    @Test
    fun aSubmitWaitingBehindTheWinningOneIsRefused() = withServer { s ->
        val scanned = s.sessionToken
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val first = AtomicBoolean(true)
        store.onHomeCacheWrite = {
            if (first.getAndSet(false)) {
                entered.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        val saveCode = AtomicInteger()
        val importCode = AtomicInteger()
        val save = Thread {
            saveCode.set(call(s, "/save", token(scanned), "revision=0&home_cache_url=http%3A%2F%2Fsave.example%3A1").first)
        }.apply { start() }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val late = Thread { importCode.set(import(s, token(scanned), goodImport)) }.apply { start() }
        Thread.sleep(600) // let the import pass the first check and block on the settings lock
        release.countDown()
        save.join(8_000)
        late.join(8_000)
        assertEquals(200, saveCode.get())
        assertEquals(403, importCode.get())
        assertEquals(null, store.creds.rdAccessToken)
    }

    @Test
    fun theLinkExpiresTenMinutesAfterItWasMinted_howeverOftenItIsRead() = withServer { s ->
        assertEquals(10 * 60_000L, LanConfigServer.SESSION_TTL_MS)
        val scanned = s.sessionToken
        repeat(3) {
            now.addAndGet(3 * 60_000L)
            assertEquals(200, call(s, "/", token(scanned)).first)
        }
        now.addAndGet(61_000L)
        assertEquals(403, call(s, "/save", token(scanned), "revision=0&rd_api_key=LATE").first)
        assertEquals(null, store.creds.rdAccessToken)
    }

    @Test
    fun nearMissTokensAreRefused_andTheCompareIsConstantTime() = withServer { s ->
        val real = s.sessionToken
        for (guess in listOf(real.dropLast(1), real + "0", real.uppercase(), "")) {
            if (guess != real) assertEquals(403, call(s, "/save", token(guess), "revision=0").first)
        }
        val source = listOf("src/main/java", "app/src/main/java")
            .map { java.io.File("$it/com/glassplayer/tv/hub/data/SetupSession.kt") }.first { it.isFile }.readText()
        assertTrue(source.contains("MessageDigest.isEqual("))
        assertFalse(source.contains("candidate == token"))
    }
}
