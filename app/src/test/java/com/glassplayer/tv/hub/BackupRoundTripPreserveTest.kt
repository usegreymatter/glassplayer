package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.LanKeyExportConfirmation
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

/** Key-less export/import must never wipe stored secrets; every credential response obeys the TV-approval gate. */
class BackupRoundTripPreserveTest {

    private val now = AtomicLong(1_000_000L)
    private val addon = "https://example.test/TOKEN123/manifest.json"
    private val hook = "https://hooks.example.test/abc"
    private val skipUrl = "https://example.test/list.json?sig=SECRET456"

    /** In-memory store that really applies URL writes (the shared test fakes ignore them). */
    private class Store(initial: HubCredentials) : CredentialStore {
        var creds = initial
        override fun getCredentials(): HubCredentials = creds
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun updateFromLanConfig(
            openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
            scraperUrls: List<String>?, watchRegion: String?
        ) {
            if (scraperUrls != null) creds = creds.copy(scraperBaseUrls = scraperUrls)
        }
        override fun setSmartLightsWebhookUrl(url: String) { creds = creds.copy(smartLightsWebhookUrl = url) }
        override fun setHomeCacheServerUrl(url: String) { creds = creds.copy(homeCacheServerUrl = url) }
        override fun setWatchPartyRelayUrl(url: String) { creds = creds.copy(watchPartyRelayUrl = url) }
    }

    private fun configured() = Store(
        HubCredentials(scraperBaseUrls = listOf(addon), smartLightsWebhookUrl = hook)
    )

    private fun server(store: Store, skip: String = ""): LanConfigServer = LanConfigServer(
        keyStore = store,
        port = 0,
        keyExportConfirmation = LanKeyExportConfirmation(clock = { now.get() }),
        familySkipListUrlProvider = { skip },
        clock = { now.get() }
    )

    private fun call(http: OkHttpClient, s: LanConfigServer, path: String, post: String? = null): String =
        http.newCall(
            Request.Builder()
                .url("http://127.0.0.1:${s.boundPort}$path")
                .header("X-GlassPlayer-Token", s.sessionToken)
                .apply {
                    if (post != null) post(post.toRequestBody("application/json".toMediaType())) else get()
                }.build()
        ).execute().use { it.body!!.string() }

    @Test
    fun keylessExport_importedIntoConfiguredTv_preservesAddonAndWebhook() {
        val store = configured()
        val s = server(store)
        val http = OkHttpClient()
        try {
            s.start()
            val export = call(http, s, "/api/export-setup")
            assertFalse(export.contains("TOKEN123"))
            assertFalse(export.contains(hook))
            val j = JSONObject(export)
            assertFalse(j.getBoolean("keysIncluded"))
            assertFalse(j.has("smartLightsWebhook"))

            call(http, s, "/api/import-setup", export)
            assertEquals(listOf(addon), store.creds.scraperBaseUrls)
            assertEquals(hook, store.creds.smartLightsWebhookUrl)
        } finally {
            s.stop()
        }
    }

    @Test
    fun legacyKeylessShape_emptyValues_doNotWipeStoredSecrets() {
        val store = configured()
        val s = server(store)
        val http = OkHttpClient()
        try {
            s.start()
            val legacy = """{"schema":"glassplayer-setup-v1","keysIncluded":false,"scraperUrls":[],
                "smartLightsWebhook":"","homeCacheUrl":"","watchPartyRelay":""}"""
            call(http, s, "/api/import-setup", legacy)
            assertEquals(listOf(addon), store.creds.scraperBaseUrls)
            assertEquals(hook, store.creds.smartLightsWebhookUrl)
        } finally {
            s.stop()
        }
    }

    @Test
    fun keylessImportWithPlainAddon_keepsStoredCredentialBearingAddon() {
        val store = configured()
        val s = server(store)
        val http = OkHttpClient()
        try {
            s.start()
            val body = """{"schema":"glassplayer-setup-v1","keysIncluded":false,"scraperUrls":["https://plain.example.test"]}"""
            call(http, s, "/api/import-setup", body)
            assertTrue(store.creds.scraperBaseUrls.contains(addon))
            assertTrue(store.creds.scraperBaseUrls.contains("https://plain.example.test"))
            assertEquals(hook, store.creds.smartLightsWebhookUrl)
        } finally {
            s.stop()
        }
    }

    @Test
    fun apiSync_withoutApproval_omitsCredentialBearingUrls_withApprovalMatchesExport() {
        val store = Store(
            HubCredentials(scraperBaseUrls = listOf(addon, "https://plain.example.test"), homeCacheServerUrl = "https://cache.example.test/TOKEN123")
        )
        val s = server(store)
        val http = OkHttpClient()
        try {
            s.start()
            for (q in listOf("", "?includeKeys=1")) {
                val body = call(http, s, "/api/sync$q")
                assertFalse(body.contains("TOKEN123"))
                val j = JSONObject(body)
                assertEquals(1, j.getJSONArray("scraperUrls").length())
                assertFalse(j.has("homeCacheUrl"))
            }
            val code = s.keyExportConfirmation.approve()!!
            val approved = call(http, s, "/api/sync?includeKeys=1&confirm=$code")
            assertTrue(approved.contains(addon.replace("/", "\\/")) || approved.contains(addon))
            assertTrue(JSONObject(approved).has("homeCacheUrl"))
        } finally {
            s.stop()
        }
    }

    @Test
    fun apostropheUrls_neverLeakUnapproved_andPlaceholderRoundTrips() {
        val quotedSkip = "https://example.test/kid's/list.json?sig=SECRET456"
        val quotedAddon = "https://example.test/it's/TOKEN123/manifest.json"
        // Structural placeholder: scheme + host only, regardless of characters in the remainder.
        for (u in listOf(quotedSkip, quotedAddon)) {
            assertTrue(LanConfigServer.isCredentialBearingUrl(u))
            val p = LanConfigServer.disclosableUrl(u, keysApproved = false)
            assertEquals("https://example.test/[redacted]", p)
            assertTrue(LanConfigServer.isRedactedPlaceholderOf(p, u))
        }
        // Not a valid URI (space, quote, angle brackets): fails closed to the fixed placeholder.
        val unparsable = "https://example.test/a b\"c<d>?x=SECRET456"
        assertTrue(LanConfigServer.isCredentialBearingUrl(unparsable))
        val unparsablePlaceholder = LanConfigServer.disclosableUrl(unparsable, keysApproved = false)
        assertEquals("[redacted]", unparsablePlaceholder)
        assertTrue(LanConfigServer.isRedactedPlaceholderOf(unparsablePlaceholder, unparsable))
        assertEquals("[redacted]", LanConfigServer.redactedPlaceholder("not a url 'SECRET456"))
        assertTrue(LanConfigServer.isCredentialBearingUrl("not a url 'SECRET456"))

        val store = Store(HubCredentials(scraperBaseUrls = listOf(quotedAddon, "https://plain.example.test")))
        val saved = StringBuilder()
        val s = LanConfigServer(
            keyStore = store,
            port = 0,
            keyExportConfirmation = LanKeyExportConfirmation(clock = { now.get() }),
            familySkipListUrlProvider = { if (saved.isEmpty()) quotedSkip else saved.toString() },
            onSaveFamilySkipListUrl = { saved.clear(); saved.append(it) },
            clock = { now.get() }
        )
        val http = OkHttpClient()
        try {
            s.start()
            for (body in listOf(call(http, s, "/"), call(http, s, "/api/sync"), call(http, s, "/api/export-setup"))) {
                assertFalse(body.contains("SECRET456"))
                assertFalse(body.contains("TOKEN123"))
            }
            // Untouched placeholders (skip list + addon textarea) keep the stored values.
            val ph = java.net.URLEncoder.encode("https://example.test/[redacted]", "UTF-8")
            val form = "family_skip_list_url=$ph&scraper_urls=$ph"
            http.newCall(
                Request.Builder().url("http://127.0.0.1:${s.boundPort}/save")
                    .header("X-GlassPlayer-Token", s.sessionToken)
                    .post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType())).build()
            ).execute().use { it.body!!.string() }
            assertEquals("", saved.toString())
            assertTrue(store.creds.scraperBaseUrls.contains(quotedAddon) || store.creds.scraperBaseUrls == listOf(quotedAddon, "https://plain.example.test"))
        } finally {
            s.stop()
        }
    }

    @Test
    fun setupForm_withoutApproval_hidesSignedFamilySkipUrl_andPlaceholderRoundTrips() {
        val store = configured()
        val saved = StringBuilder()
        val s = LanConfigServer(
            keyStore = store,
            port = 0,
            keyExportConfirmation = LanKeyExportConfirmation(clock = { now.get() }),
            familySkipListUrlProvider = { if (saved.isEmpty()) skipUrl else saved.toString() },
            onSaveFamilySkipListUrl = { saved.clear(); saved.append(it) },
            clock = { now.get() }
        )
        val http = OkHttpClient()
        try {
            s.start()
            val page = call(http, s, "/")
            assertFalse(page.contains("SECRET456"))
            assertFalse(page.contains("TOKEN123"))
            val placeholder = LanConfigServer.disclosableUrl(skipUrl, keysApproved = false)
            assertTrue(page.contains(placeholder))

            // Untouched placeholder keeps the stored URL.
            val form = "family_skip_list_url=" + java.net.URLEncoder.encode(placeholder, "UTF-8")
            http.newCall(
                Request.Builder().url("http://127.0.0.1:${s.boundPort}/save")
                    .header("X-GlassPlayer-Token", s.sessionToken)
                    .post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType())).build()
            ).execute().use { it.body!!.string() }
            assertEquals("", saved.toString())

            // Approved disclosure returns the URL itself.
            assertEquals(skipUrl, LanConfigServer.disclosableUrl(skipUrl, keysApproved = true))
        } finally {
            s.stop()
        }
    }
}
