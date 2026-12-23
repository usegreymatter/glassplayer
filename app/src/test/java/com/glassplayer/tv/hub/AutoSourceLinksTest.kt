package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.AutoSourceLinks
import com.glassplayer.tv.hub.data.AutoSourceOutcome
import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.SetupReadiness
import com.glassplayer.tv.hub.data.SourceConfig
import com.glassplayer.tv.hub.data.SourceTemplate
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Root cause covered: SourceConfigManager existed but nothing built addon links from it, so a user with
 * only an RD key still had zero film sources and "required" setup stayed incomplete. These pin the
 * create / never-touch-user-links / no-config decisions, the LAN one-tap route, and the chip logic.
 */
class AutoSourceLinksTest {

    private val config = SourceConfig(
        minVersion = 0,
        sources = listOf(SourceTemplate("a", "Source A", "https://example.invalid/{rd_key}/manifest.json"))
    )
    private val builtFor1 = "https://example.invalid/KEY1"
    private val builtFor2 = "https://example.invalid/KEY2"
    private val userLink = "https://user.example.invalid/mytoken"

    /** Fake secure store: applies list writes like SecureKeyStore (normalized by caller) and bumps a revision. */
    private class Store(initial: HubCredentials) : CredentialStore {
        @Volatile var creds = initial
        @Volatile var rev = 0L
        var hashes: Set<String> = emptySet()
        override fun getCredentials(): HubCredentials =
            creds.copy(autoFilmSources = AutoSourceLinks.allAuto(creds.scraperBaseUrls, hashes))
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun setRdApiKey(apiKey: String) {
            creds = creds.copy(rdAccessToken = apiKey, rdTokenExpiresAtMs = Long.MAX_VALUE)
        }
        override fun getConfigRevision(): Long = rev
        override fun bumpConfigRevision() { rev++ }
        override fun getAutoSourceHashes(): Set<String> = hashes
        override fun setAutoSourceHashes(hashes: Set<String>) { this.hashes = hashes }
        override fun updateFromLanConfig(
            openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
            scraperUrls: List<String>?, watchRegion: String?
        ) {
            if (scraperUrls != null) { creds = creds.copy(scraperBaseUrls = scraperUrls); rev++ }
        }
    }

    private fun storeWithKey(key: String = "KEY1", urls: List<String> = emptyList()) =
        Store(HubCredentials(scraperBaseUrls = urls)).also { it.setRdApiKey(key) }

    // ---- decision logic ----

    @Test fun noLinksAndConfigCreatesLinksAndMarksThemAuto() {
        val s = storeWithKey()
        assertEquals(AutoSourceOutcome.CREATED, AutoSourceLinks.ensure(s, config))
        assertEquals(listOf(builtFor1), s.creds.scraperBaseUrls)
        assertTrue(s.getCredentials().autoFilmSources)
        assertFalse(s.hashes.any { it.contains("example") }) // only hashes are remembered, never URLs
    }

    @Test fun userLinkPresentIsNeverTouched() {
        val s = storeWithKey(urls = listOf(userLink))
        assertEquals(AutoSourceOutcome.USER_LINKS_PRESENT, AutoSourceLinks.ensure(s, config))
        assertEquals(listOf(userLink), s.creds.scraperBaseUrls)
        assertTrue(s.hashes.isEmpty())
        assertFalse(s.getCredentials().autoFilmSources)
    }

    @Test fun userLinkAddedNextToAutoLinkStillWins() {
        val s = storeWithKey()
        AutoSourceLinks.ensure(s, config)
        s.setRdApiKey("KEY2")
        s.updateFromLanConfig(scraperUrls = s.creds.scraperBaseUrls + userLink)
        assertEquals(AutoSourceOutcome.USER_LINKS_PRESENT, AutoSourceLinks.ensure(s, config))
        assertEquals(listOf(builtFor1, userLink), s.creds.scraperBaseUrls)
    }

    @Test fun noConfigDoesNothing() {
        val s = storeWithKey()
        assertEquals(AutoSourceOutcome.NO_CONFIG, AutoSourceLinks.ensure(s, null))
        assertTrue(s.creds.scraperBaseUrls.isEmpty())
        assertEquals(0L, s.rev)
    }

    @Test fun noRdApiKeyDoesNothing() {
        val s = Store(HubCredentials())
        assertEquals(AutoSourceOutcome.NO_RD_KEY, AutoSourceLinks.ensure(s, config))
        // An OAuth token is not an API key and must not be substituted into a template.
        s.creds = s.creds.copy(rdAccessToken = "oauth", rdTokenExpiresAtMs = 123L)
        assertEquals(AutoSourceOutcome.NO_RD_KEY, AutoSourceLinks.ensure(s, config))
        assertTrue(s.creds.scraperBaseUrls.isEmpty())
    }

    @Test fun rdKeyChangeReplacesAutoBuiltLinks() {
        val s = storeWithKey()
        AutoSourceLinks.ensure(s, config)
        s.setRdApiKey("KEY2")
        assertEquals(AutoSourceOutcome.REPLACED, AutoSourceLinks.ensure(s, config))
        assertEquals(listOf(builtFor2), s.creds.scraperBaseUrls)
        assertEquals(AutoSourceOutcome.UNCHANGED, AutoSourceLinks.ensure(s, config))
    }

    @Test fun launchRefreshOnlyMaintainsAutoLinksNeverCreatesThem() {
        val none = storeWithKey()
        assertEquals(AutoSourceOutcome.UNCHANGED, AutoSourceLinks.ensureOnLaunch(none, config))
        assertTrue(none.creds.scraperBaseUrls.isEmpty())

        val auto = storeWithKey()
        AutoSourceLinks.ensure(auto, config)
        val rotated = SourceConfig(0, listOf(SourceTemplate("a", "Source A", "https://example.invalid/v2/{rd_key}")))
        assertEquals(AutoSourceOutcome.REPLACED, AutoSourceLinks.ensureOnLaunch(auto, rotated))
        assertEquals(listOf("https://example.invalid/v2/KEY1"), auto.creds.scraperBaseUrls)
    }

    // ---- setup chips: RD is the only required item ----

    @Test fun onlyDebridIsRequiredForReady() {
        assertFalse(SetupReadiness.isReady(HubCredentials(scraperBaseUrls = listOf(userLink), tmdbApiKey = "k")))
        assertTrue(SetupReadiness.isReady(HubCredentials(rdAccessToken = "x")))
        assertEquals(1, SetupReadiness.requiredTotal())
        assertEquals(1, SetupReadiness.requiredDone(HubCredentials(rdAccessToken = "x")))
        assertEquals(0, SetupReadiness.requiredDone(HubCredentials(scraperBaseUrls = listOf(userLink))))
    }

    @Test fun tmdbChipShowsBuiltInOnlyWithoutUserKey() {
        assertEquals("TMDB Built-in", SetupReadiness.tmdbChipLabel(HubCredentials(builtInTmdbKey = "b")))
        assertEquals("TMDB", SetupReadiness.tmdbChipLabel(HubCredentials(tmdbApiKey = "u", builtInTmdbKey = "b")))
        assertEquals("TMDB (Optional)", SetupReadiness.tmdbChipLabel(HubCredentials()))
    }

    @Test fun tmdbChipLabelNeverCarriesItsOwnCheckmark() {
        // The status pill appends "✓" for active chips; a label with one would render "✓ ✓".
        for (c in listOf(HubCredentials(builtInTmdbKey = "b"), HubCredentials(tmdbApiKey = "u"), HubCredentials())) {
            assertFalse(SetupReadiness.tmdbChipLabel(c).contains("✓"))
        }
    }

    // ---- LAN phone page ----

    private val http = OkHttpClient()

    private fun post(s: LanConfigServer, path: String, form: String): Pair<Int, String> =
        http.newCall(
            Request.Builder().url("http://127.0.0.1:${s.boundPort}$path")
                .header("X-GlassPlayer-Token", s.sessionToken)
                .post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType())).build()
        ).execute().use { it.code to it.body!!.string() }

    private fun getPage(s: LanConfigServer): String =
        http.newCall(
            Request.Builder().url("http://127.0.0.1:${s.boundPort}/more")
                .header("X-GlassPlayer-Token", s.sessionToken).get().build()
        ).execute().use { it.body!!.string() }

    private fun <T> withServer(store: Store, cfg: SourceConfig?, block: (LanConfigServer) -> T): T {
        val s = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),keyStore = store, port = 0, sourceConfigProvider = { cfg })
        try {
            s.start()
            return block(s)
        } finally {
            s.stop()
        }
    }

    @Test fun buildSourcesRouteCreatesLinksWithoutRenderingUrls() {
        val s = storeWithKey()
        withServer(s, config) { srv ->
            assertTrue(getPage(srv).contains("Build my film source"))
            val (code, html) = post(srv, "/build-sources", "")
            assertEquals(200, code)
            assertTrue(html.contains("Film sources: ready ✓ (from your Real-Debrid)"))
            assertFalse(html.contains("example.invalid"))
            assertFalse(html.contains("KEY1"))
            assertFalse(html.contains("Build my film source")) // links exist now
        }
        assertEquals(listOf(builtFor1), s.creds.scraperBaseUrls)
    }

    @Test fun buildSourcesRouteLeavesUserLinkAlone() {
        val s = storeWithKey(urls = listOf(userLink))
        withServer(s, config) { srv ->
            val (code, html) = post(srv, "/build-sources", "")
            assertEquals(200, code)
            // The existing manual box legitimately lists the user's own link by its safe host label
            // (pre-existing behaviour). What must not appear: the token, any auto-built template URL, the key.
            assertFalse(html.contains("mytoken"))
            assertFalse(html.contains(builtFor1))
            assertFalse(html.contains("KEY1"))
            assertFalse(html.contains("Film sources: ready"))
            assertTrue(html.contains("You already have your own film source"))
        }
        assertTrue(s.hashes.isEmpty())
        assertEquals(listOf(userLink), s.creds.scraperBaseUrls)
    }

    @Test fun noCachedConfigShowsManualBoxAndNoButton() {
        val s = storeWithKey()
        withServer(s, null) { srv ->
            val page = getPage(srv)
            assertFalse(page.contains("Build my film source"))
            assertTrue(page.contains("name=\"scraper_urls\""))
            val (code, html) = post(srv, "/build-sources", "")
            assertEquals(200, code)
            assertFalse(html.contains("Film sources: ready"))
        }
        assertTrue(s.creds.scraperBaseUrls.isEmpty())
    }

    @Test fun savingRdKeyOnPhonePageAutoBuildsWhenNoUserLink() {
        val s = Store(HubCredentials())
        var fired = false
        val srv = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),
            keyStore = s, port = 0, sourceConfigProvider = { config }, onRdKeySaved = { fired = true }
        )
        try {
            srv.start()
            val (code, _) = post(srv, "/save", "revision=${s.rev}&scraper_list_present=1&rd_api_key=KEY1")
            assertEquals(200, code)
        } finally {
            srv.stop()
        }
        assertEquals(listOf(builtFor1), s.creds.scraperBaseUrls)
        assertTrue(fired)
    }

    @Test fun savingRdKeyWithUserLinkInSameSaveKeepsOnlyUserLink() {
        val s = Store(HubCredentials())
        withServer(s, config) { srv ->
            post(srv, "/save", "revision=${s.rev}&scraper_list_present=1&rd_api_key=KEY1&scraper_urls=${userLink}")
        }
        assertEquals(listOf(userLink), s.creds.scraperBaseUrls)
        assertNull(s.hashes.firstOrNull())
    }
}
