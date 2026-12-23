package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.WatchPartyClient
import com.glassplayer.tv.hub.data.WatchPartyState
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

class WatchPartyAndCoOpStressTest {

    private class InMemoryStore : CredentialStore {
        private var creds = HubCredentials()
        override fun getCredentials(): HubCredentials = creds
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun updateFromLanConfig(
            openAiKey: String?,
            tmdbKey: String?,
            subdlKey: String?,
            openSubtitlesKey: String?,
            scraperUrls: List<String>?,
            watchRegion: String?
        ) {
            creds = creds.copy(
                tmdbApiKey = tmdbKey ?: creds.tmdbApiKey,
                scraperBaseUrls = scraperUrls ?: creds.scraperBaseUrls
            )
        }
    }

    private fun httpGet(url: String): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5000
            readTimeout = 5000
        }
        val code = conn.responseCode
        val stream = if (code in 200..399) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to body
    }

    private fun httpPostJson(url: String, json: String): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 5000
            readTimeout = 5000
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { it.write(json) }
        val code = conn.responseCode
        val stream = if (code in 200..399) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to body
    }

    @Test
    fun watchParty_fuzzAnd50EventSeekStorm_remainsCrashFreeAndAccurate() {
        val malformedPayloads = listOf(
            "",
            "   ",
            "{broken",
            """{"event":"open"}""",
            """{"event":"message","message":"plain text"}""",
            """{"event":"message","message":"{\"action\":\"unknown\",\"pos\":10}"}""",
            """{"event":"message","message":"{\"action\":\"seek\",\"pos\":-999}"}""",
            """{"event":"message","message":"{\"action\":\"open\",\"tmdbId\":550,\"mediaType\":\"tv\",\"title\":\"Fight Club\"}"}"""
        )

        assertNull(WatchPartyClient.parseNtfyStreamLine(malformedPayloads[0]))
        assertNull(WatchPartyClient.parseNtfyStreamLine(malformedPayloads[1]))
        assertNull(WatchPartyClient.parseNtfyStreamLine(malformedPayloads[2]))
        assertNull(WatchPartyClient.parseNtfyStreamLine(malformedPayloads[3]))
        assertNull(WatchPartyClient.parseNtfyStreamLine(malformedPayloads[4]))
        assertNull(WatchPartyClient.parseNtfyStreamLine(malformedPayloads[5]))

        val negSeek = WatchPartyClient.parseNtfyStreamLine(malformedPayloads[6])
        assertNotNull(negSeek)
        assertEquals(0.0, negSeek!!.positionSec, 0.001)

        val openEv = WatchPartyClient.parseNtfyStreamLine(malformedPayloads[7])
        assertNotNull(openEv)
        assertEquals("open", openEv!!.action)
        assertEquals(550, openEv.tmdbId)
        assertEquals("tv", openEv.mediaType)

        // 50-event rapid seek storm
        for (i in 0 until 50) {
            val pos = i * 12.5
            val line = JSONObject()
                .put("event", "message")
                .put("message", JSONObject().put("action", "seek").put("pos", pos).put("sender", "friend_$i").toString())
                .toString()
            val ev = WatchPartyClient.parseNtfyStreamLine(line)
            assertNotNull(ev)
            assertEquals(pos, ev!!.positionSec, 0.01)
            assertTrue(WatchPartyClient.shouldApplyRemoteSeek(pos + 3.0, pos))
            assertFalse(WatchPartyClient.shouldApplyRemoteSeek(pos + 1.0, pos))
        }
    }

    @Test
    fun lanServer_2HouseWatchPartyAndCoOpMovieNightPicker_endToEndStress() {
        var wpState = WatchPartyState()
        var playedOnTv: MediaItemMeta? = null
        val catalog = listOf(
            MediaItemMeta(tmdbId = 157336, mediaType = "movie", title = "Interstellar", year = 2014, rating = 8.7),
            MediaItemMeta(tmdbId = 693134, mediaType = "movie", title = "Dune: Part Two", year = 2024, rating = 8.6)
        )

        val server = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),
            requireSessionToken = false,
            keyStore = InMemoryStore(),
            port = 0,
            pickCatalogProvider = { catalog },
            onPickPlayOnTv = { playedOnTv = it },
            watchPartyStatusProvider = { wpState },
            onWatchPartyCommand = { action, code ->
                when (action) {
                    "host" -> {
                        val gen = WatchPartyClient.generateRoomCode()
                        wpState = WatchPartyState(roomCode = gen, isConnected = true)
                        Result.success("Hosted $gen")
                    }
                    "join" -> {
                        val norm = WatchPartyClient.normalizeRoomCode(code)
                        if (norm.isEmpty()) Result.failure(IllegalArgumentException("Invalid code"))
                        else {
                            wpState = WatchPartyState(roomCode = norm, isConnected = true)
                            Result.success("Joined $norm")
                        }
                    }
                    "leave" -> {
                        wpState = WatchPartyState()
                        Result.success("Left")
                    }
                    else -> Result.failure(IllegalArgumentException("Bad action"))
                }
            }
        )

        try {
            server.start()
            val base = "http://127.0.0.1:${server.boundPort}"

            // 1. 2-House Watch Party Host -> Join -> Leave + invalid code rejection
            val (hostCode, hostBody) = httpPostJson("$base/api/watch-party", """{"action":"host"}""")
            assertEquals(200, hostCode)
            assertTrue(JSONObject(hostBody).getBoolean("active"))
            assertTrue(JSONObject(hostBody).getString("roomCode").startsWith("GP-"))

            val (badJoinCode, _) = httpPostJson("$base/api/watch-party", """{"action":"join","roomCode":"12"}""")
            assertEquals(400, badJoinCode)

            val (joinCode, joinBody) = httpPostJson("$base/api/watch-party", """{"action":"join","roomCode":"gp-wxyz-9876"}""")
            assertEquals(200, joinCode)
            assertEquals("GP-WXYZ-9876", JSONObject(joinBody).getString("roomCode"))

            val (leaveCode, leaveBody) = httpPostJson("$base/api/watch-party", """{"action":"leave"}""")
            assertEquals(200, leaveCode)
            assertFalse(JSONObject(leaveBody).getBoolean("active"))

            // 2. Co-Op Movie Night Picker: single voter cannot self-match; 2nd voter triggers match & plays on TV
            val (pickPageCode, pickHtml) = httpGet("$base/pick")
            assertEquals(200, pickPageCode)
            assertTrue(pickHtml.contains("Movie Night"))

            val (_, v1) = httpPostJson("$base/api/pick-vote", """{"voterId":"alice","tmdbId":157336,"liked":true}""")
            assertFalse(JSONObject(v1).getBoolean("matched"))
            // Duplicate vote by Alice must NOT self-match
            val (_, v1Dup) = httpPostJson("$base/api/pick-vote", """{"voterId":"alice","tmdbId":157336,"liked":true}""")
            assertFalse(JSONObject(v1Dup).getBoolean("matched"))

            // Bob likes Interstellar -> instant mutual match!
            val (_, v2) = httpPostJson("$base/api/pick-vote", """{"voterId":"bob","tmdbId":157336,"liked":true}""")
            assertTrue(JSONObject(v2).getBoolean("matched"))
            assertEquals("Interstellar", JSONObject(v2).getString("matchedTitle"))

            // Play matched movie on TV
            val (playCode, _) = httpPostJson("$base/api/pick-play", """{"tmdbId":157336}""")
            assertEquals(200, playCode)
            assertEquals("Interstellar", playedOnTv?.title)
        } finally {
            server.stop()
        }
    }
}
