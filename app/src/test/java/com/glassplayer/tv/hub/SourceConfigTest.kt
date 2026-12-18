package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.SourceConfigManager
import com.glassplayer.tv.hub.data.SourceConfigParser
import com.glassplayer.tv.hub.data.SourceConfigReject
import com.glassplayer.tv.hub.data.SourceConfigResult
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class SourceConfigTest {
    private fun keyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    private fun pubB64(k: KeyPair) = Base64.getEncoder().encodeToString(k.public.encoded)

    private fun sign(k: KeyPair, body: ByteArray): String = Base64.getEncoder().encodeToString(
        Signature.getInstance("SHA256withECDSA").run { initSign(k.private); update(body); sign() }
    )

    private fun doc(
        template: String = "https://example.invalid/{rd_key}/manifest.json",
        minVersion: Int = 100
    ) = """{"schema":"glassplayer-sources-v1","minVersion":$minVersion,
        "sources":[{"id":"a","name":"Source A","template":"$template"}]}""".toByteArray()

    @Test fun validSignatureAccepted_andUrlBuiltWithKey() {
        val k = keyPair(); val body = doc()
        val r = SourceConfigParser.verifyAndParse(body, sign(k, body), pubB64(k), 111)
        val cfg = (r as SourceConfigResult.Ok).config
        val addons = cfg.buildAddons("KEY 1/x")
        assertEquals("Source A", addons.single().name)
        assertEquals("https://example.invalid/KEY%201%2Fx/manifest.json", addons.single().url)
        assertTrue(cfg.buildAddons("  ").isEmpty())
        assertFalse(addons.single().toString().contains("KEY"))
    }

    @Test fun tamperedBodyRejected() {
        val k = keyPair(); val body = doc()
        val sig = sign(k, body)
        val tampered = String(body).replace("Source A", "Source B").toByteArray()
        assertRejected(SourceConfigReject.BAD_SIGNATURE, SourceConfigParser.verifyAndParse(tampered, sig, pubB64(k), 111))
    }

    @Test fun wrongKeyRejected() {
        val signer = keyPair(); val other = keyPair(); val body = doc()
        assertRejected(SourceConfigReject.BAD_SIGNATURE,
            SourceConfigParser.verifyAndParse(body, sign(signer, body), pubB64(other), 111))
    }

    @Test fun garbageSignatureOrKeyRejected_blankKeyNotConfigured() {
        val k = keyPair(); val body = doc()
        assertRejected(SourceConfigReject.BAD_SIGNATURE, SourceConfigParser.verifyAndParse(body, "!!", pubB64(k), 111))
        assertRejected(SourceConfigReject.BAD_SIGNATURE, SourceConfigParser.verifyAndParse(body, sign(k, body), "zz", 111))
        assertRejected(SourceConfigReject.NOT_CONFIGURED, SourceConfigParser.verifyAndParse(body, sign(k, body), "", 111))
    }

    @Test fun httpTemplateRejected() {
        val k = keyPair()
        for (t in listOf("http://example.invalid/{rd_key}", "ftp://example.invalid/{rd_key}", "https://example.invalid/nokey")) {
            val body = doc(template = t)
            assertRejected(SourceConfigReject.INSECURE_TEMPLATE,
                SourceConfigParser.verifyAndParse(body, sign(k, body), pubB64(k), 111))
        }
    }

    @Test fun minVersionAboveAppRejected_equalAccepted() {
        val k = keyPair()
        val newer = doc(minVersion = 112)
        assertRejected(SourceConfigReject.APP_TOO_OLD,
            SourceConfigParser.verifyAndParse(newer, sign(k, newer), pubB64(k), 111))
        val same = doc(minVersion = 111)
        assertTrue(SourceConfigParser.verifyAndParse(same, sign(k, same), pubB64(k), 111) is SourceConfigResult.Ok)
    }

    @Test fun wrongSchemaRejected() {
        val k = keyPair(); val body = """{"schema":"other","sources":[]}""".toByteArray()
        assertRejected(SourceConfigReject.BAD_FORMAT, SourceConfigParser.verifyAndParse(body, sign(k, body), pubB64(k), 111))
    }

    // ---- manager: cache fallback ----

    private class Server(var body: ByteArray, var sig: String, var fail: Boolean = false) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val url = chain.request().url.toString()
            val code = if (fail) 503 else 200
            val payload = if (url.endsWith(".sig")) sig.toByteArray() else body
            return Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("x")
                .body(payload.toResponseBody("text/plain".toMediaType())).build()
        }
    }

    private fun manager(server: Server, k: KeyPair, dir: File, version: Int = 111) = SourceConfigManager(
        cacheFile = File(dir, "cfg.json"),
        url = "https://example.invalid/sources.json",
        publicKeyB64 = pubB64(k),
        appVersionCode = version,
        httpClient = OkHttpClient.Builder().addInterceptor(server).build()
    )

    @Test fun cacheFallback_onFetchFailure_badSignature_andTooNewConfig() {
        val k = keyPair(); val dir = Files.createTempDirectory("sc").toFile()
        val good = doc(); val server = Server(good, sign(k, good))
        val m = manager(server, k, dir)
        assertNull(m.cached())
        assertEquals("Source A", m.refreshBlocking()!!.sources.single().name)

        // fetch failure -> cache kept
        server.fail = true
        assertNotNull(m.refreshBlocking())
        // tampered body (old sig) -> cache kept
        server.fail = false
        server.body = String(good).replace("Source A", "Evil").toByteArray()
        assertEquals("Source A", m.refreshBlocking()!!.sources.single().name)
        // validly signed but needs newer app -> cache kept
        val newer = doc(minVersion = 999)
        server.body = newer; server.sig = sign(k, newer)
        assertEquals("Source A", m.refreshBlocking()!!.sources.single().name)
        // fresh manager (process restart) still reads the cache
        assertEquals("Source A", manager(server, k, dir).cached()!!.sources.single().name)
        // new valid config replaces the cache
        val next = String(doc()).replace("Source A", "Source C").toByteArray()
        server.body = next; server.sig = sign(k, next)
        assertEquals("Source C", m.refreshBlocking()!!.sources.single().name)
        // rotated public key invalidates the old cache
        assertNull(manager(server, keyPair(), dir).cached())
    }

    @Test fun unconfiguredManager_neverFetches() {
        val server = Server(doc(), "")
        val m = SourceConfigManager(File(Files.createTempDirectory("sc").toFile(), "c.json"), "", "", 111,
            OkHttpClient.Builder().addInterceptor(server).build())
        assertNull(m.refreshBlocking())
    }

    // ---- built-in TMDB key precedence ----

    @Test fun userTmdbKeyBeatsBuiltIn_builtInUsedWhenNoUserKey() {
        val user = HubCredentials(tmdbApiKey = " user-key ", builtInTmdbKey = "built-in")
        assertEquals("user-key", user.effectiveTmdbKey)
        assertFalse(user.usesBuiltInTmdbKey)
        val builtIn = HubCredentials(tmdbApiKey = "  ", builtInTmdbKey = "built-in")
        assertEquals("built-in", builtIn.effectiveTmdbKey)
        assertTrue(builtIn.usesBuiltInTmdbKey && builtIn.hasTmdbKey)
        val none = HubCredentials()
        assertNull(none.effectiveTmdbKey)
        assertFalse(none.hasTmdbKey)
    }

    private fun assertRejected(expected: SourceConfigReject, actual: SourceConfigResult) =
        assertEquals(SourceConfigResult.Rejected(expected), actual)
}
