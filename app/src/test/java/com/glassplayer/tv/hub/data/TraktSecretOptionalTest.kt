package com.glassplayer.tv.hub.data

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression: the TV must not demand a Trakt client secret. The fake transport is an interceptor so
 * this file also compiles against the pre-fix client, where all three tests fail.
 */
class TraktSecretOptionalTest {
    private val sent = mutableListOf<Request>()

    private val http = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            sent += request
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(
                    """{"access_token":"a2","refresh_token":"r2","expires_in":100}"""
                        .toResponseBody("application/json".toMediaType())
                )
                .build()
        }
        .build()

    private val creds = HubCredentials(traktClientId = "cid", traktRefreshToken = "r1")

    private fun sentBody(): JSONObject {
        val buffer = Buffer()
        sent.single().body!!.writeTo(buffer)
        return JSONObject(buffer.readUtf8())
    }

    @Test
    fun clientIdAloneCountsAsCredentials() {
        assertTrue(creds.hasTraktClientCreds)
    }

    @Test
    fun pollsWithoutSecret() = runBlocking {
        val token = TraktClient(httpClient = http).pollDeviceToken(creds, "dev")
        assertEquals("a2", token?.accessToken)
        assertFalse(sentBody().has("client_secret"))
    }

    @Test
    fun refreshesWithoutSecret() = runBlocking {
        val token = TraktClient(httpClient = http).refreshToken(creds)
        assertEquals("a2", token?.accessToken)
        assertFalse(sentBody().has("client_secret"))
    }
}
