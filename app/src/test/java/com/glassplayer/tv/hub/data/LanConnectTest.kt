package com.glassplayer.tv.hub.data

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicInteger

/** The one-field phone setup: detection, single use, no secrets in any page, language choice. */
class LanConnectTest {

    private class Store(@Volatile var creds: HubCredentials = HubCredentials()) : CredentialStore {
        @Volatile var rev = 0L
        @Volatile var writes = 0
        override fun getCredentials() = creds
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun setRdApiKey(apiKey: String) {
            writes++
            creds = creds.copy(rdAccessToken = apiKey, rdTokenExpiresAtMs = Long.MAX_VALUE)
        }
        @Volatile var dolbyVision: Boolean? = null
        override fun updateExtendedLanConfig(
            traktClientId: String?, traktClientSecret: String?, preferredSubtitleLang: String?,
            tvSupportsDolbyVision: Boolean?
        ) { if (tvSupportsDolbyVision != null) dolbyVision = tvSupportsDolbyVision }
        override fun setWatchPartyRelayUrl(url: String) { creds = creds.copy(watchPartyRelayUrl = url) }
        override fun getConfigRevision() = rev
        override fun bumpConfigRevision() { rev++ }
        override fun updateFromLanConfig(
            openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
            scraperUrls: List<String>?, watchRegion: String?
        ) {
            if (scraperUrls != null) {
                writes++
                creds = creds.copy(scraperBaseUrls = scraperUrls)
            }
        }
    }

    private val rdKey = "FAKERDKEY0123456789ABCDEFGHIJ"
    private val backup = """{"schema":"glassplayer-setup-v1","keysIncluded":true,"rdApiKey":"$rdKey"}"""
    private val http = OkHttpClient()
    private val saved = AtomicInteger()
    private val rdSaved = AtomicInteger()

    private class Reply(val code: Int, val html: String)

    private fun withServer(
        store: Store,
        tvLanguage: String = "en-US",
        block: (LanConfigServer) -> Unit
    ) {
        val server = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),
            keyStore = store, port = 0,
            onConfigSaved = { saved.incrementAndGet() },
            onRdKeySaved = { rdSaved.incrementAndGet() },
            tvLanguageProvider = { tvLanguage }
        )
        try {
            server.start()
            block(server)
        } finally {
            server.stop()
        }
    }

    private fun call(
        s: LanConfigServer,
        path: String,
        token: String?,
        form: String? = null,
        headers: Map<String, String> = emptyMap()
    ): Reply {
        val request = Request.Builder().url("http://127.0.0.1:${s.boundPort}$path")
        token?.let { request.header("X-GlassPlayer-Token", it) }
        headers.forEach { (k, v) -> request.header(k, v) }
        if (form != null) request.post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
        return http.newCall(request.build()).execute().use { Reply(it.code, it.body!!.string()) }
    }

    private fun connect(s: LanConfigServer, value: String, token: String? = s.sessionToken) =
        call(s, "/connect", token, "value=" + URLEncoder.encode(value, "UTF-8"))

    @Test
    fun eachKindIsDetected() {
        assertTrue(detectPhoneInput("  $rdKey \n") is PhoneInput.RdKey)
        assertTrue(detectPhoneInput(backup) is PhoneInput.Backup)
        assertEquals(
            "https://addon.example.invalid/cfg",
            (detectPhoneInput("https://addon.example.invalid/cfg/manifest.json") as PhoneInput.Addon).url
        )
        assertEquals(
            "https://addon.example.invalid",
            (detectPhoneInput("stremio://addon.example.invalid/manifest.json") as PhoneInput.Addon).url
        )
        assertEquals(
            "https://addon.example.invalid/x",
            (detectPhoneInput("addon.example.invalid/x") as PhoneInput.Addon).url
        )
    }

    @Test
    fun everythingElseIsAPlainError() {
        fun message(value: String) = (detectPhoneInput(value) as PhoneInput.Invalid).message
        assertEquals(PHONE_EMPTY_MESSAGE, message("   "))
        assertEquals(PHONE_UNKNOWN_MESSAGE, message("not a key"))
        assertEquals(PHONE_UNKNOWN_MESSAGE, message("short"))
        assertEquals(PHONE_UNKNOWN_MESSAGE, message("A".repeat(81)))
        assertEquals(PHONE_BAD_LINK_MESSAGE, message("ftp://addon.example.invalid"))
        assertEquals(PHONE_BAD_LINK_MESSAGE, message("https://addon.example.invalid/[redacted]"))
        assertEquals(BAD_BACKUP_MESSAGE, message("""{"schema":"other"}"""))
        assertEquals(BAD_BACKUP_MESSAGE, message("{not json"))
    }

    @Test
    fun theFirstScreenHasOneFieldOneButtonAndNoNavigation() = withServer(Store()) { s ->
        val html = call(s, "/", s.sessionToken).html
        assertEquals(1, Regex("<input").findAll(html).count())
        assertEquals(1, Regex("<button").findAll(html).count())
        assertTrue(html.contains("""<input type="text" class="big" name="value""""))
        assertTrue(html.contains("""action="/connect""""))
        assertTrue(html.contains("<details>"))
        assertEquals(
            listOf("https://real-debrid.com/apitoken", "/more"),
            Regex("""href="([^"]*)"""").findAll(html).map { it.groupValues[1] }.toList()
        )
        assertTrue(html.contains("searchParams.delete('token')"))

        val arabic = call(s, "/", s.sessionToken, headers = mapOf("Accept-Language" to "ar")).html
        assertTrue(arabic.contains("رابط مصدر الأفلام"))
        for (page in listOf(html, arabic)) {
            assertFalse(page.contains("addon", ignoreCase = true))
            assertFalse(page.contains("إضافة"))
        }
    }

    @Test
    fun anRdKeyConnects_spendsTheLink_andASecondPostIsRefused() {
        val store = Store()
        withServer(store) { s ->
            val scanned = s.sessionToken
            val first = connect(s, rdKey, scanned)
            assertEquals(200, first.code)
            assertTrue(first.html.contains("Connected ✓, look at your TV"))
            assertFalse(first.html.contains(rdKey))
            assertEquals(rdKey, store.creds.rdAccessToken)
            assertTrue(store.rev > 0L)
            assertEquals(1, saved.get())
            assertEquals(1, rdSaved.get())
            assertNotEquals(scanned, s.sessionToken)

            val second = connect(s, "OTHERKEY0123456789ABCDEFGHIJ", scanned)
            assertEquals(403, second.code)
            assertTrue(second.html.contains("Scan the code on your TV again"))
            assertEquals(rdKey, store.creds.rdAccessToken)
            assertEquals(1, saved.get())
        }
    }

    @Test
    fun anAddonLinkIsAppendedOnce_andABackupRestores() {
        val stored = "https://one.example.invalid"
        val store = Store(HubCredentials(scraperBaseUrls = listOf(stored)))
        withServer(store) { s ->
            assertEquals(200, connect(s, "stremio://two.example.invalid/manifest.json").code)
            assertEquals(listOf(stored, "https://two.example.invalid"), store.creds.scraperBaseUrls)
            assertEquals(200, connect(s, "https://two.example.invalid").code)
            assertEquals(listOf(stored, "https://two.example.invalid"), store.creds.scraperBaseUrls)
            val restored = connect(s, backup)
            assertEquals(200, restored.code)
            assertTrue(restored.html.contains("Connected ✓"))
            assertFalse(restored.html.contains(rdKey))
            assertEquals(rdKey, store.creds.rdAccessToken)
            assertEquals(3, saved.get())
        }
    }

    @Test
    fun aRestoreWithoutKeysOrLinksDoesNotClaimToBeConnected() = withServer(Store()) { s ->
        val reply = connect(s, """{"schema":"glassplayer-setup-v1","keysIncluded":false}""")
        assertEquals(200, reply.code)
        assertFalse(reply.html.contains("Connected ✓"))
        assertTrue(reply.html.contains("Setup restored to this TV."))
    }

    @Test
    fun jsonNullsInABackupLeaveStoredSettingsAlone() {
        val addons = listOf("https://one.example.invalid")
        for (keysIncluded in listOf(false, true)) {
            val store = Store(HubCredentials(rdAccessToken = rdKey, scraperBaseUrls = addons))
            store.dolbyVision = true
            withServer(store) { s ->
                val reply = connect(
                    s,
                    """{"schema":"glassplayer-setup-v1","keysIncluded":$keysIncluded,"rdApiKey":null,""" +
                        """"openAiKey":null,"tvSupportsDolbyVision":null,"scraperUrls":null}"""
                )
                assertEquals(200, reply.code)
                assertEquals(rdKey, store.creds.rdAccessToken)
                assertEquals(addons, store.creds.scraperBaseUrls)
                assertEquals(true, store.dolbyVision)
            }
        }
    }

    @Test
    fun aRestoreNeverStoresUnusableLinks() {
        val addons = listOf("https://one.example.invalid")
        val relay = "https://relay.example.invalid"
        for (keysIncluded in listOf(false, true)) {
            val store = Store(HubCredentials(scraperBaseUrls = addons, watchPartyRelayUrl = relay))
            withServer(store) { s ->
                val reply = connect(
                    s,
                    """{"schema":"glassplayer-setup-v1","keysIncluded":$keysIncluded,""" +
                        """"scraperUrls":["https://","[redacted]",null],"watchPartyRelay":"[redacted]"}"""
                )
                assertEquals(200, reply.code)
                assertEquals(addons, store.creds.scraperBaseUrls)
                assertEquals(relay, store.creds.watchPartyRelayUrl)
            }
        }
    }

    @Test
    fun theKeyPageAddressIsNotAFilmSource() {
        for (value in listOf(
            "https://real-debrid.com/apitoken", "real-debrid.com/apitoken",
            "http://WWW.Real-Debrid.com:443/", "https://api.real-debrid.com?x=1"
        )) {
            assertEquals(value, PHONE_UNKNOWN_MESSAGE, (detectPhoneInput(value) as PhoneInput.Invalid).message)
        }
        assertTrue(detectPhoneInput("https://notreal-debrid.com") is PhoneInput.Addon)
    }

    @Test
    fun navTabsWrapWholeOnMoreOptions() {
        val html = LanMoreOptionsPage.render(HubCredentials(), "")
        assertTrue(html.contains("white-space: nowrap; overflow-wrap: normal;"))
        assertFalse(Regex("""\.nav a \{\s*flex: 1;""").containsMatchIn(html))
    }

    @Test
    fun aRefusedValueIsNeverEchoedAndKeepsTheLink() {
        val store = Store()
        withServer(store) { s ->
            val scanned = s.sessionToken
            for (bad in listOf("", "SECRET with spaces inside", "Z".repeat(200), "ftp://SECRETHOST.example.invalid/tok")) {
                val reply = connect(s, bad, scanned)
                assertEquals(400, reply.code)
                assertTrue(reply.html.contains("""role="alert""""))
                assertFalse(reply.html.contains("SECRET"))
                assertFalse(reply.html.contains("ZZZZ"))
            }
            assertEquals(scanned, s.sessionToken)
            assertEquals(0, store.writes)
            assertEquals(0, saved.get())
        }
    }

    @Test
    fun aWrongOrMissingTokenGetsTheSpentPageAndWritesNothing() {
        val store = Store()
        withServer(store) { s ->
            for (token in listOf("wrong-token", null)) {
                val reply = connect(s, rdKey, token)
                assertEquals(403, reply.code)
                assertTrue(reply.html.contains("Scan the code on your TV again"))
                assertFalse(reply.html.contains(rdKey))
            }
            val foreign = call(s, "/connect", s.sessionToken, "value=$rdKey", mapOf("Origin" to "https://evil.example.invalid"))
            assertEquals(403, foreign.code)
            assertEquals(401, call(s, "/more?token=wrong", null).code)
            assertEquals(0, store.writes)
        }
    }

    @Test
    fun moreOptionsNeverRendersStoredSecrets_andDropsTheRemovedFields() {
        val secrets = listOf(
            rdKey, "TORBOXSECRET9999", "ALLDEBRIDSECRET9999", "PREMIUMSECRET9999", "TMDBSECRET9999",
            "OPENAISECRET9999", "TRAKTIDSECRET9999", "TRAKTSECRET9999", "SUBDLSECRET9999", "OSSECRET9999", "ADDONTOKEN9999"
        )
        val store = Store(
            HubCredentials(
                rdAccessToken = rdKey, torBoxApiKey = secrets[1], allDebridApiKey = secrets[2],
                premiumizeApiKey = secrets[3], tmdbApiKey = secrets[4], openAiApiKey = secrets[5],
                traktClientId = secrets[6], traktClientSecret = secrets[7], subdlApiKey = secrets[8],
                openSubtitlesApiKey = secrets[9], scraperBaseUrls = listOf("https://a.example.invalid/${secrets[10]}")
            )
        )
        withServer(store) { s ->
            val more = call(s, "/more", s.sessionToken)
            assertEquals(200, more.code)
            secrets.forEach { assertFalse(it, more.html.contains(it)) }
            listOf("watch_region", "tv_supports_dv", "rd_backup_api_key").forEach { assertFalse(it, more.html.contains(it)) }
            listOf(
                "rd_api_key", "torbox_api_key", "alldebrid_api_key", "premiumize_api_key", "scraper_urls", "tmdb_key",
                "openai_key", "trakt_client_id", "trakt_client_secret", "preferred_sub_lang", "subdl_key",
                "opensubtitles_key", "family_skip_list_url", "smart_lights_webhook", "watch_party_relay",
                "home_cache_url", "revision"
            ).forEach { assertTrue(it, more.html.contains("name=\"$it\"")) }
        }
    }

    @Test
    fun acceptLanguageWins_thenTheTvLanguage_thenEnglish() {
        assertEquals(PageLang.EN, PageLang.select("en-GB", "ar"))
        assertEquals(PageLang.AR, PageLang.select("ar-KW", "en-US"))
        assertEquals(PageLang.AR, PageLang.select("fr-FR", "ar"))
        assertEquals(PageLang.AR, PageLang.select(null, "ar"))
        assertEquals(PageLang.EN, PageLang.select("fr-FR", "en-US"))
        assertEquals(PageLang.EN, PageLang.select(null, ""))
        withServer(Store(), tvLanguage = "ar") { s ->
            assertTrue(call(s, "/", s.sessionToken).html.contains("اربط تلفزيونك"))
            val english = call(s, "/", s.sessionToken, headers = mapOf("Accept-Language" to "en"))
            assertTrue(english.html.contains("Connect your TV"))
        }
    }
}
