package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.AutoSourceOutcome
import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.PhoneLinkReset
import com.glassplayer.tv.hub.data.SetupReadiness
import com.glassplayer.tv.hub.data.SetupSessionStore
import com.glassplayer.tv.hub.data.SourceConfigManager
import com.glassplayer.tv.hub.data.SourceConfigParser
import com.glassplayer.tv.hub.data.SourceConfigReject
import com.glassplayer.tv.hub.data.SourceConfigResult
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.data.sourceBuildSectionHtml
import com.glassplayer.tv.hub.home.mergeRowPage
import com.glassplayer.tv.hub.policy.AdmitSource
import com.glassplayer.tv.hub.policy.admit
import com.glassplayer.tv.hub.ui.addonRowTitle
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** r6b regression tests for the review's MINOR/NIT items. Each states the root cause it pins. */
class R6bRegressionTest {

    // Root cause: mergeRowPage capped at 200 BEFORE the viewer gate, so titles a Kids viewer may not see
    // used up the slots and the visible Kids row ended short (here: empty) of the cap.
    private fun movie(id: Int, cert: String?, genre: String) =
        MediaItemMeta(tmdbId = id, mediaType = "movie", title = "M$id", posterPath = "/p.jpg", genres = listOf(genre), certification = cert)

    @Test fun mergeRowPage_capsAfterAdmit_soKidsTitlesBeyondTheCapSurvive() {
        val kid = UserProfile(id = "k", name = "Kid", isKids = true)
        val blocked = (1..250).map { movie(it, "R", "Action") }
        val safe = (1001..1050).map { movie(it, "PG", "Family") }
        val merged = mergeRowPage(emptyList(), blocked + safe) { admit(it, kid, AdmitSource.RAW) }
        assertEquals(safe.map { it.tmdbId }, merged.map { it.tmdbId }) // old order (take(200) then admit) gave []
        val adult = mergeRowPage(emptyList(), blocked + safe) // default admitter: plain cap still holds
        assertEquals(200, adult.size)
    }

    // Root cause: the addon row title fell back to the stored URL, which embeds the debrid key for auto-built links.
    @Test fun addonRowTitle_neverShowsAnAutoBuiltUrl() {
        val url = "https://example.invalid/SECRETKEY/m.json"
        assertEquals("Film source 2 (auto)", addonRowTitle(1, url, null, autoBuilt = true))
        assertEquals("Film source 1 (auto)", addonRowTitle(0, url, "  ", autoBuilt = true))
        assertEquals("Source A", addonRowTitle(0, url, "Source A", autoBuilt = true))
        assertEquals(url, addonRowTitle(0, url, null, autoBuilt = false)) // a user's own link is still theirs to see
    }

    // Root cause: the label carried its own check while CompactStatusPill appends one for active chips.
    @Test fun tmdbChip_hasNoCheckmarkOfItsOwn() {
        assertFalse(SetupReadiness.tmdbChipLabel(HubCredentials(builtInTmdbKey = "b")).contains("✓"))
    }

    // Root cause: the outcome banner and the "ready" chip were separate emitters of the same message.
    @Test fun buildSection_readyMessageRendersOnce() {
        for (o in listOf(AutoSourceOutcome.CREATED, AutoSourceOutcome.REPLACED, AutoSourceOutcome.UNCHANGED)) {
            val html = sourceBuildSectionHtml(o, showBuildButton = false, filmSourcesReady = true)
            assertEquals(o.name, 1, Regex("Film sources: ready").findAll(html).count())
        }
        // Without a build outcome (plain page load) the chip still shows exactly once.
        assertEquals(1, Regex("Film sources: ready").findAll(sourceBuildSectionHtml(null, false, true)).count())
        assertEquals(0, Regex("Film sources: ready").findAll(sourceBuildSectionHtml(null, false, false)).count())
    }

    // ---- signed config ----

    private val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val pub = Base64.getEncoder().encodeToString(kp.public.encoded)
    private fun sig(body: ByteArray) = Base64.getEncoder().encodeToString(
        Signature.getInstance("SHA256withECDSA").run { initSign(kp.private); update(body); sign() }
    )

    // Root cause: a validly signed config with no sources parsed Ok and would replace the cached last-good one.
    @Test fun parser_rejectsSignedConfigWithNoSources() {
        val body = """{"schema":"glassplayer-sources-v1","minVersion":0,"sources":[]}""".toByteArray()
        assertEquals(
            SourceConfigResult.Rejected(SourceConfigReject.BAD_FORMAT),
            SourceConfigParser.verifyAndParse(body, sig(body), pub, 112)
        )
    }

    // Root cause: the config client followed https -> http redirects (a downgrade of a signed-config fetch).
    @Test fun configClient_doesNotFollowSslRedirects() {
        val c = SourceConfigManager.hardenedClient(OkHttpClient())
        assertFalse(c.followSslRedirects)
        assertTrue(c.followRedirects) // plain https -> https redirects are still fine
        assertNull(c.cache)
    }

    // ---- Reset phone link ----

    // Root cause: resetSessionToken() existed but nothing called it, so a leaked setup link could not be revoked.
    private class Store : CredentialStore, SetupSessionStore {
        var slot: String? = null
        override fun getCredentials() = HubCredentials()
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun updateFromLanConfig(
            openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
            scraperUrls: List<String>?, watchRegion: String?
        ) {}
        override fun getSetupSession() = slot
        override fun setSetupSession(value: String?) { slot = value }
    }

    @Test fun phoneLinkReset_noServer_clearsPersistedSessionAndReturnsNull() {
        val store = Store().also { it.slot = "stale" }
        assertNull(PhoneLinkReset.rotate(null, store))
        assertNull(store.slot)
    }

    @Test fun phoneLinkReset_runningServer_rotatesTokenAndReturnsNewUrl() {
        val store = Store()
        val srv = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),keyStore = store, port = 0)
        srv.start()
        try {
            val oldToken = srv.sessionToken
            val oldUrl = srv.localUrl()
            val newUrl = PhoneLinkReset.rotate(srv, store)
            assertNotEquals(oldToken, srv.sessionToken)
            assertEquals(srv.localUrl(), newUrl)
            assertNotEquals(oldUrl, newUrl)
            assertFalse(srv.localUrl().contains(oldToken))
        } finally {
            srv.stop()
        }
    }

    // ---- wiring guards (source-level; the Compose screens have no JVM harness) ----

    private fun src(rel: String): String {
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        return File(dir, "com/glassplayer/tv/hub/$rel").readText()
    }

    @Test fun settingsPhoneSetup_hasResetButtonWiredToTheViewModel() {
        assertTrue(src("ui/SettingsPhoneLink.kt").contains("R.string.phone_reset_link)"))
        val strings = listOf(File("src/main/res/values/strings.xml"), File("app/src/main/res/values/strings.xml")).first { it.exists() }
        assertTrue(strings.readText().contains("<string name=\"phone_reset_link\">Reset phone link</string>"))
        assertTrue(src("ui/HubSettingsScreen.kt").contains("ResetPhoneLinkRow(onResetPhoneLink"))
        assertTrue(src("ui/GlassHubNavHost.kt").contains("onResetPhoneLink = viewModel::resetPhoneLink"))
        assertTrue(src("ui/HubViewModelPhoneLink.kt").contains("PhoneLinkReset.rotate"))
    }

    @Test fun classicHome_reusesTheSamePaginatorAndKidsComponent_andTheReadinessRule() {
        val classic = src("ui/HubHomeScreen.kt")
        assertTrue(classic.contains("requestPageOnFocus")) // -> requestRowPageIfNeeded, same as the spatial stage
        assertTrue(classic.contains("emptyHomeItem(")) // -> KidsSetupMessage, same as the spatial stage
        assertTrue(src("ui/HomeRowPaging.kt").contains("requestRowPageIfNeeded("))
        assertTrue(src("ui/KidsEmptyHome.kt").contains("KidsSetupMessage()"))
        for (f in listOf("ui/HubHomeScreen.kt", "ui/SpatialCinemaStageHome.kt")) {
            val s = src(f)
            assertTrue("$f uses SetupReadiness.isReady", s.contains("SetupReadiness.isReady(state.credentials)"))
            assertFalse("$f still hand-rolls needsSetup", s.contains("scraperBaseUrls.isEmpty()"))
        }
    }

    @Test fun backgroundSyncAndPhoneSave_shareOneLock() {
        assertTrue(src("data/LanConfigServer.kt").contains("saveLock: Any = SettingsWriteLock.lock"))
        assertTrue(src("data/AutoSourceLinks.kt").contains("synchronized(SettingsWriteLock.lock)"))
    }
}
