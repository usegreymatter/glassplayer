package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.RealDebridClient
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A list answer that was requested before a delete must not refill the cache with the deleted row. */
class Repair21Test {

    private class Store : CredentialStore {
        override fun getCredentials(): HubCredentials = HubCredentials(rdAccessToken = "test")
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun updateFromLanConfig(
            openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
            scraperUrls: List<String>?, watchRegion: String?
        ) {}
    }

    private val row = """[{"id":"t1","filename":"Old Film","hash":"abc","status":"downloaded"}]"""
    private var deleted = false
    private var deleteDuringNextList = true
    private lateinit var client: RealDebridClient

    /** The first list is answered with what the server held before the delete that lands while it is out. */
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        var body = ""
        if (request.method == "DELETE") {
            deleted = true
        } else {
            body = if (deleted) "[]" else row
            if (deleteDuringNextList) {
                deleteDuringNextList = false
                runBlocking { client.deleteTorrent("t1") }
            }
        }
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }.build()

    private fun newClient() = RealDebridClient(
        keyStore = Store(),
        apiBaseUrl = "https://rd.invalid/rest/1.0",
        httpClient = http,
        torrentsCacheTtlMs = 60_000L
    ).also { client = it }

    @Test
    fun theNextPollAfterADeleteDoesNotGetTheStaleList() = runBlocking {
        val rd = newClient()

        rd.getTorrents(limit = 20, page = 1, forceRefresh = false)

        assertEquals(emptyList<String>(), rd.getTorrents(limit = 20, page = 1, forceRefresh = false).map { it.id })
    }

    @Test
    fun theExistingTorrentLookupAfterADeleteDoesNotFindTheDeletedRow() = runBlocking {
        val rd = newClient()

        rd.findExistingDownloadedTorrentId("abc")

        assertNull(rd.findExistingDownloadedTorrentId("abc"))
    }
}
