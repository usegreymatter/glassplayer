package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

/** A validated TV LAN setup link: plain HTTP private-LAN base URL plus the session token. */
data class LanSetupEndpoint(val baseUrl: String, val token: String)

/** Credentials and addon URLs cloned from the TV's `glassplayer-setup-v1` backup. */
data class ClonedTvSetup(
    val rdApiKey: String?,
    val torBoxApiKey: String?,
    val tmdbApiKey: String?,
    val traktClientId: String?,
    val traktClientSecret: String?,
    val addonUrls: List<String>,
    val rawBackupJson: String,
    val allDebridApiKey: String? = null,
    val premiumizeApiKey: String? = null,
    val subdlKey: String? = null,
    val openSubtitlesKey: String? = null,
    val homeCacheUrl: String? = null
)

sealed class LanCloneResult {
    data class Cloned(val setup: ClonedTvSetup) : LanCloneResult()
    data class ApprovalRequired(val message: String) : LanCloneResult()
    data class Error(val message: String) : LanCloneResult()
}

private const val DEFAULT_LAN_PORT = 8765
private const val MAX_BODY_BYTES = 512 * 1024
private const val MAX_URL_LENGTH = 2048
private const val SETUP_SCHEMA = "glassplayer-setup-v1"
private const val CONFIRM_HEADER = "x-glassplayer-export-confirm"
private val JSON_MEDIA_TYPE: MediaType = "application/json; charset=utf-8".toMediaType()

/**
 * Parses the QR/LAN setup URL (`http://<private-ip>:8765/?token=...`). Fails closed for public
 * hosts, non-HTTP schemes, credentials/fragments, non-root paths, whitespace/control chars and a
 * missing or empty `token`.
 */
fun parseSetupUrl(raw: String): LanSetupEndpoint? {
    if (raw.isEmpty() || raw.length > MAX_URL_LENGTH) return null
    if (raw.any { it < ' ' || it == '\u007f' || it.isWhitespace() || it == '\\' }) return null
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    if (!uri.scheme.equals("http", ignoreCase = true)) return null
    if (uri.rawUserInfo != null || uri.rawFragment != null) return null
    val host = uri.host?.lowercase(Locale.ROOT) ?: return null
    if (!isPrivateLanHost(host)) return null
    val port = if (uri.port == -1) DEFAULT_LAN_PORT else uri.port
    if (port !in 1..65535) return null
    val path = uri.rawPath.orEmpty()
    if (path.isNotEmpty() && path != "/") return null
    val token = parseTokenParam(uri.rawQuery) ?: return null
    if (token.length > 512) return null
    if (token.any { it < ' ' || it == '\u007f' || it.isWhitespace() }) return null
    return LanSetupEndpoint("http://$host:$port", token)
}

private fun isPrivateLanHost(host: String): Boolean {
    if (host == "localhost") return true
    val parts = host.split('.')
    if (parts.size != 4) return false
    val octets = IntArray(4)
    for (i in 0 until 4) {
        val p = parts[i]
        if (p.isEmpty() || p.length > 3 || p.any { !it.isDigit() }) return false
        if (p.length > 1 && p.startsWith('0')) return false
        octets[i] = p.toIntOrNull() ?: return false
        if (octets[i] > 255) return false
    }
    val a = octets[0]
    val b = octets[1]
    return a == 10 ||
        (a == 172 && b in 16..31) ||
        (a == 192 && b == 168) ||
        (a == 169 && b == 254) ||
        a == 127
}

private fun parseTokenParam(rawQuery: String?): String? {
    if (rawQuery.isNullOrEmpty()) return null
    return try {
        var found: String? = null
        for (part in rawQuery.split('&')) {
            val eq = part.indexOf('=')
            val name = URLDecoder.decode(if (eq >= 0) part.substring(0, eq) else part, "UTF-8")
            if (name == "token") {
                val value = URLDecoder.decode(if (eq >= 0) part.substring(eq + 1) else "", "UTF-8")
                if (found == null && value.isNotEmpty()) found = value
            }
        }
        found
    } catch (e: Exception) {
        null
    }
}

/** Parses a `glassplayer-setup-v1` backup JSON, rejecting oversized, malformed or wrong-schema input. */
fun parseBackupPayload(jsonText: String): ClonedTvSetup? {
    if (jsonText.isEmpty() || jsonText.toByteArray(Charsets.UTF_8).size > MAX_BODY_BYTES) return null
    val json = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
    if (json.optString("schema") != SETUP_SCHEMA) return null
    val array = json.optJSONArray("scraperUrls") ?: json.optJSONArray("addonUrls")
    val addons = LinkedHashSet<String>()
    if (array != null) {
        for (i in 0 until array.length()) {
            usableAddonUrl(array.opt(i))?.let { addons.add(it) }
        }
    }
    return ClonedTvSetup(
        rdApiKey = nonBlankString(json, "rdApiKey"),
        torBoxApiKey = nonBlankString(json, "torBoxApiKey"),
        tmdbApiKey = nonBlankString(json, "tmdbKey") ?: nonBlankString(json, "tmdbApiKey"),
        traktClientId = nonBlankString(json, "traktClientId") ?: nonBlankString(json, "trakt_client_id"),
        traktClientSecret = nonBlankString(json, "traktClientSecret") ?: nonBlankString(json, "trakt_client_secret"),
        addonUrls = addons.toList(),
        rawBackupJson = jsonText,
        allDebridApiKey = nonBlankString(json, "allDebridApiKey"),
        premiumizeApiKey = nonBlankString(json, "premiumizeApiKey"),
        subdlKey = nonBlankString(json, "subdlKey"),
        openSubtitlesKey = nonBlankString(json, "openSubtitlesKey"),
        homeCacheUrl = nonBlankString(json, "homeCacheUrl")
    )
}

private fun usableAddonUrl(value: Any?): String? {
    if (value !is String || value.isBlank()) return null
    if (value.any { it.isWhitespace() || it < ' ' || it == '\u007f' }) return null
    if (value.contains("[redacted]", ignoreCase = true)) return null
    val uri = runCatching { URI(value) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    if (scheme != "http" && scheme != "https") return null
    if (uri.host.isNullOrBlank()) return null
    return value
}

private fun nonBlankString(json: JSONObject, field: String): String? {
    if (!json.has(field) || json.isNull(field)) return null
    val value = json.opt(field) as? String ?: return null
    return value.takeIf { it.isNotBlank() }
}

/**
 * One-tap LAN config clone client. Connects only to the validated private-LAN TV endpoint, obtains
 * the `gp_session` cookie, then requests the setup export. TV-side approval is never bypassed.
 */
class LanBackupClient(client: OkHttpClient = HubHttpClient.shared) {
    internal val http: OkHttpClient = client.newBuilder()
        .cache(null)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun cloneFromTv(rawSetupUrl: String, approvalCode: String? = null): LanCloneResult =
        withContext(Dispatchers.IO) {
            val endpoint = parseSetupUrl(rawSetupUrl)
                ?: return@withContext LanCloneResult.Error("Invalid TV setup link.")
            if (approvalCode != null && approvalCode.any { it < ' ' || it == '\u007f' }) {
                return@withContext LanCloneResult.Error("Invalid approval code.")
            }
            val confirm = approvalCode?.trim()?.takeIf { it.isNotEmpty() }
            try {
                val cookie = fetchSessionCookie(endpoint)
                    ?: return@withContext LanCloneResult.Error("The TV did not open a setup session.")
                val builder = Request.Builder()
                    .url("${endpoint.baseUrl}/api/export-setup/request")
                    .header("Cookie", "gp_session=$cookie")
                    .header("Accept", "application/json")
                    .post("{}".toRequestBody(JSON_MEDIA_TYPE))
                if (confirm != null) builder.header(CONFIRM_HEADER, confirm)
                http.newCall(builder.build()).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@use LanCloneResult.Error(httpErrorMessage(response.code))
                    }
                    val bytes = response.peekBody(MAX_BODY_BYTES + 1L).bytes()
                    if (bytes.size > MAX_BODY_BYTES) {
                        return@use LanCloneResult.Error("The TV backup response is too large.")
                    }
                    classifyResponse(String(bytes, Charsets.UTF_8))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LanCloneResult.Error("Could not reach the TV on the local network.")
            }
        }

    private fun fetchSessionCookie(endpoint: LanSetupEndpoint): String? {
        val encoded = URLEncoder.encode(endpoint.token, "UTF-8")
        val url = "${endpoint.baseUrl}/?token=$encoded"
        http.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
            if (!response.isSuccessful) return null
            return extractSessionCookie(response)
        }
    }

    private fun extractSessionCookie(response: Response): String? {
        for (raw in response.headers("Set-Cookie")) {
            val pair = raw.split(';').firstOrNull()?.trim() ?: continue
            if (!pair.startsWith("gp_session=")) continue
            val value = pair.substringAfter('=').trim()
            if (value.isEmpty()) continue
            if (value.any { it <= ' ' || it >= '\u007f' || it == ';' || it == ',' }) continue
            return value
        }
        return null
    }

    private fun classifyResponse(jsonText: String): LanCloneResult {
        val json = runCatching { JSONObject(jsonText) }.getOrNull()
            ?: return LanCloneResult.Error("The TV returned an unreadable backup.")
        val keyExport = json.optString("keyExport").trim()
        val status = json.optString("status").trim()
        val invalidConfirm = keyExport.equals("invalid_confirmation", ignoreCase = true) ||
            status.equals("invalid_confirmation", ignoreCase = true)
        val approvalNeeded = invalidConfirm ||
            keyExport.equals("approval_required", ignoreCase = true) ||
            status.equals("approval_required", ignoreCase = true) ||
            status.equals("pending_approval", ignoreCase = true) ||
            status.equals("awaiting_approval", ignoreCase = true) ||
            json.optBoolean("approvalRequired", false) ||
            json.optBoolean("approval_required", false) ||
            (json.has("keysIncluded") && !json.optBoolean("keysIncluded", false))
        if (approvalNeeded) {
            val message = if (invalidConfirm) {
                "The approval code did not match. Approve the backup on your TV and try again."
            } else {
                "Approve the backup on your TV, then try again."
            }
            return LanCloneResult.ApprovalRequired(message)
        }
        val setup = parseBackupPayload(jsonText)
            ?: return LanCloneResult.Error("The TV returned an invalid setup backup.")
        return LanCloneResult.Cloned(setup)
    }

    private fun httpErrorMessage(code: Int): String = when (code) {
        401, 403 -> "The TV refused the setup request (HTTP $code)."
        423 -> "The TV is locked. Unlock it and try again."
        in 500..599 -> "The TV could not export its setup (HTTP $code)."
        else -> "The TV rejected the setup request (HTTP $code)."
    }
}
