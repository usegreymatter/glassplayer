package com.glassplayer.tv.hub

import android.content.Context
import com.glassplayer.tv.hub.data.FakeLogin
import com.glassplayer.tv.hub.data.SecureKeyStore
import com.glassplayer.tv.hub.data.TraktLogin
import com.glassplayer.tv.hub.data.TraktLoginState
import com.glassplayer.tv.hub.data.TraktSignedOutMarker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** A signed-out Trakt login stays signed out across a restart, even when its erase never reached disk. */
@RunWith(RobolectricTestRunner::class)
class Repair20Test {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val markerPrefs = context.getSharedPreferences("repair20_marker", Context.MODE_PRIVATE)

    /** Like SharedPreferences: what is held changes even when the commit to disk fails. */
    private val memory = FakeLogin()
    private var onDisk = memory.creds
    private var commits = true
    private var beforeErase: () -> Unit = {}

    private fun commit(): Boolean {
        if (commits) onDisk = memory.creds
        return commits
    }

    /** A new process: preference memory is what the disk holds, and no owner state is left. */
    private fun coldStart(clearCommits: Boolean = true): TraktLogin {
        memory.creds = onDisk
        val marker = TraktSignedOutMarker(markerPrefs)
        return TraktLogin(
            read = { marker.hide(memory.creds) },
            write = { access, refresh, expiresAt -> memory.save(access, refresh, expiresAt); commit() },
            erase = { beforeErase(); memory.clear(); commit() },
            state = TraktLoginState(),
            now = { FakeLogin.NOW },
            markSignedOut = marker::set,
            clearSignedOut = { marker.clear() && clearCommits }
        )
    }

    private fun signOut(login: TraktLogin): Boolean {
        login.markDisconnected()
        return login.eraseIfDisconnected()
    }

    private fun signIn(login: TraktLogin): Boolean = login.saveSignIn(login.generation, "b1", "rb", 7_776_000L)

    private fun assertSignedOut(login: TraktLogin) {
        val creds = login.load()
        assertNull(creds.traktAccessToken)
        assertNull(creds.traktRefreshToken)
        assertEquals(0L, creds.traktTokenExpiresAtMs)
        assertEquals("cid", creds.traktClientId)
    }

    @Test fun aFailedEraseStaysSignedOutAfterARestart() {
        val login = coldStart()
        commits = false

        assertFalse(signOut(login))

        assertEquals("a1", onDisk.traktAccessToken)
        assertSignedOut(coldStart())
    }

    @Test fun aDeathBetweenTheMarkerAndTheEraseStaysSignedOut() {
        val login = coldStart()
        var afterDeath: String? = "unread"
        beforeErase = { afterDeath = coldStart().load().traktAccessToken }

        signOut(login)

        assertNull(afterDeath)
    }

    @Test fun aSignInAfterASignOutSurvivesARestart() {
        for (eraseCommits in listOf(false, true)) {
            commits = eraseCommits
            signOut(coldStart())
            commits = true

            assertTrue(signIn(coldStart()))

            assertEquals("b1", coldStart().load().traktAccessToken)
        }
    }

    @Test fun aSignInIsNotReportedUnlessBothCommitsSucceed() {
        signOut(coldStart())

        commits = false
        assertFalse(signIn(coldStart()))
        assertSignedOut(coldStart())

        commits = true
        assertFalse(signIn(coldStart(clearCommits = false)))
        assertSignedOut(coldStart())
    }

    @Test fun anExistingLoginWithoutAMarkerStaysSignedIn() {
        val creds = coldStart().load()

        assertEquals("a1", creds.traktAccessToken)
        assertEquals("r1", creds.traktRefreshToken)
    }

    @Test fun theStoreHidesTheExpiryOnFreshAndCachedReads() {
        context.getSharedPreferences("glassplayer_hub_secure_prefs", Context.MODE_PRIVATE)
            .edit().putLong("trakt_expires_at", 5L).commit()
        val store = SecureKeyStore(context)

        assertTrue(store.traktSignedOut.set())
        assertEquals(0L, store.getCredentials().traktTokenExpiresAtMs)
        assertTrue(store.traktSignedOut.clear())
        assertEquals(5L, store.getCredentials().traktTokenExpiresAtMs)
        assertTrue(store.traktSignedOut.set())
        assertEquals(0L, store.getCredentials().traktTokenExpiresAtMs)
    }
}
