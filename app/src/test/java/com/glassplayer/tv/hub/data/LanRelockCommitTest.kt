package com.glassplayer.tv.hub.data

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.glassplayer.tv.StandaloneViewerGate
import com.glassplayer.tv.storedPinLocked
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.URLEncoder
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The launch PIN lock is checked again at the moment a phone request writes or replies. */
@RunWith(RobolectricTestRunner::class)
class LanRelockCommitTest {

    private class Store(@Volatile var creds: HubCredentials) : CredentialStore {
        @Volatile var rev = 0L
        @Volatile var writes = 0
        override fun getCredentials() = creds
        override fun saveRdClientCreds(clientId: String, clientSecret: String) { writes++ }
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) { writes++ }
        override fun setRdApiKey(apiKey: String) { writes++; creds = creds.copy(rdAccessToken = apiKey) }
        override fun setBackupRdApiKey(key: String?) { writes++ }
        override fun updateExtendedLanConfig(
            traktClientId: String?, traktClientSecret: String?, preferredSubtitleLang: String?,
            tvSupportsDolbyVision: Boolean?
        ) { writes++ }
        override fun getConfigRevision() = rev
        override fun bumpConfigRevision() { writes++; rev++ }
        override fun updateFromLanConfig(
            openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
            scraperUrls: List<String>?, watchRegion: String?
        ) {
            writes++
            if (scraperUrls != null) creds = creds.copy(scraperBaseUrls = scraperUrls)
        }
    }

    private val storedSecret = "STOREDSECRET0123456789ABCDEF"
    private val newKey = "NEWFAKEKEY0123456789ABCDEFGH"
    private val backup = """{"schema":"glassplayer-setup-v1","keysIncluded":true,"rdApiKey":"$newKey"}"""
    private val http = OkHttpClient()

    private class Reply(val code: Int, val body: String)

    private fun store() = Store(
        HubCredentials(rdAccessToken = storedSecret, scraperBaseUrls = listOf("https://a.example.invalid/$storedSecret"))
    )

    private fun withServer(store: Store, gate: LanViewerGate, block: (LanConfigServer) -> Unit) {
        val server = LanConfigServer(
            keyStore = store, port = 0, bindAddress = InetAddress.getLoopbackAddress(),
            tvLanguageProvider = { "en-US" }, viewer = gate
        )
        try {
            server.start()
            block(server)
        } finally {
            server.stop()
        }
    }

    private fun call(s: LanConfigServer, path: String, body: String? = null, type: String = "application/x-www-form-urlencoded"): Reply {
        val request = Request.Builder().url("http://127.0.0.1:${s.boundPort}$path")
            .header("X-GlassPlayer-Token", s.sessionToken)
        if (body != null) request.post(body.toRequestBody(type.toMediaType()))
        return http.newCall(request.build()).execute().use { Reply(it.code, it.body!!.string()) }
    }

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

    @Test
    fun standaloneGateRefusesLockedAndUnknownViewers() {
        for ((kids, locked) in listOf<Pair<Boolean?, Boolean?>>(false to true, false to null, null to false)) {
            val gate = StandaloneViewerGate({ kids }, { locked })
            var ran = false
            for (action in LanAction.entries) {
                val expected = if (kids == null) LanRefusal.KIDS else LanRefusal.LOCKED
                assertEquals(expected, gate.act(0L, action) { ran = true })
            }
            if (locked != false) assertEquals(LanRefusal.LOCKED, gate.commit { ran = true })
            assertFalse(ran)
        }
    }

    @Test
    fun aLockArrivingAfterTheFirstCheckStopsEveryWriteAndKeepsTheLink() {
        val json = "application/json"
        val form = "application/x-www-form-urlencoded"
        val routes = listOf(
            Triple("/save", "revision=0&rd_api_key=$newKey", form),
            Triple("/save", "revision=0&rd_backup_api_key=$newKey", form),
            Triple("/connect", "value=" + enc("https://b.example.invalid"), form),
            Triple("/connect", "value=$newKey", form),
            Triple("/connect", "value=" + enc(backup), form),
            Triple("/api/import-setup", backup, json),
            Triple("/build-sources", "x=1", form)
        )
        for ((path, body, type) in routes) {
            var locked = false
            val store = store()
            val before = store.creds
            withServer(store, StandaloneViewerGate({ false }, { locked })) { s ->
                // Runs after the route's first lock check, before its body is read.
                s.onStamped = { locked = true }
                val token = s.sessionToken
                val reply = call(s, path, body, type)
                assertTrue("$path $body", reply.body.contains(LanRefusal.LOCKED.message))
                // /build-sources answers 200 with the locked page; the others answer 403.
                if (path != "/build-sources") assertEquals(path, 403, reply.code)
                assertEquals("$path $body", 0, store.writes)
                assertEquals(before, store.creds)
                assertEquals(path, token, s.sessionToken)

                locked = false
                s.onStamped = null
                assertEquals("$path $body", 200, call(s, path, body, type).code)
            }
        }
    }

    @Test
    fun secretBearingRepliesAreWithheldWhenTheLockArrivesLate() {
        val routes = listOf<Pair<String, String?>>(
            "/more" to null,
            "/api/sync" to null,
            "/api/export-setup" to null,
            "/api/sync/request" to "",
            "/api/export-setup/request?includeKeys=1" to ""
        )
        for ((path, body) in routes) {
            var locked = false
            withServer(store(), StandaloneViewerGate({ false }, { locked })) { s ->
                s.onStamped = { locked = true }
                val reply = call(s, path, body)
                assertEquals(path, 403, reply.code)
                assertTrue(path, reply.body.contains(LanRefusal.LOCKED.message))
                assertFalse(path, reply.body.contains(storedSecret))
            }
        }
    }

    @Test
    fun anUnlockedButStaleWriteStillPersists() {
        var generation = 0L
        val gate = object : LanViewerGate {
            override fun generation() = generation
            override fun act(stamp: Long, action: LanAction, effect: () -> Unit): LanRefusal? {
                if (stamp != generation) return LanRefusal.STALE
                effect()
                return null
            }
            override fun setupSaved(stamp: Long, publish: (HubCredentials) -> Unit) = Unit
        }
        val store = store()
        withServer(store, gate) { s ->
            s.onStamped = { generation++ }
            assertEquals(200, call(s, "/save", "revision=0&rd_api_key=$newKey").code)
            assertEquals(newKey, store.creds.rdAccessToken)
        }
    }

    @Test
    fun thePinLockReadsWhatSecureKeyStoreWritesAndCreatesNoProfileFile() {
        val provider = FakeKeyStoreProvider()
        Security.addProvider(provider)
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val index = File(context.filesDir, ProfileStore.INDEX_FILE_NAME)
            val keys = SecureKeyStore(context)
            val kid = "p_adult"
            assertEquals(false, storedPinLocked(context))

            // Active profile id and PIN hash names.
            keys.setActiveProfileId(kid)
            assertNull(storedPinLocked(context)) // nobody stored this profile
            assertFalse(index.exists())
            index.writeText(
                ProfileStore.encodeProfilesJson(listOf(UserProfile(id = kid, name = "Adult", avatarColorHex = 1L)))
            )
            assertEquals(false, storedPinLocked(context))
            keys.setProfilePinHash(kid, "fake-hash")
            assertEquals(true, storedPinLocked(context))

            // Unlock and grace window names: only a correct read of both lifts or restores the lock.
            Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 7)
            keys.setPinUnlock("7|${SystemClock.elapsedRealtime()}|$kid")
            keys.setPinGraceWindow("1h")
            assertEquals(false, storedPinLocked(context))
            keys.setPinGraceWindow("every_time")
            assertEquals(true, storedPinLocked(context))

            index.delete()
            keys.setActiveProfileId(CredentialStore.DEFAULT_PROFILE_ID)
            keys.setProfilePinHash(CredentialStore.DEFAULT_PROFILE_ID, "fake-hash")
            assertEquals(true, storedPinLocked(context))
            assertFalse(index.exists())
        } finally {
            Security.removeProvider(provider.name)
        }
    }
}

/** An in-memory "AndroidKeyStore", which the JVM does not have. */
private val fakeKeys = HashMap<String, SecretKey>()

class FakeKeyStoreProvider : Provider("AndroidKeyStore", 1.0, "test only") {
    init {
        put("KeyStore.AndroidKeyStore", FakeKeyStoreSpi::class.java.name)
        put("KeyGenerator.AES", FakeAesGeneratorSpi::class.java.name)
    }
}

class FakeAesGeneratorSpi : KeyGeneratorSpi() {
    override fun engineInit(random: SecureRandom?) = Unit
    override fun engineInit(params: AlgorithmParameterSpec?, random: SecureRandom?) = Unit
    override fun engineInit(keysize: Int, random: SecureRandom?) = Unit
    override fun engineGenerateKey(): SecretKey =
        SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES")
            .also { fakeKeys["glassplayer_hub_aes_gcm_v1"] = it }
}

class FakeKeyStoreSpi : KeyStoreSpi() {
    override fun engineGetKey(alias: String, password: CharArray?): Key? = fakeKeys[alias]
    override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null
    override fun engineGetCertificate(alias: String?): Certificate? = null
    override fun engineGetCreationDate(alias: String?): Date? = null
    override fun engineSetKeyEntry(alias: String?, key: Key?, password: CharArray?, chain: Array<out Certificate>?) = Unit
    override fun engineSetKeyEntry(alias: String?, key: ByteArray?, chain: Array<out Certificate>?) = Unit
    override fun engineSetCertificateEntry(alias: String?, cert: Certificate?) = Unit
    override fun engineDeleteEntry(alias: String?) = Unit
    override fun engineAliases(): Enumeration<String> = Collections.enumeration(fakeKeys.keys)
    override fun engineContainsAlias(alias: String?) = alias in fakeKeys
    override fun engineSize() = fakeKeys.size
    override fun engineIsKeyEntry(alias: String?) = alias in fakeKeys
    override fun engineIsCertificateEntry(alias: String?) = false
    override fun engineGetCertificateAlias(cert: Certificate?): String? = null
    override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
    override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
}
