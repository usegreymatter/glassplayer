package com.glassplayer.tv

import androidx.compose.ui.input.key.Key
import com.glassplayer.tv.hub.data.AppUpdateChecker
import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.ProfileStore
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.data.RealDebridClient
import com.glassplayer.tv.hub.data.RealDebridException
import com.glassplayer.tv.hub.data.StreamScraperClient
import com.glassplayer.tv.hub.data.StreamingProvider
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchProgressStore
import com.glassplayer.tv.hub.data.WatchlistItem
import com.glassplayer.tv.hub.data.matchMediaItemsInCloud
import com.glassplayer.tv.hub.ui.isNaturalLanguageVoiceQuery
import com.glassplayer.tv.hub.ui.isVoiceShortcutKey
import com.glassplayer.tv.hub.voice.CuratedTitleQuery
import com.glassplayer.tv.hub.voice.MediaKind
import com.glassplayer.tv.hub.voice.OpenAiVoiceClient
import com.glassplayer.tv.hub.voice.RecommendationFilters
import com.glassplayer.tv.hub.voice.VoiceHubDelegate
import com.glassplayer.tv.hub.voice.VoiceMediaCandidate
import com.glassplayer.tv.hub.voice.VoiceSessionController
import com.glassplayer.tv.hub.voice.VoiceSessionState
import org.json.JSONObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class HubV34FeatureTest {

    private class InMemoryCredentialStore(
        initial: HubCredentials = HubCredentials()
    ) : CredentialStore {
        @Volatile
        private var creds = initial
        @Volatile
        private var backupRdKey: String? = null
        @Volatile
        private var activeProfileId: String = CredentialStore.DEFAULT_PROFILE_ID
        private val profileRdKeys = ConcurrentHashMap<String, String>()
        private val profilePinHashes = ConcurrentHashMap<String, String>()

        override fun getCredentials(): HubCredentials =
            creds.copy(hasBackupRdKey = !backupRdKey.isNullOrBlank())

        override fun saveRdClientCreds(clientId: String, clientSecret: String) {
            creds = creds.copy(rdClientId = clientId, rdClientSecret = clientSecret)
        }

        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {
            creds = creds.copy(
                rdAccessToken = accessToken,
                rdRefreshToken = refreshToken,
                rdTokenExpiresAtMs = System.currentTimeMillis() + expiresInSec * 1000L
            )
        }

        override fun setRdApiKey(apiKey: String) {
            creds = creds.copy(rdAccessToken = apiKey.trim(), rdRefreshToken = null)
        }

        override fun updateFromLanConfig(
            openAiKey: String?,
            tmdbKey: String?,
            subdlKey: String?,
            openSubtitlesKey: String?,
            scraperUrls: List<String>?,
            watchRegion: String?
        ) {
            if (!openAiKey.isNullOrBlank()) creds = creds.copy(openAiApiKey = openAiKey.trim())
            if (!tmdbKey.isNullOrBlank()) creds = creds.copy(tmdbApiKey = tmdbKey.trim())
            if (!subdlKey.isNullOrBlank()) creds = creds.copy(subdlApiKey = subdlKey.trim())
            if (!openSubtitlesKey.isNullOrBlank()) creds = creds.copy(openSubtitlesApiKey = openSubtitlesKey.trim())
            if (scraperUrls != null) creds = creds.copy(scraperBaseUrls = scraperUrls)
            if (!watchRegion.isNullOrBlank()) creds = creds.copy(watchRegion = watchRegion.trim().uppercase())
        }

        override fun getBackupRdApiKey(): String? = backupRdKey

        override fun setBackupRdApiKey(key: String?) {
            backupRdKey = key?.trim()?.takeIf { it.isNotEmpty() }
        }

        override fun getProfileRdApiKey(profileId: String): String? = profileRdKeys[profileId]

        override fun setProfileRdApiKey(profileId: String, key: String?) {
            val clean = key?.trim()?.takeIf { it.isNotEmpty() }
            if (clean == null) profileRdKeys.remove(profileId) else profileRdKeys[profileId] = clean
        }

        override fun getProfilePinHash(profileId: String): String? = profilePinHashes[profileId]

        override fun setProfilePinHash(profileId: String, hash: String?) {
            val clean = hash?.trim()?.takeIf { it.isNotEmpty() }
            if (clean == null) profilePinHashes.remove(profileId) else profilePinHashes[profileId] = clean
        }

        override fun getActiveProfileId(): String = activeProfileId

        override fun setActiveProfileId(profileId: String) {
            activeProfileId = profileId.trim().ifEmpty { CredentialStore.DEFAULT_PROFILE_ID }
        }
    }

    private data class MockResponse(
        val code: Int = 200,
        val contentType: String = "application/json",
        val body: ByteArray
    ) {
        constructor(code: Int = 200, json: String) : this(
            code = code,
            contentType = "application/json",
            body = json.toByteArray(StandardCharsets.UTF_8)
        )
    }

    private class LocalMockServer(
        private val handler: (method: String, path: String, authHeader: String?, body: String) -> MockResponse
    ) : AutoCloseable {
        private val server = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress("127.0.0.1", 0))
        }
        private val running = AtomicBoolean(true)
        val baseUrl: String = "http://127.0.0.1:${server.localPort}"

        private val thread = Thread {
            while (running.get()) {
                val sock = try {
                    server.accept()
                } catch (_: Throwable) {
                    break
                }
                Thread {
                    sock.use { client ->
                        runCatching {
                            client.soTimeout = 5000
                            val input = BufferedInputStream(client.getInputStream())
                            val reqLine = readHttpLine(input) ?: return@use
                            val parts = reqLine.split(' ')
                            if (parts.size < 2) return@use
                            val method = parts[0]
                            val path = parts[1]
                            var contentLength = 0
                            var authHeader: String? = null
                            while (true) {
                                val line = readHttpLine(input) ?: break
                                if (line.isEmpty()) break
                                val lower = line.lowercase()
                                if (lower.startsWith("content-length:")) {
                                    contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                                } else if (lower.startsWith("authorization:")) {
                                    authHeader = line.substringAfter(':').trim()
                                }
                            }
                            val bodyBytes = ByteArray(contentLength)
                            var read = 0
                            while (read < contentLength) {
                                val n = input.read(bodyBytes, read, contentLength - read)
                                if (n <= 0) break
                                read += n
                            }
                            val reqBody = String(bodyBytes, 0, read, StandardCharsets.UTF_8)
                            val resp = handler(method, path, authHeader, reqBody)
                            val out = client.getOutputStream()
                            val header = buildString {
                                append("HTTP/1.1 ").append(resp.code).append(" OK\r\n")
                                append("Content-Type: ").append(resp.contentType).append("\r\n")
                                append("Content-Length: ").append(resp.body.size).append("\r\n")
                                append("Connection: close\r\n\r\n")
                            }
                            out.write(header.toByteArray(StandardCharsets.US_ASCII))
                            out.write(resp.body)
                            out.flush()
                        }
                    }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }

        override fun close() {
            running.set(false)
            runCatching { server.close() }
        }

        private fun readHttpLine(input: BufferedInputStream): String? {
            val buf = ByteArrayOutputStream()
            var prev = -1
            while (true) {
                val b = input.read()
                if (b == -1) return if (buf.size() == 0) null else buf.toString(StandardCharsets.UTF_8.name())
                if (b == '\n'.code) {
                    val bytes = buf.toByteArray()
                    val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                    return String(bytes, 0, len, StandardCharsets.UTF_8)
                }
                buf.write(b)
                prev = b
            }
        }
    }

    @Test
    fun profileStore_crud_pinLock_kidsMode_andEffectiveRdKey() {
        val tempDir = Files.createTempDirectory("gp_v34_profiles").toFile()
        val indexFile = File(tempDir, ProfileStore.INDEX_FILE_NAME)
        val creds = InMemoryCredentialStore(HubCredentials(rdAccessToken = "HOUSEHOLD_RD_KEY"))
        val store = ProfileStore(indexFile, creds)

        // The default profile always exists and cannot be deleted
        val initial = store.getProfiles()
        assertEquals(1, initial.size)
        assertEquals("default", initial.first().id)
        assertEquals("Family", initial.first().name)
        assertFalse(store.deleteProfile("default"))

        // Create adult + kids profiles
        val sarah = store.createProfile("Sarah", avatarColorHex = 0xFFE91E63, isKids = false)
        val kids = store.createProfile("Kids", avatarColorHex = 0xFF22C55E, isKids = true)
        assertEquals(3, store.getProfiles().size)
        assertTrue(kids.isKids)
        assertFalse(sarah.isKids)

        // Switch active profile & verify effective RD key fallback vs personal override
        assertEquals("HOUSEHOLD_RD_KEY", creds.getEffectiveRdAccessToken())
        assertNotNull(store.setActiveProfile(sarah.id))
        assertEquals(sarah.id, store.getActiveProfile().id)
        assertEquals("HOUSEHOLD_RD_KEY", creds.getEffectiveRdAccessToken())

        creds.setProfileRdApiKey(sarah.id, "SARAH_PERSONAL_RD_KEY")
        assertEquals("SARAH_PERSONAL_RD_KEY", creds.getEffectiveRdAccessToken())
        assertTrue(store.getActiveProfile().hasOwnRdKey)

        // PIN lock: set, verify, reject wrong PIN, salted storage, clear
        store.setPin(sarah.id, "4829")
        val storedHash = creds.getProfilePinHash(sarah.id)
        assertNotNull(storedHash)
        assertFalse("PIN must never be stored in plaintext", storedHash!!.contains("4829"))
        assertTrue(storedHash.contains(':'))
        assertTrue(store.getActiveProfile().hasPin)
        assertTrue(store.verifyPin(sarah.id, "4829"))
        assertFalse(store.verifyPin(sarah.id, "0000"))

        store.clearPin(sarah.id)
        assertFalse(store.getActiveProfile().hasPin)
        assertFalse(store.verifyPin(sarah.id, "4829"))

        // Update profile
        val renamed = store.updateProfile(kids.id, name = "Little Ones", isKids = true)
        assertEquals("Little Ones", renamed?.name)

        // Reload from disk to verify atomic JSON persistence
        val reloaded = ProfileStore(indexFile, creds)
        assertEquals(3, reloaded.getProfiles().size)
        assertEquals("Little Ones", reloaded.getProfiles().first { it.id == kids.id }.name)
        assertTrue(reloaded.getProfiles().first { it.id == kids.id }.isKids)

        // Delete active profile falls back to "default"
        assertTrue(reloaded.deleteProfile(sarah.id))
        assertEquals("default", reloaded.getActiveProfile().id)
        assertNull(creds.getProfileRdApiKey(sarah.id))
        assertEquals("HOUSEHOLD_RD_KEY", creds.getEffectiveRdAccessToken())
    }

    @Test
    fun watchProgressStore_profileIsolation_subtitleDelay_andHiddenItems() {
        val tempDir = Files.createTempDirectory("gp_v34_progress").toFile()
        val rootFile = File(tempDir, "hub_watch_progress.json")
        val store = WatchProgressStore(rootFile)

        // Default profile stores in root directory for 100% backward compatibility
        store.upsertProgress(
            WatchProgressEntry(
                tmdbId = 157336,
                mediaType = "movie",
                title = "Interstellar",
                positionMs = 1_200_000L,
                durationMs = 10_000_000L
            )
        )
        store.addToWatchlist(WatchlistItem(tmdbId = 157336, mediaType = "movie", title = "Interstellar"))
        store.saveSubtitleDelay("movie:157336", -0.35)
        store.hideItem(550, "movie")

        assertTrue(rootFile.exists())
        assertEquals(-0.35, store.getSubtitleDelay("movie:157336"), 0.0001)
        assertTrue(store.isHidden(550, "movie"))
        assertEquals(setOf("movie:550"), store.getHiddenKeys())

        // Switch to second profile: completely isolated!
        store.setActiveProfileId("p_kids01")
        assertTrue(store.getAllEntries().isEmpty())
        assertTrue(store.getWatchlist().isEmpty())
        assertEquals(0.0, store.getSubtitleDelay("movie:157336"), 0.0001)
        assertTrue(store.getHiddenKeys().isEmpty())

        // Write data in second profile
        store.upsertProgress(
            WatchProgressEntry(
                tmdbId = 862,
                mediaType = "movie",
                title = "Toy Story",
                positionMs = 600_000L,
                durationMs = 4_800_000L
            )
        )
        store.saveSubtitleDelay("tv:95396:2:5", 1.25)
        store.hideItem(999, "tv")

        val kidsFile = File(File(File(tempDir, "profiles"), "p_kids01"), "hub_watch_progress.json")
        assertTrue(kidsFile.exists())

        // Switch back to default: original data intact, kids data absent
        store.setActiveProfileId("default")
        assertEquals(1, store.getAllEntries().size)
        assertEquals("Interstellar", store.getAllEntries().first().title)
        assertEquals(-0.35, store.getSubtitleDelay("movie:157336"), 0.0001)
        assertEquals(0.0, store.getSubtitleDelay("tv:95396:2:5"), 0.0001)
        assertEquals(setOf("movie:550"), store.getHiddenKeys())

        // Unhide + reset subtitle delay to 0.0
        store.unhideItem(550, "movie")
        assertFalse(store.isHidden(550, "movie"))
        store.saveSubtitleDelay("movie:157336", 0.0)
        assertEquals(0.0, store.getSubtitleDelay("movie:157336"), 0.0001)

        // Reload kids profile in a fresh WatchProgressStore instance
        val reloaded = WatchProgressStore(rootFile)
        reloaded.setActiveProfileId("p_kids01")
        assertEquals("Toy Story", reloaded.getAllEntries().first().title)
        assertEquals(1.25, reloaded.getSubtitleDelay("tv:95396:2:5"), 0.0001)
        assertEquals(setOf("tv:999"), reloaded.getHiddenKeys())
    }

    @Test
    fun realDebridClient_backupKeyFailover_onErrorCode9_andAccountStatus() = runBlocking {
        val seenAuthHeaders = mutableListOf<String>()
        val userCalls = AtomicInteger(0)
        val futureIso = Instant.now().plus(45, ChronoUnit.DAYS).plus(3, ChronoUnit.HOURS).toString()

        LocalMockServer { _, path, authHeader, _ ->
            seenAuthHeaders += authHeader.orEmpty()
            when {
                path.startsWith("/torrents") -> {
                    if (authHeader == "Bearer PRIMARY_KEY") {
                        MockResponse(403, """{"error":"permission_denied","error_code":9}""")
                    } else if (authHeader == "Bearer BACKUP_KEY") {
                        MockResponse(200, """[{"id":"t1","filename":"Dune.mkv","hash":"abc","bytes":1000,"status":"downloaded","progress":100,"links":["https://rd/1"]}]""")
                    } else {
                        MockResponse(401, """{"error":"bad_token","error_code":8}""")
                    }
                }
                path == "/user" -> {
                    userCalls.incrementAndGet()
                    MockResponse(
                        200,
                        """{"id":1,"username":"cinema_pro","type":"premium","premium":3888000,"expiration":"$futureIso"}"""
                    )
                }
                else -> MockResponse(404, """{"error":"not_found"}""")
            }
        }.use { server ->
            val creds = InMemoryCredentialStore(HubCredentials(rdAccessToken = "PRIMARY_KEY"))
            creds.setBackupRdApiKey("BACKUP_KEY")
            val rd = RealDebridClient(creds, apiBaseUrl = server.baseUrl, torrentsCacheTtlMs = 0L)

            // 1. Primary fails with error_code: 9 -> automatically retries once with BACKUP_KEY!
            val torrents = rd.getTorrents()
            assertEquals(1, torrents.size)
            assertEquals("Dune.mkv", torrents.first().filename)
            assertEquals(listOf("Bearer PRIMARY_KEY", "Bearer BACKUP_KEY"), seenAuthHeaders.take(2))

            // 2. Account status parses username, premium, daysRemaining, and caches for 12h
            val statusRes = rd.getAccountStatus()
            assertTrue(statusRes.isSuccess)
            val info = statusRes.getOrThrow()
            assertEquals("cinema_pro", info.username)
            assertTrue(info.isPremium)
            assertEquals(45, info.daysRemaining)
            assertEquals(futureIso, info.expirationIso)
            assertEquals(1, userCalls.get())

            // Cached call does not hit network again
            val cachedRes = rd.getAccountStatus()
            assertEquals("cinema_pro", cachedRes.getOrThrow().username)
            assertEquals(1, userCalls.get())

            // forceRefresh hits network
            rd.getAccountStatus(forceRefresh = true)
            assertEquals(2, userCalls.get())

            // 3. Without backup key, error_code: 9 surfaces plain-English 2-network error
            creds.setBackupRdApiKey(null)
            val ex = runCatching { rd.getTorrents() }.exceptionOrNull() as? RealDebridException
            assertNotNull(ex)
            assertEquals(9, ex!!.errorCode)
            assertTrue(ex.userMessage.contains("another network"))
            assertTrue(ex.userMessage.contains("Backup Key"))
        }
    }

    @Test
    fun lanConfigServer_remotePlay_backupRdKey_andThreeTabNav() {
        val creds = InMemoryCredentialStore()
        var receivedPlayQuery: String? = null
        val server = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),
            requireSessionToken = false,
            keyStore = creds,
            port = 0,
            onRemotePlayRequest = { query ->
                receivedPlayQuery = query
                Result.success("Opening $query on TV")
            }
        )
        try {
            server.start()
            val base = "http://127.0.0.1:${server.boundPort}"

            // 1. GET /more has the nav and 1-Wi-Fi notice; the backup RD key field is no longer offered
            val setupHtml = httpGet("$base/more").second
            assertTrue(setupHtml.contains("href=\"/play\""))
            assertTrue(setupHtml.contains("Send to TV"))
            assertFalse(setupHtml.contains("rd_backup_api_key"))
            assertTrue(setupHtml.contains("All profiles on your home Wi-Fi can share one key."))

            // 2. POST /save persists rd_backup_api_key
            val (saveCode, _) = httpPostForm(
                "$base/save",
                "revision=0&rd_api_key=MAIN_KEY_123&rd_backup_api_key=BACKUP_KEY_456"
            )
            assertEquals(200, saveCode)
            assertEquals("MAIN_KEY_123", creds.getCredentials().rdAccessToken)
            assertEquals("BACKUP_KEY_456", creds.getBackupRdApiKey())
            assertTrue(creds.getCredentials().hasBackupRdKey)

            // 3. GET /play renders form
            val (playGetCode, playHtml) = httpGet("$base/play")
            assertEquals(200, playGetCode)
            assertTrue(playHtml.contains("Play on TV"))
            assertTrue(playHtml.contains("name=\"query\""))

            // 4. POST /play triggers callback
            val (playPostCode, playRespHtml) = httpPostForm("$base/play", "query=tt0816692")
            assertEquals(200, playPostCode)
            assertEquals("tt0816692", receivedPlayQuery)
            assertTrue(playRespHtml.contains("Opening tt0816692 on TV"))

            // 5. POST /play with blank query returns 400
            val (blankCode, _) = httpPostForm("$base/play", "query=   ")
            assertEquals(400, blankCode)
        } finally {
            server.stop()
        }
    }

    @Test
    fun appUpdateChecker_semver_checkAndDownload() = runBlocking {
        assertTrue(AppUpdateChecker.isNewerVersion("3.4.0", "3.3.1"))
        assertTrue(AppUpdateChecker.isNewerVersion("v3.4.0", "3.3.1"))
        assertTrue(AppUpdateChecker.isNewerVersion("3.10.0", "3.4.0"))
        assertTrue(AppUpdateChecker.isNewerVersion("3.4.0", "3.4.0-rc1"))
        assertFalse(AppUpdateChecker.isNewerVersion("3.3.1", "3.3.1"))
        assertFalse(AppUpdateChecker.isNewerVersion("3.3.0", "3.3.1"))
        assertFalse(AppUpdateChecker.isNewerVersion("3.4.0-rc1", "3.4.0"))

        val fakeApkBytes = "PK\u0003\u0004FAKE_APK_PAYLOAD".toByteArray(StandardCharsets.UTF_8)
        val releaseCalls = AtomicInteger(0)

        LocalMockServer { _, path, _, _ ->
            when (path) {
                "/releases/latest" -> {
                    releaseCalls.incrementAndGet()
                    MockResponse(
                        200,
                        """
                        {
                          "tag_name": "v3.4.0",
                          "body": "Multi-profile + Kids Mode + Auto-Update",
                          "assets": [
                            {"name": "checksums.txt", "browser_download_url": "http://127.0.0.1/checksums.txt"},
                            {"name": "GlassPlayer-v3.4.0.apk", "browser_download_url": "REPLACE_APK_URL"}
                          ]
                        }
                        """.trimIndent()
                    )
                }
                "/download/GlassPlayer-v3.4.0.apk" -> MockResponse(
                    code = 200,
                    contentType = "application/vnd.android.package-archive",
                    body = fakeApkBytes
                )
                else -> MockResponse(404, """{"message":"not found"}""")
            }
        }.use { server ->
            // Re-wrap with dynamic apk URL pointing to server
            LocalMockServer { _, path, _, _ ->
                when (path) {
                    "/releases/latest" -> {
                        releaseCalls.incrementAndGet()
                        MockResponse(
                            200,
                            """
                            {
                              "tag_name": "v3.4.0",
                              "body": "Multi-profile + Kids Mode",
                              "assets": [
                                {"name": "GlassPlayer-v3.4.0.apk", "browser_download_url": "${server.baseUrl}/download/GlassPlayer-v3.4.0.apk"}
                              ]
                            }
                            """.trimIndent()
                        )
                    }
                    else -> MockResponse(404, "{}")
                }
            }.use { apiServer ->
                val checker = AppUpdateChecker(releaseApiUrl = "${apiServer.baseUrl}/releases/latest")
                val update = checker.checkForUpdate("3.3.1").getOrThrow()
                assertNotNull(update)
                assertEquals("v3.4.0", update!!.versionTag)
                assertEquals("3.4.0", update.versionName)
                assertEquals("${server.baseUrl}/download/GlassPlayer-v3.4.0.apk", update.apkDownloadUrl)
                assertEquals(1, releaseCalls.get())

                // Cached check for same version returns null without hitting network
                val upToDate = checker.checkForUpdate("3.4.0").getOrThrow()
                assertNull(upToDate)
                assertEquals(1, releaseCalls.get())

                // Download APK atomically
                val tempDir = Files.createTempDirectory("gp_v34_apk").toFile()
                val dest = File(tempDir, "updates/glassplayer-3.4.0.apk")
                val progressValues = mutableListOf<Float>()
                val downloaded = checker.downloadApk(update.apkDownloadUrl, dest) { p ->
                    progressValues += p
                }.getOrThrow()
                assertTrue(downloaded.exists())
                assertEquals(fakeApkBytes.size.toLong(), downloaded.length())
                assertEquals(1f, progressValues.last(), 0.001f)
            }
        }
    }

    @Test
    fun streamScraperClient_checkAddonsHealth_parallelResults() = runBlocking {
        LocalMockServer { _, path, _, _ ->
            if (path == "/manifest.json") {
                MockResponse(200, """{"id":"com.example.torrentio","name":"Torrentio RD","version":"1.0.0"}""")
            } else {
                MockResponse(404, "{}")
            }
        }.use { healthyServer ->
            LocalMockServer { _, _, _, _ ->
                MockResponse(503, """{"error":"overloaded"}""")
            }.use { failingServer ->
                val scraper = StreamScraperClient({ listOf(healthyServer.baseUrl, failingServer.baseUrl) })
                val results = scraper.checkAddonsHealth(
                    listOf("${healthyServer.baseUrl}/manifest.json", failingServer.baseUrl)
                )
                assertEquals(2, results.size)
                assertTrue(results[0].isHealthy)
                assertEquals("Torrentio RD", results[0].name)
                assertTrue(results[0].latencyMs >= 0L)

                assertFalse(results[1].isHealthy)
                assertTrue(results[1].latencyMs >= 0L)
            }
        }
    }

    @Test
    fun tmdbClient_kidsMode_filtersAdultAndAddsPg13Certification() = runBlocking {
        val seenPaths = mutableListOf<String>()
        LocalMockServer { _, path, _, _ ->
            seenPaths += path
            MockResponse(
                200,
                """
                {
                  "results": [
                    {"id": 1, "media_type": "movie", "title": "Finding Nemo", "adult": false, "release_date": "2003-05-30"},
                    {"id": 2, "media_type": "movie", "title": "Adult Movie", "adult": true, "release_date": "2020-01-01"}
                  ]
                }
                """.trimIndent()
            )
        }.use { server ->
            val tmdb = TmdbClient(apiKeyProvider = { "TEST_KEY" }, baseUrl = server.baseUrl)

            val trendingKids = tmdb.trending(mediaType = "movie", kidsMode = true)
            assertEquals(listOf("Finding Nemo"), trendingKids.map { it.title })

            val discoverKids = tmdb.discoverByProvider(
                provider = StreamingProvider.DISNEY_PLUS,
                mediaType = "movie",
                kidsMode = true
            )
            assertEquals(listOf("Finding Nemo"), discoverKids.map { it.title })
            val discoverReq = seenPaths.first { it.startsWith("/discover/movie") && "with_watch_providers" in it } // kids trending also uses /discover now
            assertTrue(discoverReq.contains("certification_country=US"))
            assertTrue(discoverReq.contains("certification.lte=PG-13"))

            val popularKids = tmdb.popular(mediaType = "movie", kidsMode = true)
            assertEquals(listOf("Finding Nemo"), popularKids.map { it.title })

            val searchKids = tmdb.searchMulti("Nemo", kidsMode = true)
            assertEquals(listOf("Finding Nemo"), searchKids.map { it.title })
        }
    }

    @Test
    fun openAiTestApiKeyTrimsQuotesAndReportsExact401Diagnostics() = runBlocking {
        var lastAuth: String? = null
        var lastPath: String? = null
        LocalMockServer { method, path, authHeader, _ ->
            lastPath = "$method $path"
            lastAuth = authHeader
            when (authHeader) {
                "Bearer sk-valid-key-123" -> MockResponse(200, """{"data":[{"id":"gpt-4.1-mini"}]}""")
                else -> MockResponse(
                    401,
                    """{"error":{"message":"Incorrect API key provided: sk-bad***","type":"invalid_request_error"}}"""
                )
            }
        }.use { server ->
            // Accidental quotes, spaces, and newlines should be trimmed cleanly
            val okClient = OpenAiVoiceClient(
                apiKeyProvider = { "  \"sk-valid-key-123\"\n " },
                baseUrl = server.baseUrl
            )
            val okResult = okClient.testApiKey()
            assertTrue("Expected key verification success, got: $okResult", okResult.isSuccess)
            assertEquals("OpenAI API key verified ✓", okResult.getOrNull())
            assertEquals("GET /models", lastPath)
            assertEquals("Bearer sk-valid-key-123", lastAuth)

            // Invalid key should surface OpenAI's parsed error.message
            val badClient = OpenAiVoiceClient(
                apiKeyProvider = { "'sk-bad-key'" },
                baseUrl = server.baseUrl
            )
            val badResult = badClient.testApiKey()
            assertTrue("Expected failure on 401", badResult.isFailure)
            val ex = badResult.exceptionOrNull() as? OpenAiVoiceClient.OpenAiApiException
            assertNotNull("Expected OpenAiApiException", ex)
            assertEquals(401, ex!!.statusCode)
            assertTrue(
                "Expected parsed OpenAI 401 error message, got: ${ex.message}",
                ex.message.orEmpty().contains("Invalid OpenAI API key: Incorrect API key provided")
            )
            assertEquals("Bearer sk-bad-key", lastAuth)

            // Blank key should fail fast without throwing unhandled exception
            val emptyClient = OpenAiVoiceClient(
                apiKeyProvider = { "  \"\"  " },
                baseUrl = server.baseUrl
            )
            val emptyResult = emptyClient.testApiKey()
            assertTrue(emptyResult.isFailure)
        }
    }

    @Test
    fun isNaturalLanguageVoiceQuery_distinguishesNaturalIntentFromShortTitles() {
        val naturalQueries = listOf(
            "show me the hobbit movies along with lord of the rings",
            "all the parts of dune",
            "movies like interstellar",
            "play inception and jump to the hallway fight",
            "what lord of the rings movies do i have",
            "best 90 minute sci-fi thrillers",
            "best sci-fi movies from the 90s",
            "similar to blade runner",
            "find me a good thriller",
            "catch me up on severance"
        )
        for (q in naturalQueries) {
            assertTrue("Expected natural-language query to return true: '$q'", isNaturalLanguageVoiceQuery(q))
        }

        val literalTitleQueries = listOf(
            "Interstellar",
            "The Dark Knight",
            "Lord of the Rings",
            "Dune Part Two",
            "Dune",
            "",
            "   "
        )
        for (q in literalTitleQueries) {
            assertFalse("Expected literal title search to return false: '$q'", isNaturalLanguageVoiceQuery(q))
        }
    }

    @Test
    fun isVoiceShortcutKey_matchesStarSearchMenuInfoGuideOnly() {
        assertTrue(isVoiceShortcutKey(Key.Bookmark)) // Google TV Streamer Star (★) button
        assertTrue(isVoiceShortcutKey(Key.Search))
        assertTrue(isVoiceShortcutKey(Key.Menu))
        assertTrue(isVoiceShortcutKey(Key.Info))
        assertTrue(isVoiceShortcutKey(Key.Guide))

        assertFalse(isVoiceShortcutKey(Key.DirectionUp))
        assertFalse(isVoiceShortcutKey(Key.DirectionDown))
        assertFalse(isVoiceShortcutKey(Key.Back))
        assertFalse(isVoiceShortcutKey(Key.Enter))
        assertFalse(isVoiceShortcutKey(Key.MediaPlayPause))
    }

    @Test
    fun curatedList_endToEndLocalSocket_openAiVoiceClient_cloudMatch_andVoiceSessionController() = runBlocking {
        val chatHits = AtomicInteger(0)
        var lastRequestModel: String? = null
        val assistantPayload = """
            {
              "intentType": "curated_list",
              "query": null,
              "mediaType": "movie",
              "yearHint": null,
              "animatedHint": null,
              "sceneQuery": null,
              "providerHint": null,
              "choiceIndex": null,
              "refinement": null,
              "referenceTitle": null,
              "curatedTitles": [],
              "heading": "Middle-earth: The Hobbit & The Lord of the Rings",
              "curated_titles": [
                {"title": "The Hobbit: An Unexpected Journey", "year": 2012, "media_type": "movie"},
                {"title": "The Hobbit: The Desolation of Smaug", "year": 2013, "media_type": "movie"},
                {"title": "The Hobbit: The Battle of the Five Armies", "year": 2014, "media_type": "movie"},
                {"title": "The Lord of the Rings: The Fellowship of the Ring", "year": 2001, "media_type": "movie"},
                {"title": "The Lord of the Rings: The Two Towers", "year": 2002, "media_type": "movie"},
                {"title": "The Lord of the Rings: The Return of the King", "year": 2003, "media_type": "movie"}
              ],
              "only_in_cloud": false,
              "genre": null,
              "maxRuntimeMin": null,
              "minYear": null,
              "maxYear": null,
              "originalLanguage": null,
              "season": null,
              "episode": null,
              "clarifyMessage": null
            }
        """.trimIndent()

        val mockCatalog = listOf(
            MediaItemMeta(49051, mediaType = "movie", title = "The Hobbit: An Unexpected Journey", year = 2012),
            MediaItemMeta(57158, mediaType = "movie", title = "The Hobbit: The Desolation of Smaug", year = 2013),
            MediaItemMeta(122917, mediaType = "movie", title = "The Hobbit: The Battle of the Five Armies", year = 2014),
            MediaItemMeta(120, mediaType = "movie", title = "The Lord of the Rings: The Fellowship of the Ring", year = 2001),
            MediaItemMeta(121, mediaType = "movie", title = "The Lord of the Rings: The Two Towers", year = 2002),
            MediaItemMeta(122, mediaType = "movie", title = "The Lord of the Rings: The Return of the King", year = 2003)
        )

        val mockTorrents = listOf(
            RdTorrent("t1", "The.Hobbit.An.Unexpected.Journey.2012.2160p.UHD.BluRay.REMUX.mkv", hash = "h1", bytes = 58_000_000_000L, status = "downloaded"),
            RdTorrent("t2", "The.Lord.of.the.Rings.The.Fellowship.of.the.Ring.2001.EXTENDED.2160p.mkv", hash = "h2", bytes = 72_000_000_000L, status = "downloaded"),
            RdTorrent("t3", "The.Lord.of.the.Rings.The.Return.of.the.King.2003.2160p.HDR.mkv", hash = "h3", bytes = 75_000_000_000L, status = "downloaded"),
            RdTorrent("t4", "The.Hobbit.The.Desolation.of.Smaug.2013.2160p.mkv", hash = "h4", bytes = 55_000_000_000L, status = "error"),
            RdTorrent("t5", "Interstellar.2014.2160p.IMAX.mkv", hash = "h5", bytes = 68_000_000_000L, status = "downloaded")
        )

        LocalMockServer { method, path, authHeader, reqBody ->
            if (method == "POST" && path == "/chat/completions" && authHeader == "Bearer sk-e2e-curated") {
                chatHits.incrementAndGet()
                lastRequestModel = runCatching { JSONObject(reqBody).optString("model") }.getOrNull()
                val chatResp = JSONObject()
                    .put("id", "chatcmpl-e2e-curated")
                    .put(
                        "choices",
                        org.json.JSONArray().put(
                            JSONObject().put(
                                "message",
                                JSONObject().put("role", "assistant").put("content", assistantPayload)
                            )
                        )
                    )
                MockResponse(200, chatResp.toString())
            } else {
                MockResponse(404, """{"error":{"message":"not found"}}""")
            }
        }.use { server ->
            val openAiClient = OpenAiVoiceClient(
                apiKeyProvider = { "sk-e2e-curated" },
                baseUrl = server.baseUrl
            )
            var resolvedHeading: String? = null
            val delegate = object : VoiceHubDelegate {
                override suspend fun searchTitles(query: String, mediaType: MediaKind, yearHint: Int?, animatedHint: Boolean?) = emptyList<VoiceMediaCandidate>()
                override suspend fun findSimilar(referenceTitle: String, filters: RecommendationFilters, curatedTitles: List<String>) = emptyList<VoiceMediaCandidate>()
                override suspend fun discoverByProvider(providerName: String, genre: String?, maxRuntimeMin: Int?, minYear: Int?, mediaType: MediaKind) = emptyList<VoiceMediaCandidate>()
                override suspend fun resolveCuratedList(
                    heading: String,
                    titles: List<CuratedTitleQuery>,
                    onlyInCloud: Boolean
                ): List<MediaItemMeta> {
                    resolvedHeading = heading
                    return titles.mapNotNull { q ->
                        mockCatalog.firstOrNull { it.title.equals(q.title, ignoreCase = true) }
                    }
                }
            }

            val controller = VoiceSessionController(openAiClient, delegate)
            val transcript = "Show me the Hobbit movies along with Lord of the Rings"
            assertTrue(isNaturalLanguageVoiceQuery(transcript))

            val state = controller.handleTranscript(transcript)
            assertEquals(1, chatHits.get())
            assertEquals(OpenAiVoiceClient.DEFAULT_INTENT_MODEL, lastRequestModel)
            assertTrue("Expected ResolvedCuratedList, got $state", state is VoiceSessionState.ResolvedCuratedList)

            val curated = state as VoiceSessionState.ResolvedCuratedList
            assertEquals("Middle-earth: The Hobbit & The Lord of the Rings", curated.heading)
            assertEquals("Middle-earth: The Hobbit & The Lord of the Rings", resolvedHeading)
            assertEquals(6, curated.items.size)
            assertEquals(listOf(49051, 57158, 122917, 120, 121, 122), curated.items.map { it.tmdbId })

            // Cross-reference curated items against Real-Debrid cloud torrents
            val inCloudKeys = matchMediaItemsInCloud(curated.items, mockTorrents)
            assertEquals(setOf("movie:49051", "movie:120", "movie:122"), inCloudKeys)
        }
    }

    private fun httpGet(url: String): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 4000
            readTimeout = 4000
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to body
    }

    private fun httpPostForm(url: String, formBody: String): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 4000
            readTimeout = 4000
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        conn.outputStream.use { it.write(formBody.toByteArray(StandardCharsets.UTF_8)) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to body
    }
}
