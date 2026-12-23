package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.AutoSourceLinks
import com.glassplayer.tv.hub.data.AutoSourceOutcome
import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.SourceConfig
import com.glassplayer.tv.hub.data.SourceTemplate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Root cause (r6): the background source sync decided "no user links" and wrote under its own monitor
 * while the phone page's /save used another lock, so a user link saved between the check and the write
 * was silently overwritten by the auto-built links. Both now share ONE lock (SettingsWriteLock).
 * These tests force the exact interleavings deterministically with latches (no sleeps decide the result).
 */
class SourceSyncRaceTest {

    private val config = SourceConfig(0, listOf(SourceTemplate("a", "Source A", "https://example.invalid/{rd_key}/m.json")))
    // Test bug (r6b): this was the template without its "/m.json" suffix; buildAddons(key) yields the full URL.
    private val built = "https://example.invalid/KEY1/m.json"
    private val userLink = "https://user.example.invalid/mytoken"

    /** Pauses the first [getAutoSourceHashes] call (made after the creds were read) until [release]. */
    private class GatedStore : CredentialStore {
        @Volatile var creds = HubCredentials(rdAccessToken = "KEY1", rdTokenExpiresAtMs = Long.MAX_VALUE)
        @Volatile var hashes: Set<String> = emptySet()
        @Volatile var rev = 0L
        val syncHasRead = CountDownLatch(1)
        val release = CountDownLatch(1)
        @Volatile var gate = true

        override fun getCredentials(): HubCredentials =
            creds.copy(autoFilmSources = AutoSourceLinks.allAuto(creds.scraperBaseUrls, hashes))
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun getConfigRevision(): Long = rev
        override fun bumpConfigRevision() { rev++ }
        override fun getAutoSourceHashes(): Set<String> {
            if (gate) {
                gate = false
                syncHasRead.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
            return hashes
        }
        override fun setAutoSourceHashes(hashes: Set<String>) { this.hashes = hashes }
        override fun updateFromLanConfig(
            openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
            scraperUrls: List<String>?, watchRegion: String?
        ) {
            if (scraperUrls != null) creds = creds.copy(scraperBaseUrls = scraperUrls)
        }
    }

    /** A save critical section exactly as /save runs it: under the server's saveLock. */
    private fun userSave(srv: LanConfigServer, store: CredentialStore) =
        synchronized(srv.saveLock) {
            store.updateFromLanConfig(scraperUrls = listOf(userLink))
            store.bumpConfigRevision()
        }

    @Test fun userSaveDuringBackgroundSync_userLinkSurvives() {
        val store = GatedStore()
        val srv = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),keyStore = store, port = 0)
        val syncResult = AtomicReference<AutoSourceOutcome>()
        val sync = Thread { syncResult.set(AutoSourceLinks.ensure(store, config)) }
        sync.start()
        assertTrue(store.syncHasRead.await(10, TimeUnit.SECONDS)) // sync has read "no links", is mid-decision

        val saveDone = CountDownLatch(1)
        val save = Thread { userSave(srv, store); saveDone.countDown() }
        save.start()
        // Fixed code: /save must wait for the sync's critical section. (Old code: it ran straight through.)
        assertFalse("/save ran inside the sync's read->write window", saveDone.await(300, TimeUnit.MILLISECONDS))
        store.release.countDown()
        sync.join(10_000); save.join(10_000)

        assertEquals(listOf(userLink), store.creds.scraperBaseUrls) // user link wins, never overwritten
        assertEquals(AutoSourceOutcome.CREATED, syncResult.get())
    }

    @Test fun userSaveBeforeSyncDecides_syncSeesUserLinkAndWritesNothing() {
        val store = GatedStore().also { it.gate = false }
        val srv = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),keyStore = store, port = 0)
        val saveHolds = CountDownLatch(1)
        val saveMayFinish = CountDownLatch(1)
        val save = Thread {
            synchronized(srv.saveLock) {
                saveHolds.countDown()
                saveMayFinish.await(10, TimeUnit.SECONDS)
                store.updateFromLanConfig(scraperUrls = listOf(userLink))
            }
        }
        save.start()
        assertTrue(saveHolds.await(10, TimeUnit.SECONDS))
        val syncResult = AtomicReference<AutoSourceOutcome>()
        val sync = Thread { syncResult.set(AutoSourceLinks.ensure(store, config)) }
        sync.start()
        sync.join(300) // must still be blocked on the save's lock
        assertTrue("sync did not wait for the in-flight save", sync.isAlive)
        saveMayFinish.countDown()
        save.join(10_000); sync.join(10_000)

        assertEquals(AutoSourceOutcome.USER_LINKS_PRESENT, syncResult.get()) // re-checked inside the lock
        assertEquals(listOf(userLink), store.creds.scraperBaseUrls)
        assertTrue(store.hashes.isEmpty())
    }

    @Test fun syncChangeBumpsRevisionSoStaleFormsAreRejected() {
        val store = GatedStore().also { it.gate = false }
        assertEquals(0L, store.rev)
        assertEquals(AutoSourceOutcome.CREATED, AutoSourceLinks.ensure(store, config))
        assertEquals(listOf(built), store.creds.scraperBaseUrls)
        assertEquals(1L, store.rev)
        assertEquals(AutoSourceOutcome.UNCHANGED, AutoSourceLinks.ensure(store, config))
        assertEquals(1L, store.rev) // no change, no bump
    }
}
