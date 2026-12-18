package com.glassplayer.tv.hub.data

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.TimeUnit

/** One addon entry from the signed source config. [template] still contains the `{rd_key}` placeholder. */
data class SourceTemplate(val id: String, val name: String, val template: String)

/** A resolved addon: display [name] and the fully built [url]. The url carries the user's key; never log it. */
class SourceAddon(val name: String, val url: String) {
    override fun toString(): String = "SourceAddon(name=$name)"
}

data class SourceConfig(val minVersion: Int, val sources: List<SourceTemplate>) {
    /** Builds addon URLs by substituting the (URL-encoded) RD key. Blank key yields nothing. */
    fun buildAddons(rdKey: String): List<SourceAddon> {
        val key = rdKey.trim()
        if (key.isEmpty()) return emptyList()
        val enc = URLEncoder.encode(key, "UTF-8").replace("+", "%20")
        return sources.map { SourceAddon(it.name, it.template.replace(RD_KEY_PLACEHOLDER, enc)) }
    }

    companion object {
        const val RD_KEY_PLACEHOLDER = "{rd_key}"
    }
}

enum class SourceConfigReject {
    NOT_CONFIGURED, BAD_SIGNATURE, BAD_FORMAT, INSECURE_TEMPLATE, APP_TOO_OLD
}

sealed class SourceConfigResult {
    data class Ok(val config: SourceConfig) : SourceConfigResult()
    data class Rejected(val reason: SourceConfigReject) : SourceConfigResult()
}

/**
 * Parses and verifies `glassplayer-sources-v1` documents. The detached signature (base64 DER
 * SHA256withECDSA over the exact body bytes, P-256) is verified BEFORE the body is parsed.
 * Pure JVM, no logging: bodies, templates and keys never reach a log.
 */
object SourceConfigParser {
    const val SCHEMA = "glassplayer-sources-v1"
    private const val MAX_SOURCES = 32

    fun verifyAndParse(
        body: ByteArray,
        signatureB64: String,
        publicKeyB64: String,
        appVersionCode: Int
    ): SourceConfigResult {
        if (publicKeyB64.isBlank()) return rejected(SourceConfigReject.NOT_CONFIGURED)
        if (!verify(body, signatureB64, publicKeyB64)) return rejected(SourceConfigReject.BAD_SIGNATURE)
        return parseTrusted(body, appVersionCode)
    }

    internal fun verify(body: ByteArray, signatureB64: String, publicKeyB64: String): Boolean = try {
        val mime = Base64.getMimeDecoder()
        val pub = KeyFactory.getInstance("EC")
            .generatePublic(X509EncodedKeySpec(mime.decode(publicKeyB64.trim())))
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(pub)
            update(body)
            verify(mime.decode(signatureB64.trim()))
        }
    } catch (_: Exception) {
        false
    }

    private fun parseTrusted(body: ByteArray, appVersionCode: Int): SourceConfigResult {
        val root = try {
            JSONObject(String(body, Charsets.UTF_8))
        } catch (_: Exception) {
            return rejected(SourceConfigReject.BAD_FORMAT)
        }
        if (root.optString("schema") != SCHEMA) return rejected(SourceConfigReject.BAD_FORMAT)
        val minVersion = root.optInt("minVersion", 0)
        if (minVersion > appVersionCode) return rejected(SourceConfigReject.APP_TOO_OLD)
        val arr = root.optJSONArray("sources") ?: return rejected(SourceConfigReject.BAD_FORMAT)
        if (arr.length() > MAX_SOURCES) return rejected(SourceConfigReject.BAD_FORMAT)
        val out = ArrayList<SourceTemplate>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: return rejected(SourceConfigReject.BAD_FORMAT)
            val name = o.optString("name").trim()
            val template = o.optString("template").trim()
            if (name.isEmpty() || template.isEmpty()) return rejected(SourceConfigReject.BAD_FORMAT)
            if (!isSecureTemplate(template)) return rejected(SourceConfigReject.INSECURE_TEMPLATE)
            out += SourceTemplate(o.optString("id").ifBlank { name }, name, template)
        }
        // A validly signed but EMPTY list would be cached over the last-good config and silently turn
        // auto film sources off for everyone; an empty config is a bad config, never a "no sources" order.
        if (out.isEmpty()) return rejected(SourceConfigReject.BAD_FORMAT)
        return SourceConfigResult.Ok(SourceConfig(minVersion, out))
    }

    /** https only, real host, and must contain the key placeholder. */
    internal fun isSecureTemplate(template: String): Boolean = try {
        template.contains(SourceConfig.RD_KEY_PLACEHOLDER) &&
            URI(template.replace(SourceConfig.RD_KEY_PLACEHOLDER, "x")).let {
                it.scheme.equals("https", ignoreCase = true) && !it.host.isNullOrBlank()
            }
    } catch (_: Exception) {
        false
    }

    private fun rejected(r: SourceConfigReject) = SourceConfigResult.Rejected(r)
}

/**
 * Fetches, verifies and caches the signed source config. A failed fetch/verify never touches the
 * cached last-good config. Cache is re-verified on load, so rotating the public key retires old caches.
 * Call [refreshBlocking] off the main thread.
 */
class SourceConfigManager(
    private val cacheFile: File,
    private val url: String,
    private val publicKeyB64: String,
    private val appVersionCode: Int,
    httpClient: OkHttpClient? = null
) {
    private val client: OkHttpClient by lazy { hardenedClient(httpClient ?: HubHttpClient.shared) }

    val isConfigured: Boolean get() = url.isNotBlank() && publicKeyB64.isNotBlank()

    /** Last good config from private storage, or null. */
    @Synchronized
    fun cached(): SourceConfig? = try {
        val env = JSONObject(cacheFile.readText(Charsets.UTF_8))
        val r = SourceConfigParser.verifyAndParse(
            env.getString("body").toByteArray(Charsets.UTF_8),
            env.getString("sig"), publicKeyB64, appVersionCode
        )
        (r as? SourceConfigResult.Ok)?.config
    } catch (_: Exception) {
        null
    }

    /** Fetch + verify + cache. Returns the config now in force (new on success, cached on any failure). */
    fun refreshBlocking(): SourceConfig? {
        if (!isConfigured || !url.startsWith("https://", ignoreCase = true)) return cached()
        return try {
            val body = fetch(url) ?: return cached()
            val sig = fetch("$url.sig") ?: return cached()
            val r = SourceConfigParser.verifyAndParse(body, String(sig, Charsets.UTF_8), publicKeyB64, appVersionCode)
            if (r is SourceConfigResult.Ok) {
                store(String(body, Charsets.UTF_8), String(sig, Charsets.UTF_8).trim())
                r.config
            } else cached()
        } catch (_: Exception) {
            cached()
        }
    }

    /** Addon URLs for [rdKey] from the cached config. Never logs. */
    fun addonsFor(rdKey: String): List<SourceAddon> = cached()?.buildAddons(rdKey).orEmpty()

    private fun fetch(target: String): ByteArray? {
        val req = Request.Builder().url(target).get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val src = resp.body?.source() ?: return null
            src.request(MAX_BYTES + 1)
            if (src.buffer.size > MAX_BYTES) return null
            return src.buffer.readByteArray()
        }
    }

    @Synchronized
    private fun store(body: String, sig: String) {
        cacheFile.parentFile?.mkdirs()
        val tmp = File(cacheFile.parentFile, cacheFile.name + ".tmp")
        tmp.writeText(JSONObject().put("body", body).put("sig", sig).toString(), Charsets.UTF_8)
        if (!tmp.renameTo(cacheFile)) {
            cacheFile.delete()
            tmp.renameTo(cacheFile)
        }
    }

    companion object {
        private const val TIMEOUT_SEC = 8L
        private const val MAX_BYTES = 64L * 1024L
        const val CACHE_FILE_NAME = "source_config_cache.json"

        /** The fetch client: no cache, short timeouts, and never an https -> http redirect (downgrade). */
        internal fun hardenedClient(base: OkHttpClient): OkHttpClient = base.newBuilder()
            .cache(null)
            .followSslRedirects(false)
            .connectTimeout(TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(TIMEOUT_SEC * 2, TimeUnit.SECONDS)
            .build()

        /** Manager wired to the build-time fields; [filesDir] is the app's private storage. */
        fun fromBuildConfig(filesDir: File): SourceConfigManager = SourceConfigManager(
            cacheFile = File(filesDir, CACHE_FILE_NAME),
            url = com.glassplayer.tv.BuildConfig.SOURCE_CONFIG_URL,
            publicKeyB64 = com.glassplayer.tv.BuildConfig.SOURCE_CONFIG_PUBKEY,
            appVersionCode = com.glassplayer.tv.BuildConfig.VERSION_CODE
        )
    }
}
