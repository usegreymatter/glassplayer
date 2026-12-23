package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.SetupSession
import com.glassplayer.tv.hub.data.SetupSessionStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Root cause: the phone setup token lived only in memory and was minted in the LanConfigServer
 * constructor, so every app restart (new server instance) rotated it and broke the open phone page.
 */
class SetupSessionPersistenceTest {

    /** Survives "restarts": the SAME instance is handed to each new server/session. */
    private class FakeStore : CredentialStore, SetupSessionStore {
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

    private val ttl = 30L * 60L * 1000L
    private var wall = 5_000_000_000L

    /** A restarted process has a fresh monotonic clock (starts near 0) but the same wall clock. */
    private fun session(store: FakeStore, mono: () -> Long = { 1_000L }) =
        SetupSession(store, mono, ttl) { wall }

    @Test
    fun token_persistsAcrossSimulatedRestart() {
        val store = FakeStore()
        val before = session(store).token
        wall += 5 * 60_000L // five minutes later the app is restarted
        val after = session(store, mono = { 42L }).token
        assertEquals(before, after)
        assertTrue(after.matchesToken(session(store, mono = { 42L })))
    }

    private fun String.matchesToken(s: SetupSession) = s.matches(this)

    @Test
    fun server_exposesSameToken_afterRestart() {
        val store = FakeStore()
        val first = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),keyStore = store, port = 0).sessionToken
        val second = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),keyStore = store, port = 0).sessionToken
        assertEquals(first, second)
    }

    @Test
    fun token_rotatesOnExplicitReset_andNewOneSurvivesRestart() {
        val store = FakeStore()
        val s = session(store)
        val old = s.token
        s.reset()
        assertNotEquals(old, s.token)
        assertFalse(s.matches(old))
        assertEquals(s.token, session(store).token)
    }

    @Test
    fun server_resetSessionToken_rotates() {
        val store = FakeStore()
        val server = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),keyStore = store, port = 0)
        val old = server.sessionToken
        server.resetSessionToken()
        assertNotEquals(old, server.sessionToken)
        assertEquals(server.sessionToken, LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),keyStore = store, port = 0).sessionToken)
    }

    @Test
    fun token_rotatesOnExpiry_acrossRestart() {
        val store = FakeStore()
        val old = session(store).token
        wall += ttl + 1L // older than the TTL by the time the app is opened again
        assertNotEquals(old, session(store).token)
    }

    @Test
    fun token_rotatesOnExpiry_inProcess() {
        val store = FakeStore()
        var mono = 1_000L
        val s = session(store) { mono }
        val old = s.token
        mono += ttl + 1L
        s.rotateIfExpired()
        assertNotEquals(old, s.token)
        assertFalse(s.matches(old))
    }

    @Test
    fun authDoesNotExtendTheTtl_inProcessOrPersisted() {
        val store = FakeStore()
        var mono = 1_000L
        val s = session(store) { mono }
        val token = s.token
        wall += ttl - 60_000L
        mono += ttl - 60_000L
        assertTrue(s.matches(token))
        wall += 60_001L // just beyond the expiry set at mint time
        mono += 60_001L
        assertFalse(s.matches(token))
        assertNotEquals(token, session(store).token)
    }

    @Test
    fun consume_killsTheToken_andTheSpentOneDoesNotComeBackAfterRestart() {
        val store = FakeStore()
        val s = session(store)
        val old = s.token
        s.consume()
        assertFalse(s.matches(old))
        assertNotEquals(old, session(store).token)
    }

    /** An apply() can be lost with the process, which would bring a spent token back. Needs a device to run. */
    @Test
    fun theSecureStoreWritesTheSessionSynchronously() {
        val source = listOf("src/main/java", "app/src/main/java")
            .map { java.io.File("$it/com/glassplayer/tv/hub/data/SecureKeyStore.kt") }.first { it.isFile }.readText()
        val writer = source.lineSequence().first { it.contains("override fun setSetupSession(") }
        assertTrue(writer, writer.contains("commitEncrypted("))
    }

    @Test
    fun corruptOrForeignSlot_isIgnored_andReplaced() {
        val store = FakeStore().apply { slot = "garbage" }
        val t = session(store).token
        assertEquals(32, t.length)
        assertEquals(t, session(store).token)
    }

    @Test
    fun storeWithoutSlot_stillWorks_inMemoryOnly() {
        val plain = object : CredentialStore {
            override fun getCredentials() = HubCredentials()
            override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
            override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
            override fun updateFromLanConfig(
                openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
                scraperUrls: List<String>?, watchRegion: String?
            ) {}
        }
        val s = SetupSession(plain, { 1L }, ttl) { wall }
        assertTrue(s.matches(s.token))
    }
}
