package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.DebridException
import com.glassplayer.tv.hub.data.RealDebridException
import com.glassplayer.tv.hub.data.TraktException
import com.glassplayer.tv.hub.voice.OpenAiVoiceClient
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ErrorTextTest {
    private fun res(t: Throwable) = errorWording(t)?.res

    @Test
    fun realDebridCodesPickTheirOwnWording() {
        assertEquals(R.string.error_rd_other_network, res(RealDebridException(403, 9, "english")))
        assertEquals(R.string.error_rd_reconnect, res(RealDebridException(401, 8, "english")))
        assertEquals(R.string.error_rd_too_many, res(RealDebridException(503, 21, "english")))
        assertEquals(R.string.error_debrid_rate, res(RealDebridException(429, 34, "english")))
    }

    @Test
    fun debridHttpCodesPickTheirOwnWording() {
        assertEquals(R.string.error_debrid_other_network, res(DebridException(403, true, "english")))
        assertEquals(R.string.error_debrid_key, res(DebridException(401, false, "english")))
        assertEquals(R.string.error_debrid_timeout, res(DebridException(408, false, "english")))
        assertEquals(R.string.error_debrid_no_stream, res(DebridException(404, false, "english")))
        assertEquals(ErrorWording(R.string.error_debrid_down, 502), errorWording(DebridException(502, false, "english")))
        assertEquals(ErrorWording(R.string.error_debrid_failed, 400), errorWording(DebridException(400, false, "english")))
    }

    @Test
    fun openAiTraktAndNetworkFailuresAreWorded() {
        assertEquals(R.string.error_openai_key, res(OpenAiVoiceClient.OpenAiApiException(401, "english")))
        assertEquals(R.string.error_openai_rate, res(OpenAiVoiceClient.OpenAiApiException(429, "english")))
        assertEquals(R.string.error_trakt_creds, res(TraktException(null, "english")))
        assertEquals(R.string.error_trakt_auth, res(TraktException(401, "english")))
        assertEquals(R.string.error_network, res(UnknownHostException("host")))
        assertEquals(R.string.error_network, res(SocketTimeoutException()))
    }

    @Test
    fun onlyAppLocalisedTextIsShownAsIs() {
        assertEquals("نص", errorWording(IllegalStateException("نص"))?.literal)
        assertNull(errorWording(IOException("raw english")))
        assertNull(errorWording(RuntimeException("raw english")))
        assertNull(errorWording(null))
    }

    @Test
    fun progressCountIsReadFromTheClientStatusLine() {
        assertEquals(2 to 5, streamProgressCount("Checking stream 2/5 on Real-Debrid"))
        assertNull(streamProgressCount("Checking your services"))
    }
}
