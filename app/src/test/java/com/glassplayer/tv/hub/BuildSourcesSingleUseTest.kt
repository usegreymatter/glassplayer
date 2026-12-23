package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.LanConnectPages
import com.glassplayer.tv.hub.data.SourceConfig
import com.glassplayer.tv.hub.data.SourceTemplate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Root cause: single use was enforced per route, and /build-sources (a setup submit that writes settings)
 * neither re-checked the link under the settings lock nor spent it.
 */
class BuildSourcesSingleUseTest {

    private class Store : CredentialStore {
        @Volatile var creds = HubCredentials(rdAccessToken = "KEY1", rdTokenExpiresAtMs = Long.MAX_VALUE)
        @Volatile var rev = 0L
        @Volatile var hashes: Set<String> = emptySet()
        @Volatile var onHomeCacheWrite: (() -> Unit)? = null
        @Volatile var onScraperWrite: (() -> Unit)? = null
        override fun getCredentials(): HubCredentials = creds
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun getConfigRevision(): Long = rev
        override fun bumpConfigRevision() { rev++ }
        override fun getAutoSourceHashes(): Set<String> = hashes
        override fun setAutoSourceHashes(hashes: Set<String>) { this.hashes = hashes }
        override fun updateFromLanConfig(
            openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
            scraperUrls: List<String>?, watchRegion: String?
        ) {
            if (scraperUrls != null) {
                onScraperWrite?.invoke()
                creds = creds.copy(scraperBaseUrls = scraperUrls)
            }
        }
        override fun setHomeCacheServerUrl(url: String) {
            onHomeCacheWrite?.invoke()
            creds = creds.copy(homeCacheServerUrl = url)
        }
    }

    private val config = SourceConfig(0, listOf(SourceTemplate("a", "Source A", "https://example.invalid/{rd_key}/m.json")))
    private val save = "revision=0&home_cache_url=http%3A%2F%2Fsave.example%3A1"
    private val store = Store()
    private val http = OkHttpClient()

    private fun withServer(cfg: SourceConfig? = config, block: (LanConfigServer) -> Unit) {
        val s = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),keyStore = store, port = 0, sourceConfigProvider = { cfg })
        try {
            s.start()
            block(s)
        } finally {
            s.stop()
        }
    }

    private fun post(s: LanConfigServer, path: String, token: String, form: String = ""): Pair<Int, String> =
        http.newCall(
            Request.Builder().url("http://127.0.0.1:${s.boundPort}$path")
                .header("X-GlassPlayer-Token", token)
                .post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType())).build()
        ).execute().use { it.code to it.body!!.string() }

    @Test
    fun aBuildThatWritesSpendsTheLink() = withServer { s ->
        val scanned = s.sessionToken
        val (code, page) = post(s, "/build-sources", scanned)
        assertEquals(200, code)
        assertTrue("the page does not say the link is used up", page.contains("This link is now used."))
        assertNotEquals(scanned, s.sessionToken)
        assertEquals(403, post(s, "/build-sources", scanned).first)
        assertEquals(403, post(s, "/save", scanned, "revision=${store.rev}&home_cache_url=http%3A%2F%2Flate.example%3A1").first)
        assertEquals("", store.creds.homeCacheServerUrl.orEmpty())
    }

    @Test
    fun aBuildThatChangesNothingKeepsTheLink() = withServer(cfg = null) { s ->
        val scanned = s.sessionToken
        val (code, page) = post(s, "/build-sources", scanned)
        assertEquals(200, code)
        assertTrue(!page.contains("This link is now used."))
        assertEquals(scanned, s.sessionToken)
    }

    /** Runs [winner] until it is paused inside the settings lock, then sends [late] with the same link. */
    private fun race(
        arm: (pause: () -> Unit) -> Unit,
        winner: () -> Pair<Int, String>,
        late: () -> Pair<Int, String>
    ) {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val first = AtomicBoolean(true)
        arm {
            if (first.getAndSet(false)) {
                entered.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        val won = AtomicReference<Pair<Int, String>>()
        val lost = AtomicReference<Pair<Int, String>>()
        val a = Thread { won.set(winner()) }.apply { start() }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val b = Thread { lost.set(late()) }.apply { start() }
        Thread.sleep(600) // let the late request pass the first check and block on the settings lock
        release.countDown()
        a.join(8_000)
        b.join(8_000)
        assertEquals(200, won.get().first)
        assertEquals(403, lost.get().first)
        // Calm spent-link page, not the pre-lock "Unauthorized": the late request was refused inside the lock.
        assertTrue(lost.get().second.contains(LanConnectPages.SPENT_HEADING))
        assertTrue(lost.get().second.contains(LanConnectPages.SPENT_BODY))
    }

    @Test
    fun aBuildWaitingBehindASaveIsRefused() = withServer { s ->
        val scanned = s.sessionToken
        race(
            arm = { store.onHomeCacheWrite = it },
            winner = { post(s, "/save", scanned, save) },
            late = { post(s, "/build-sources", scanned) }
        )
        assertTrue(store.creds.scraperBaseUrls.isEmpty())
    }

    @Test
    fun aSaveWaitingBehindABuildIsRefused() = withServer { s ->
        val scanned = s.sessionToken
        race(
            arm = { store.onScraperWrite = it },
            winner = { post(s, "/build-sources", scanned) },
            late = { post(s, "/save", scanned, save) }
        )
        assertNull(store.creds.homeCacheServerUrl?.takeIf { it.isNotEmpty() })
    }
}
