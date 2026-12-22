package com.glassplayer.phone

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Signing out finishes quietly when Trakt rejects the token: TraktException is an IOException. */
class SignOutRejectedTest {

    @Test fun anExpiredTokenDoesNotBreakSignOut() = runBlocking {
        TestBackend().use { b ->
            b.authServer.enqueue(reply(code = 401))
            b.auth.signOut()
            assertNull(b.store.load())
            assertFalse(b.auth.signedIn.value)
        }
    }
}
