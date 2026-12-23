package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LAN_LOOPBACK_PROPERTY
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.lanBindEndpoint
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket

/** Pins the bind address: no argument means every interface (the phone needs it), an explicit one is honoured. */
class LanDefaultBindTest {

    private class Store : CredentialStore {
        override fun getCredentials(): HubCredentials = HubCredentials()
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun updateFromLanConfig(
            openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
            scraperUrls: List<String>?, watchRegion: String?
        ) {}
    }

    /** The socket the server actually bound; read by reflection because the field is private. */
    private fun boundSocket(server: LanConfigServer): ServerSocket =
        LanConfigServer::class.java.getDeclaredField("serverSocket")
            .apply { isAccessible = true }
            .get(server) as ServerSocket

    @Test
    fun serverBuiltWithoutBindAddress_defaultsToTheWildcardAddress() {
        // The shipped app never has the test property; checked without opening a LAN listener.
        val previous = System.clearProperty(LAN_LOOPBACK_PROPERTY)
        try {
            val server = LanConfigServer(keyStore = Store(), port = 0)
            val address = LanConfigServer::class.java.getDeclaredField("bindAddress")
                .apply { isAccessible = true }
                .get(server) as java.net.InetAddress?
            assertTrue(
                "default bind must be the wildcard address, got $address",
                lanBindEndpoint(address, 0).address.isAnyLocalAddress
            )
        } finally {
            if (previous != null) System.setProperty(LAN_LOOPBACK_PROPERTY, previous)
        }
    }

    @Test
    fun serverBuiltWithLoopbackBindAddress_bindsOnlyLoopback() {
        val server = LanConfigServer(
            keyStore = Store(),
            port = 0,
            bindAddress = java.net.InetAddress.getLoopbackAddress()
        )
        try {
            server.start()
            assertTrue(
                "explicit loopback bind must stay on loopback, got ${boundSocket(server).inetAddress}",
                boundSocket(server).inetAddress.isLoopbackAddress
            )
        } finally {
            server.stop()
        }
    }
}
