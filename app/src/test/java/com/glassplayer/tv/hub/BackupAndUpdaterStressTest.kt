package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.AppUpdateChecker
import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupAndUpdaterStressTest {

    private class InMemoryStore(initial: HubCredentials = HubCredentials()) : CredentialStore {
        private var creds = initial
        override fun getCredentials(): HubCredentials = creds
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun setRdApiKey(apiKey: String) {
            creds = creds.copy(rdAccessToken = apiKey)
        }
        override fun updateFromLanConfig(
            openAiKey: String?,
            tmdbKey: String?,
            subdlKey: String?,
            openSubtitlesKey: String?,
            scraperUrls: List<String>?,
            watchRegion: String?
        ) {
            creds = creds.copy(
                openAiApiKey = openAiKey ?: creds.openAiApiKey,
                tmdbApiKey = tmdbKey ?: creds.tmdbApiKey,
                subdlApiKey = subdlKey ?: creds.subdlApiKey,
                openSubtitlesApiKey = openSubtitlesKey ?: creds.openSubtitlesApiKey,
                scraperBaseUrls = scraperUrls ?: creds.scraperBaseUrls,
                watchRegion = watchRegion ?: creds.watchRegion
            )
        }
        override fun updateExtendedLanConfig(
            traktClientId: String?,
            traktClientSecret: String?,
            preferredSubtitleLang: String?,
            tvSupportsDolbyVision: Boolean?
        ) {
            creds = creds.copy(
                preferredSubtitleLang = preferredSubtitleLang ?: creds.preferredSubtitleLang,
                tvSupportsDolbyVision = tvSupportsDolbyVision ?: creds.tvSupportsDolbyVision
            )
        }
        override fun setPreferredAudioLang(lang: String) {
            creds = creds.copy(preferredAudioLang = lang)
        }
    }

    @Test
    fun appUpdateChecker_onlyTrustsOfficialGithubReleaseApkUrls() {
        assertTrue(
            AppUpdateChecker.isTrustedApkUrl(
                "https://github.com/usegreymatter/glassplayer/releases/download/v4.5.0/app-release.apk"
            )
        )
        assertTrue(
            AppUpdateChecker.isTrustedApkUrl(
                "https://objects.githubusercontent.com/github-production-release-asset/app-release.apk"
            )
        )
        assertTrue(
            AppUpdateChecker.isTrustedApkUrl(
                "https://release-assets.githubusercontent.com/github-production-release-asset/1479968531/app-release.apk"
            )
        )
        assertTrue(
            AppUpdateChecker.isTrustedApkUrl(
                "https://github-releases.githubusercontent.com/1479968531/app-release.apk"
            )
        )
        assertFalse(AppUpdateChecker.isTrustedApkUrl("http://github.com/usegreymatter/glassplayer/releases/download/v4.5.0/app.apk"))
        assertFalse(AppUpdateChecker.isTrustedApkUrl("https://github.com/usegreymatter/glassplayer/../../attacker/repo/releases/download/v1/app.apk"))
        assertFalse(AppUpdateChecker.isTrustedApkUrl("https://evil.attacker.com/app-release.apk"))
        assertFalse(AppUpdateChecker.isTrustedApkUrl("http://127.0.0.1:8080/app.apk"))
        assertTrue(
            AppUpdateChecker.isTrustedApkUrl(
                "http://127.0.0.1:8080/app.apk",
                apiUrl = "http://127.0.0.1:8080/latest"
            )
        )
    }

    @Test
    fun lanServer_backupExportOmitsKeysByDefault_andRestoresCleanlyOnSecondTv() {
        val tv1Store = InMemoryStore(
            HubCredentials(
                rdAccessToken = "RD_SECRET_TV1",
                tmdbApiKey = "TMDB_SECRET_TV1",
                scraperBaseUrls = listOf("https://addon.example.com"),
                watchRegion = "GB",
                preferredSubtitleLang = "ar",
                preferredAudioLang = "en",
                tvSupportsDolbyVision = false
            )
        )
        val tv2Store = InMemoryStore()
        val tv1Server = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),keyStore = tv1Store, port = 0)
        val tv2Server = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),keyStore = tv2Store, port = 0)
        val http = OkHttpClient()
        val jsonType = "application/json; charset=utf-8".toMediaType()

        try {
            tv1Server.start()
            tv2Server.start()
            val base1 = "http://127.0.0.1:${tv1Server.boundPort}"
            val base2 = "http://127.0.0.1:${tv2Server.boundPort}"

            // 1. Unauthorized export -> 403
            http.newCall(Request.Builder().url("$base1/api/export-setup").get().build()).execute().use {
                assertEquals(403, it.code)
            }

            // 2. Authorized safe export (default) omits API keys
            val safeBackup = http.newCall(
                Request.Builder()
                    .url("$base1/api/export-setup")
                    .header("X-GlassPlayer-Token", tv1Server.sessionToken)
                    .get()
                    .build()
            ).execute().use { resp ->
                assertEquals(200, resp.code)
                resp.body!!.string()
            }
            val safeJson = JSONObject(safeBackup)
            assertEquals("glassplayer-setup-v1", safeJson.getString("schema"))
            assertFalse(safeJson.has("rdApiKey"))
            assertFalse(safeJson.has("tmdbKey"))
            assertEquals("GB", safeJson.getString("watchRegion"))

            // 3a. includeKeys=1 on the normal session alone still returns NO keys (and asks for TV approval)
            val unapproved = http.newCall(
                Request.Builder()
                    .url("$base1/api/export-setup/request")
                    .header("X-GlassPlayer-Token", tv1Server.sessionToken)
                    .post("".toRequestBody(jsonType))
                    .build()
            ).execute().use { resp ->
                assertEquals(200, resp.code)
                JSONObject(resp.body!!.string())
            }
            assertFalse(unapproved.has("rdApiKey"))
            assertFalse(unapproved.has("tmdbKey"))
            assertFalse(unapproved.getBoolean("keysIncluded"))
            assertEquals("approval_required", unapproved.getString("keyExport"))

            // 3b. After explicit on-TV approval the one-time code unlocks keys for cloning own 2nd TV
            val code = tv1Server.keyExportConfirmation.approve()!!
            val fullBackup = http.newCall(
                Request.Builder()
                    .url("$base1/api/export-setup/request?confirm=$code")
                    .header("X-GlassPlayer-Token", tv1Server.sessionToken)
                    .post("".toRequestBody(jsonType))
                    .build()
            ).execute().use { resp ->
                assertEquals(200, resp.code)
                resp.body!!.string()
            }
            val fullJson = JSONObject(fullBackup)
            assertEquals("RD_SECRET_TV1", fullJson.getString("rdApiKey"))
            assertEquals("TMDB_SECRET_TV1", fullJson.getString("tmdbKey"))

            // 4. Unauthorized import on TV 2 -> 403
            http.newCall(
                Request.Builder()
                    .url("$base2/api/import-setup")
                    .post(fullBackup.toRequestBody(jsonType))
                    .build()
            ).execute().use { assertEquals(403, it.code) }

            // 5. Invalid schema on TV 2 -> 400
            http.newCall(
                Request.Builder()
                    .url("$base2/api/import-setup")
                    .header("X-GlassPlayer-Token", tv2Server.sessionToken)
                    .post("""{"schema":"wrong"}""".toRequestBody(jsonType))
                    .build()
            ).execute().use { assertEquals(400, it.code) }

            // 6. Valid authorized import on TV 2 -> 200 and clones setup cleanly
            http.newCall(
                Request.Builder()
                    .url("$base2/api/import-setup")
                    .header("X-GlassPlayer-Token", tv2Server.sessionToken)
                    .post(fullBackup.toRequestBody(jsonType))
                    .build()
            ).execute().use { assertEquals(200, it.code) }

            val restored = tv2Store.getCredentials()
            assertEquals("RD_SECRET_TV1", restored.rdAccessToken)
            assertEquals("TMDB_SECRET_TV1", restored.tmdbApiKey)
            assertEquals(listOf("https://addon.example.com"), restored.scraperBaseUrls)
            assertEquals("GB", restored.watchRegion)
            assertEquals("ar", restored.preferredSubtitleLang)
        } finally {
            tv1Server.stop()
            tv2Server.stop()
        }
    }
}
