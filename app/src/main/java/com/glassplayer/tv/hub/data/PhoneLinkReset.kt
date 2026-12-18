package com.glassplayer.tv.hub.data

/**
 * "Reset phone link" (Settings -> Phone setup). Root cause (r6): [LanConfigServer.resetSessionToken]
 * existed but nothing in the app called it, so once a setup link leaked (or was scanned by the wrong
 * phone) there was no way to revoke it short of waiting out the idle TTL.
 *
 * Rotates the persisted session token and returns the NEW phone setup URL (what the QR must show).
 * Blocking (secure-store write): call off the main thread. Returns null when no server is running;
 * then the persisted session is cleared so the next server start mints a fresh token.
 */
internal object PhoneLinkReset {
    fun rotate(server: LanConfigServer?, store: CredentialStore): String? {
        if (server == null || !server.isRunning) {
            (store as? SetupSessionStore)?.setSetupSession(null)
            return null
        }
        server.resetSessionToken()
        return server.localUrl()
    }
}
