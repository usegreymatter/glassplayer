package com.glassplayer.tv.hub.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class ServiceHealthResult(
    val label: String,
    val ok: Boolean,
    val latencyMs: Long,
    val detail: String
)

/**
 * Lightweight parallel connectivity & latency checker for configured Debrid providers and
 * Stremio-protocol addon URLs. Never logs or exposes API keys.
 */
object ServiceHealthChecker {

    private const val CHECK_TIMEOUT_MS = 4_500L

    private val client: OkHttpClient by lazy {
        HubHttpClient.shared.newBuilder()
            .callTimeout(CHECK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .connectTimeout(3_000L, TimeUnit.MILLISECONDS)
            .readTimeout(3_500L, TimeUnit.MILLISECONDS)
            .build()
    }

    fun normalizeManifestUrl(addonUrl: String): String {
        val trimmed = addonUrl.trim().trimEnd('/')
        if (trimmed.endsWith("/manifest.json", ignoreCase = true)) return trimmed
        return "$trimmed/manifest.json"
    }

    suspend fun runAllChecks(creds: HubCredentials): List<ServiceHealthResult> = withContext(Dispatchers.IO) {
        coroutineScope {
            val jobs = mutableListOf<kotlinx.coroutines.Deferred<ServiceHealthResult>>()

            val rdToken = creds.rdAccessToken.ifBlank { creds.rdApiKey }
            if (rdToken.isNotBlank()) {
                jobs += async {
                    probeEndpoint(
                        label = "Real-Debrid",
                        url = "https://api.real-debrid.com/rest/1.0/user",
                        bearerToken = rdToken
                    )
                }
            }
            if (creds.hasTorBoxKey) {
                jobs += async {
                    probeEndpoint(
                        label = "TorBox",
                        url = "https://api.torbox.app/v1/api/user/me",
                        bearerToken = creds.torBoxApiKey
                    )
                }
            }
            if (creds.hasAllDebridKey) {
                jobs += async {
                    probeEndpoint(
                        label = "AllDebrid",
                        url = "https://api.alldebrid.com/v4/user?agent=GlassPlayer",
                        bearerToken = creds.allDebridApiKey
                    )
                }
            }
            if (creds.hasPremiumizeKey) {
                jobs += async {
                    probeEndpoint(
                        label = "Premiumize",
                        url = "https://www.premiumize.me/api/account/info?apikey=${creds.premiumizeApiKey}",
                        bearerToken = null
                    )
                }
            }

            creds.scraperBaseUrls.forEachIndexed { idx, addonUrl ->
                jobs += async {
                    probeEndpoint(
                        label = "Addon ${idx + 1}",
                        url = normalizeManifestUrl(addonUrl),
                        bearerToken = null
                    )
                }
            }

            jobs.awaitAll()
        }
    }

    private fun probeEndpoint(
        label: String,
        url: String,
        bearerToken: String?
    ): ServiceHealthResult {
        val start = System.currentTimeMillis()
        return try {
            val reqBuilder = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", "GlassPlayerTV/1.0")
            if (!bearerToken.isNullOrBlank()) {
                reqBuilder.header("Authorization", "Bearer $bearerToken")
            }
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                if (resp.isSuccessful) {
                    ServiceHealthResult(
                        label = label,
                        ok = true,
                        latencyMs = elapsed,
                        detail = "${elapsed}ms"
                    )
                } else {
                    ServiceHealthResult(
                        label = label,
                        ok = false,
                        latencyMs = elapsed,
                        detail = "HTTP ${resp.code}"
                    )
                }
            }
        } catch (_: Throwable) {
            val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            ServiceHealthResult(
                label = label,
                ok = false,
                latencyMs = elapsed,
                detail = "Unreachable"
            )
        }
    }
}
