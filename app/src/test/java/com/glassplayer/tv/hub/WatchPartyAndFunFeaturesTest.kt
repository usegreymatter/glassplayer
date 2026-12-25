package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.SmartHomeWebhook
import com.glassplayer.tv.hub.data.WatchPartyClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchPartyAndFunFeaturesTest {

    @Test
    fun watchParty_roomCodeGenerationAndNormalization() {
        val generated = WatchPartyClient.generateRoomCode()
        assertTrue(generated.matches(Regex("^GP-[A-Z0-9]{4}-[A-Z0-9]{4}$")))
        assertEquals("GP-ABCD-1234", WatchPartyClient.normalizeRoomCode("gp-abcd-1234"))
        assertEquals("GP-ABCD-1234", WatchPartyClient.normalizeRoomCode("abcd1234"))
        assertEquals("", WatchPartyClient.normalizeRoomCode("ab"))
        assertEquals(
            "https://ntfy.sh/glassplayer-party-gpabcd1234/json",
            WatchPartyClient.buildSubscribeUrl("", "GP-ABCD-1234")
        )
        assertEquals(
            "https://my-ntfy.example.com/glassplayer-party-gpabcd1234",
            WatchPartyClient.buildPublishUrl("https://my-ntfy.example.com/", "GP-ABCD-1234")
        )
        assertEquals(
            "https://ntfy.sh/glassplayer-party-gpabcd1234/json?since=msg-1",
            WatchPartyClient.buildSubscribeUrl("", "GP-ABCD-1234", "msg-1")
        )
    }

    @Test
    fun watchParty_driftThresholdPreventsSeekPingPong() {
        assertFalse(WatchPartyClient.shouldApplyRemoteSeek(120.0, 121.4))
        assertTrue(WatchPartyClient.shouldApplyRemoteSeek(120.0, 123.0))
        assertTrue(WatchPartyClient.shouldApplyRemoteSeek(120.0, 117.0))
        assertFalse(WatchPartyClient.shouldApplyRemoteSeek(10.0, -1.0))
    }

    @Test
    fun watchParty_parsesNtfyJsonStreamLinesSafely() {
        val valid = JSONObject()
            .put("event", "message")
            .put("message", JSONObject().put("action", "seek").put("pos", 345.5).put("sender", "peer1").put("title", "Dune").toString())
            .toString()
        val parsed = WatchPartyClient.parseNtfyStreamLine(valid)
        assertNotNull(parsed)
        assertEquals("seek", parsed!!.action)
        assertEquals(345.5, parsed.positionSec, 0.01)
        assertEquals("peer1", parsed.senderId)

        val keepalive = JSONObject().put("event", "keepalive").toString()
        assertNull(WatchPartyClient.parseNtfyStreamLine(keepalive))
        assertNull(WatchPartyClient.parseNtfyStreamLine("not-json"))
    }

    @Test
    fun smartHomeWebhook_normalizesUrlsAndBuildsCleanJsonPayload() {
        assertEquals("http://192.168.4.50:8123/api/webhook/movie", SmartHomeWebhook.normalizeUrl(" http://192.168.4.50:8123/api/webhook/movie "))
        assertEquals("", SmartHomeWebhook.normalizeUrl("ftp://bad.local"))
        assertEquals("", SmartHomeWebhook.normalizeUrl("   "))

        val payload = JSONObject(SmartHomeWebhook.buildPayload("PLAY", "Interstellar"))
        assertEquals("glassplayer", payload.getString("app"))
        assertEquals("play", payload.getString("event"))
        assertEquals("Interstellar", payload.getString("title"))
    }
}
