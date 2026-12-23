package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket

/** A server started the default way, as the ViewModel starts it, stays on loopback under unit tests. */
class Repair23Test {

    private class Store : CredentialStore {
        override fun getCredentials(): HubCredentials = HubCredentials()
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun updateFromLanConfig(
            openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
            scraperUrls: List<String>?, watchRegion: String?
        ) {}
    }

    @Test
    fun theDefaultServerBindsLoopbackUnderTests() {
        val server = LanConfigServer(keyStore = Store(), port = 0)
        try {
            server.start()
            val socket = LanConfigServer::class.java.getDeclaredField("serverSocket")
                .apply { isAccessible = true }
                .get(server) as ServerSocket
            assertTrue("test listener reachable from the LAN: ${socket.inetAddress}", socket.inetAddress.isLoopbackAddress)
        } finally {
            server.stop()
        }
    }
}
