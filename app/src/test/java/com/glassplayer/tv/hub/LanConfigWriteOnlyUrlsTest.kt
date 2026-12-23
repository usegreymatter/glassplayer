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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLEncoder

/**
 * S-d: credential-bearing URLs are write-only in the companion. The page lists (ID, safe label) rows,
 * /save resolves IDs against the stored list under a config revision, and a rejected save writes nothing.
 */
class LanConfigWriteOnlyUrlsTest {

    private val one = "https://a.example/path@one"
    private val two = "https://b.example/path@two"
    private val three = "https://c.example/TOKEN123/manifest.json"
    private val hook = "https://hooks.example.test/SECRETHOOK987?sig=HOOKSIG"

    /** In-memory store that applies URL writes and bumps a revision like SecureKeyStore does. */
    private class Store(initial: HubCredentials) : CredentialStore {
        @Volatile var creds = initial
        @Volatile var rev = 0L
        /** Test hook: runs inside a home-cache write (i.e. while the server holds its lock), before it applies. */
        @Volatile var onHomeCacheWrite: (() -> Unit)? = null
        override fun getCredentials(): HubCredentials = creds
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun setRdApiKey(apiKey: String) { creds = creds.copy(rdAccessToken = apiKey) }
        override fun saveTorBoxApiKey(key: String) { creds = creds.copy(torBoxApiKey = key) }
        override fun saveAllDebridApiKey(key: String) { creds = creds.copy(allDebridApiKey = key) }
        override fun getConfigRevision(): Long = rev
        override fun bumpConfigRevision() { rev++ }
        override fun updateFromLanConfig(
            openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
            scraperUrls: List<String>?, watchRegion: String?
        ) {
            if (scraperUrls != null) { creds = creds.copy(scraperBaseUrls = scraperUrls); rev++ }
        }
        override fun setSmartLightsWebhookUrl(url: String) { creds = creds.copy(smartLightsWebhookUrl = url); rev++ }
        override fun setHomeCacheServerUrl(url: String) {
            onHomeCacheWrite?.invoke()
            creds = creds.copy(homeCacheServerUrl = url); rev++
        }
        override fun setWatchPartyRelayUrl(url: String) { creds = creds.copy(watchPartyRelayUrl = url); rev++ }
    }

    private val http = OkHttpClient()

    private fun server(store: Store, skip: () -> String = { "" }, onSkip: (String) -> Unit = {}): LanConfigServer =
        LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),
            keyStore = store, port = 0, familySkipListUrlProvider = skip, onSaveFamilySkipListUrl = onSkip,
            // Assertions read English; the default follows the process locale, which other tests change.
            tvLanguageProvider = { "en-US" }
        )

    private fun get(s: LanConfigServer, path: String): String =
        http.newCall(
            Request.Builder().url("http://127.0.0.1:${s.boundPort}$path")
                .header("X-GlassPlayer-Token", s.sessionToken).get().build()
        ).execute().use { it.body!!.string() }

    private fun post(s: LanConfigServer, form: String): Pair<Int, String> =
        http.newCall(
            Request.Builder().url("http://127.0.0.1:${s.boundPort}/save")
                .header("X-GlassPlayer-Token", s.sessionToken)
                .post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType())).build()
        ).execute().use { it.code to it.body!!.string() }

    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")

    private fun withServer(store: Store, block: (LanConfigServer) -> Unit) {
        val s = server(store)
        try {
            s.start()
            block(s)
        } finally {
            s.stop()
        }
    }

    private fun listForm(store: Store, vararg keep: Int, extra: String = ""): String =
        "revision=${store.rev}&scraper_list_present=1" + keep.joinToString("") { "&scraper_keep=$it" } + extra

    // ---- list operations ----

    @Test
    fun twoRedactedUrls_deleteOne_otherSurvivesByteIdentical() {
        for ((keepIdx, survivor) in listOf(0 to one, 1 to two)) {
            val store = Store(HubCredentials(scraperBaseUrls = listOf(one, two)))
            withServer(store) { s ->
                val (code, _) = post(s, listForm(store, keepIdx))
                assertEquals(200, code)
                assertEquals(listOf(survivor), store.creds.scraperBaseUrls)
            }
        }
    }

    @Test
    fun keepAll_leavesListExactly() {
        val store = Store(HubCredentials(scraperBaseUrls = listOf(one, two, three)))
        withServer(store) { s ->
            assertEquals(200, post(s, listForm(store, 0, 1, 2)).first)
            assertEquals(listOf(one, two, three), store.creds.scraperBaseUrls)
        }
    }

    @Test
    fun replaceKeepsOrder_addAppends() {
        val store = Store(HubCredentials(scraperBaseUrls = listOf(one, two, three)))
        withServer(store) { s ->
            val replaced = "https://d.example/new"
            assertEquals(200, post(s, listForm(store, 0, 1, 2, extra = "&scraper_replace_1=${enc(replaced)}")).first)
            assertEquals(listOf(one, replaced, three), store.creds.scraperBaseUrls)

            val added = "https://e.example"
            assertEquals(200, post(s, listForm(store, 0, 1, 2, extra = "&scraper_urls=${enc(added)}")).first)
            assertEquals(listOf(one, replaced, three, added), store.creds.scraperBaseUrls)
        }
    }

    @Test
    fun deleteIsByOmittingKeepId_andBlankReplaceIsKeep() {
        val store = Store(HubCredentials(scraperBaseUrls = listOf(one, two, three)))
        withServer(store) { s ->
            // Browser also submits the (blank) replace input of the removed row.
            assertEquals(200, post(s, listForm(store, 0, 2, extra = "&scraper_replace_0=&scraper_replace_1=&scraper_replace_2=")).first)
            assertEquals(listOf(one, three), store.creds.scraperBaseUrls)
        }
    }

    // ---- rejections: whole save refused, nothing written ----

    private fun assertRejectedAndUnchanged(store: Store, s: LanConfigServer, form: String, expectedCode: Int? = null) {
        val before = store.creds
        val revBefore = store.rev
        // Rides along with a valid key write: proves nothing is written before validation completes.
        val (code, body) = post(s, "$form&rd_api_key=SHOULD_NOT_STORE")
        assertTrue("expected 4xx, got $code", code in 400..499)
        val reply = "form=$form code=$code body=${body.substringAfter("<body>").take(400)}"
        if (expectedCode != null) assertEquals(reply, expectedCode, code)
        assertTrue(reply, body.contains("Not saved"))
        assertEquals(before, store.creds)
        assertEquals(revBefore, store.rev)
        assertFalse(body.contains("SHOULD_NOT_STORE"))
    }

    @Test
    fun staleRevision_rejected_storeUnchanged() {
        val store = Store(HubCredentials(scraperBaseUrls = listOf(one, two)))
        withServer(store) { s ->
            val staleForm = listForm(store, 0, 1)
            // Another writer (TV UI / second phone) changes the settings after the page was loaded.
            assertEquals(200, post(s, listForm(store, 1)).first)
            assertEquals(listOf(two), store.creds.scraperBaseUrls)
            // The stale form (keep both) must not resurrect or overwrite anything.
            assertRejectedAndUnchanged(store, s, staleForm, expectedCode = 409)
            assertEquals(listOf(two), store.creds.scraperBaseUrls)
            val (staleCode, staleBody) = post(s, "revision=${store.rev - 1}")
            assertEquals(409, staleCode)
            assertTrue(staleBody.contains("Reload"))
        }
    }

    @Test
    fun staleRelayOverwrite_isRejected() {
        val store = Store(HubCredentials(watchPartyRelayUrl = "https://relay.example.test/old"))
        withServer(store) { s ->
            val staleRev = store.rev
            store.setWatchPartyRelayUrl("https://relay.example.test/newer-from-tv")
            assertRejectedAndUnchanged(store, s, "revision=$staleRev&watch_party_relay=${enc("https://relay.example.test/stale")}", 409)
            assertEquals("https://relay.example.test/newer-from-tv", store.creds.watchPartyRelayUrl)
        }
    }

    @Test
    fun missingOrGarbageRevision_rejected() {
        val store = Store(HubCredentials(scraperBaseUrls = listOf(one, two)))
        withServer(store) { s ->
            assertRejectedAndUnchanged(store, s, "scraper_list_present=1&scraper_keep=0", 409)
            assertRejectedAndUnchanged(store, s, "revision=&scraper_list_present=1&scraper_keep=0", 409)
            assertRejectedAndUnchanged(store, s, "revision=abc&scraper_list_present=1&scraper_keep=0", 409)
            assertRejectedAndUnchanged(store, s, "revision=${store.rev + 1}&scraper_list_present=1&scraper_keep=0", 409)
        }
    }

    @Test
    fun unknownAndDuplicateIds_rejected() {
        val store = Store(HubCredentials(scraperBaseUrls = listOf(one, two)))
        withServer(store) { s ->
            assertRejectedAndUnchanged(store, s, listForm(store, 0, 5))
            assertRejectedAndUnchanged(store, s, listForm(store, -1))
            assertRejectedAndUnchanged(store, s, listForm(store, 0, extra = "&scraper_keep=01"))
            assertRejectedAndUnchanged(store, s, listForm(store, 0, extra = "&scraper_keep=abc"))
            assertRejectedAndUnchanged(store, s, listForm(store, 0, 0))
            assertRejectedAndUnchanged(store, s, listForm(store, 0, 1, extra = "&scraper_replace_9=${enc("https://x.example")}"))
            assertRejectedAndUnchanged(store, s, listForm(store, 0, 1, extra = "&scraper_replace_0=&scraper_replace_0="))
            // A replacement for an entry that is being deleted is contradictory.
            assertRejectedAndUnchanged(store, s, listForm(store, 0, extra = "&scraper_replace_1=${enc("https://x.example")}"))
            // IDs without the list marker are malformed.
            assertRejectedAndUnchanged(store, s, "revision=${store.rev}&scraper_keep=0")
        }
    }

    @Test
    fun placeholderLookingValues_rejected() {
        val store = Store(HubCredentials(scraperBaseUrls = listOf(one), smartLightsWebhookUrl = hook))
        withServer(store) { s ->
            val ph = enc("https://a.example/[redacted]")
            assertRejectedAndUnchanged(store, s, listForm(store, 0, extra = "&scraper_urls=$ph"))
            assertRejectedAndUnchanged(store, s, listForm(store, 0, extra = "&scraper_replace_0=$ph"))
            assertRejectedAndUnchanged(store, s, listForm(store, 0, extra = "&scraper_urls=${enc("[redacted]")}"))
            assertRejectedAndUnchanged(store, s, listForm(store, 0, extra = "&scraper_urls=${enc("https://a.example/[REDACTED]")}"))
            for (field in listOf("home_cache_url", "smart_lights_webhook", "watch_party_relay", "family_skip_list_url")) {
                assertRejectedAndUnchanged(store, s, listForm(store, 0, extra = "&$field=$ph"))
            }
            assertEquals(listOf(one), store.creds.scraperBaseUrls)
            assertEquals(hook, store.creds.smartLightsWebhookUrl)
        }
    }

    @Test
    fun conflictingClearAndValue_andDuplicateSingleField_rejected() {
        val store = Store(HubCredentials(smartLightsWebhookUrl = hook))
        withServer(store) { s ->
            assertRejectedAndUnchanged(store, s, "revision=${store.rev}&smart_lights_webhook=${enc("https://x.example")}&smart_lights_webhook_clear=1")
            assertRejectedAndUnchanged(store, s, "revision=${store.rev}&smart_lights_webhook=${enc("https://x.example")}&smart_lights_webhook=${enc("https://y.example")}")
            assertRejectedAndUnchanged(store, s, "revision=${store.rev}&revision=${store.rev}")
        }
    }

    // ---- single-valued URLs ----

    @Test
    fun singleUrls_blankKeeps_valueReplaces_clearDeletes() {
        val store = Store(
            HubCredentials(smartLightsWebhookUrl = hook, homeCacheServerUrl = "http://192.168.4.50:8780", watchPartyRelayUrl = "https://relay.example.test/t")
        )
        val skipSaved = StringBuilder("https://skip.example.test/list.json?sig=S")
        val s = server(store, skip = { skipSaved.toString() }, onSkip = { skipSaved.clear(); skipSaved.append(it) })
        try {
            s.start()
            // Untouched page: every single field blank.
            val untouched = "revision=${store.rev}&smart_lights_webhook=&home_cache_url=&watch_party_relay=&family_skip_list_url="
            assertEquals(200, post(s, untouched).first)
            assertEquals(hook, store.creds.smartLightsWebhookUrl)
            assertEquals("http://192.168.4.50:8780", store.creds.homeCacheServerUrl)
            assertEquals("https://relay.example.test/t", store.creds.watchPartyRelayUrl)
            assertEquals("https://skip.example.test/list.json?sig=S", skipSaved.toString())

            val newHook = "https://hooks2.example.test/abc"
            val replace = "revision=${store.rev}&smart_lights_webhook=${enc(newHook)}&home_cache_url=&home_cache_url_clear=1"
            assertEquals(200, post(s, replace).first)
            assertEquals(newHook, store.creds.smartLightsWebhookUrl)
            assertEquals("", store.creds.homeCacheServerUrl)
            assertEquals("https://relay.example.test/t", store.creds.watchPartyRelayUrl)

            assertEquals(200, post(s, "revision=${store.rev}&family_skip_list_url_clear=1").first)
            assertEquals("", skipSaved.toString())
        } finally {
            s.stop()
        }
    }

    // ---- one synchronization boundary: revision check + data ----

    private fun importSetup(s: LanConfigServer, json: String): Pair<Int, String> =
        http.newCall(
            Request.Builder().url("http://127.0.0.1:${s.boundPort}/api/import-setup")
                .header("X-GlassPlayer-Token", s.sessionToken)
                .post(json.toRequestBody("application/json".toMediaType())).build()
        ).execute().use { it.code to it.body!!.string() }

    private fun importJson(homeCache: String) =
        """{"schema":"glassplayer-setup-v1","keysIncluded":true,"homeCacheUrl":"$homeCache"}"""

    /** Runs [block] on a thread; returns a latch (released when done) and the result holder. */
    private fun <T> async(block: () -> T): Pair<java.util.concurrent.CountDownLatch, java.util.concurrent.atomic.AtomicReference<Result<T>>> {
        val done = java.util.concurrent.CountDownLatch(1)
        val out = java.util.concurrent.atomic.AtomicReference<Result<T>>()
        Thread { out.set(runCatching(block)); done.countDown() }.apply { isDaemon = true }.start()
        return done to out
    }

    @Test
    fun importSetup_and_save_areMutuallyExclusive_andGetWaitsForBoth() {
        val store = Store(HubCredentials())
        // No session token: this test is about the lock. With single-use links the waiting import would
        // rightly get 403 (see SetupLinkSingleUseTest).
        val s = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),keyStore = store, port = 0, requireSessionToken = false)
        try {
            s.start()
            val entered = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            val first = java.util.concurrent.atomic.AtomicBoolean(true)
            store.onHomeCacheWrite = {
                if (first.getAndSet(false)) { entered.countDown(); release.await(10, java.util.concurrent.TimeUnit.SECONDS) }
            }
            // /save is now parked INSIDE its critical section (in a store write).
            val (saveDone, saveOut) = async { post(s, "revision=0&home_cache_url=${enc("http://save.example:1")}") }
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))

            val (importDone, importOut) = async { importSetup(s, importJson("http://imported.example:2")) }
            val (getDone, getOut) = async { get(s, "/more") }
            // Neither may proceed while the save holds the lock: nothing applied, no page rendered.
            assertFalse(importDone.await(600, java.util.concurrent.TimeUnit.MILLISECONDS))
            assertFalse(getDone.await(100, java.util.concurrent.TimeUnit.MILLISECONDS))
            assertEquals("", store.creds.homeCacheServerUrl)

            release.countDown()
            assertTrue(saveDone.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(importDone.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(getDone.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(200, saveOut.get().getOrThrow().first)
            assertEquals(200, importOut.get().getOrThrow().first)
            // Save then import, never interleaved: the imported value wins.
            assertEquals("http://imported.example:2", store.creds.homeCacheServerUrl)
            // Snapshot pairing: the GET and the import contend for the same lock, so the GET may run
            // after /save but before the import (acquisition order is not deterministic). Its revision
            // must therefore be a coherent snapshot: past the parked /save (> 0) and never ahead of the store.
            val page = getOut.get().getOrThrow()
            val pageRev = Regex("""name="revision" value="(\d+)"""").find(page)?.groupValues?.get(1)?.toLong()
            assertNotNull("page must carry a revision field", pageRev)
            assertTrue("GET rendered before parked /save finished: rev=$pageRev", pageRev!! > 0)
            assertTrue("GET revision $pageRev ahead of store ${store.rev}", pageRev <= store.rev)
        } finally {
            s.stop()
        }
    }

    @Test
    fun saveFormPreparedBeforeImport_isRejected409_andImportedValueKept() {
        val store = Store(HubCredentials(homeCacheServerUrl = "http://old.example:1"))
        withServer(store) { s ->
            val preparedRevision = store.rev
            val (code, _) = importSetup(s, importJson("http://imported.example:2"))
            assertEquals(200, code)
            assertTrue(store.rev > preparedRevision)
            val (saveCode, body) = post(s, "revision=$preparedRevision&home_cache_url=${enc("http://stale.example:3")}&rd_api_key=SHOULD_NOT_STORE")
            assertEquals(409, saveCode)
            assertTrue(body.contains("Not saved"))
            assertEquals("http://imported.example:2", store.creds.homeCacheServerUrl)
            assertFalse(store.creds.rdAccessToken == "SHOULD_NOT_STORE")
        }
    }

    @Test
    fun importSuccess_reportsFreshRevision_andReloadNote_evenForKeyOnlyRestore() {
        val store = Store(HubCredentials())
        withServer(store) { s ->
            val before = store.rev
            // Key-only backup: no URL setter runs, yet open forms must still be invalidated.
            val (code, body) = importSetup(s, """{"schema":"glassplayer-setup-v1","keysIncluded":true,"rdApiKey":"RD_X"}""")
            assertEquals(200, code)
            assertTrue(store.rev > before)
            val j = org.json.JSONObject(body)
            assertEquals(store.rev, j.getLong("revision"))
            assertTrue(j.getString("message").contains("scan the new code"))
            // A form rendered before the restore is stale; a fresh one carries the new revision.
            assertEquals(409, post(s, "revision=$before").first)
            assertTrue(get(s, "/more").contains("""name="revision" value="${store.rev}""""))
            assertEquals(200, post(s, "revision=${store.rev}").first)
        }
    }

    // ---- page content ----

    @Test
    fun page_neverContainsStoredCredentialUrlParts_onlyLabelsAndRevision() {
        val skip = "https://user:pw@skip.example.test/p/SKIPTOKEN.json?sig=SKIPSECRET"
        val store = Store(
            HubCredentials(
                scraperBaseUrls = listOf(one, two, three, "https://plain.example.test"),
                smartLightsWebhookUrl = hook,
                homeCacheServerUrl = "http://nas.example.test:8780/cache/HOMETOKEN",
                watchPartyRelayUrl = "https://relay.example.test/RELAYTOKEN?q=RELAYQ"
            )
        )
        store.rev = 7
        val s = server(store, skip = { skip })
        try {
            s.start()
            val freshPage = get(s, "/more") // must be fetched before the save bumps the revision
            val (saveCode, saveBody) = post(s, listForm(store, 0, 1, 2, 3))
            assertEquals(200, saveCode)
            val pages = listOf(freshPage, saveBody)
            for (page in pages) {
                for (leak in listOf(
                    "path@one", "path@two", "TOKEN123", "manifest.json", "SECRETHOOK987", "HOOKSIG", "HOMETOKEN",
                    "RELAYTOKEN", "RELAYQ", "SKIPTOKEN", "SKIPSECRET", "user:pw", "[redacted]"
                )) assertFalse("page leaked $leak", page.contains(leak))
                // one/two carry an '@' outside the authority (ambiguous boundary) -> safeUrlLabel fails closed
                // to "hidden", so no host from them may appear on the page.
                assertTrue(page.contains("hidden"))
                assertFalse(page.contains("https://a.example"))
                assertFalse(page.contains("https://b.example"))
                assertTrue(page.contains("https://plain.example.test"))
                assertTrue(page.contains("""name="scraper_keep" value="3""""))
                assertFalse(page.contains("""name="scraper_keep" value="4""""))
            }
            // Fresh page carries the revision it was rendered at; after a save the re-rendered page carries the new one.
            assertTrue(pages[0].contains("""name="revision" value="7""""))
            assertTrue(pages[1].contains("""name="revision" value="${store.rev}""""))
        } finally {
            s.stop()
        }
    }

    @Test
    fun unparseableStoredUrl_isLabelledHidden() {
        val weird = "https://example.test/a b\"c<d>?x=SECRET456"
        val store = Store(HubCredentials(scraperBaseUrls = listOf(weird)))
        withServer(store) { s ->
            val page = get(s, "/more")
            assertFalse(page.contains("SECRET456"))
            assertTrue(page.contains("hidden"))
        }
    }

    // ---- phone paste-keys flow ----

    @Test
    fun pastedKeysAreStored_blankKeyFieldKeepsStoredKey() {
        val store = Store(HubCredentials(rdAccessToken = "RD_OLD", scraperBaseUrls = listOf(one)))
        withServer(store) { s ->
            val form = "revision=${store.rev}&scraper_list_present=1&scraper_keep=0&rd_api_key=RD_NEW&torbox_api_key=TB_1&alldebrid_api_key=AD_1"
            assertEquals(200, post(s, form).first)
            assertEquals("RD_NEW", store.creds.rdAccessToken)
            assertEquals("TB_1", store.creds.torBoxApiKey)
            assertEquals("AD_1", store.creds.allDebridApiKey)
            assertEquals(listOf(one), store.creds.scraperBaseUrls)

            assertEquals(200, post(s, "revision=${store.rev}&rd_api_key=&torbox_api_key=&alldebrid_api_key=").first)
            assertEquals("RD_NEW", store.creds.rdAccessToken)
            assertEquals("TB_1", store.creds.torBoxApiKey)
            assertEquals("AD_1", store.creds.allDebridApiKey)
        }
    }

    @Test
    fun formPairs_preserveDuplicatesAndOrder() {
        assertEquals(
            listOf("a" to "1", "a" to "2", "b" to "x y"),
            LanConfigServer.parseFormPairs("a=1&a=2&b=x+y")
        )
        assertEquals(mapOf("a" to "2", "b" to "x y"), LanConfigServer.parseFormUrlEncoded("a=1&a=2&b=x+y"))
    }
}
