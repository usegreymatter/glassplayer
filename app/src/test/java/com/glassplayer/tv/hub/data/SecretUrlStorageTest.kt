package com.glassplayer.tv.hub.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** URLs that can embed a credential must never be written to SharedPreferences as plaintext. */
class SecretUrlStorageTest {
    private fun source(path: String): String =
        listOf("src/main/java", "app/src/main/java").map { File("$it/com/glassplayer/tv/$path") }
            .first { it.isFile }.readText()

    @Test
    fun noPlaintextWriteRemainsForCredentialBearingUrls() {
        val store = source("hub/data/SecureKeyStore.kt")
        for (key in listOf("KEY_SMART_LIGHTS_WEBHOOK", "KEY_WATCH_PARTY_RELAY", "KEY_HOME_CACHE_SERVER_URL")) {
            assertFalse("$key is written in plaintext", store.contains("putString($key"))
            assertFalse("$key is read as plaintext", store.contains("getString($key"))
        }
        val player = source("PlayerPrefs.kt")
        assertFalse(player.contains("putString(KEY_FAMILY_SKIP_LIST_URL"))
        assertFalse(player.contains("getString(KEY_FAMILY_SKIP_LIST_URL"))
    }

    /** The plaintext file and the encrypted one; "sealed:" stands in for the Keystore cipher. */
    private class Files {
        val plain = HashMap<String, String>()
        val sealed = HashMap<String, String>()
        var cipherBroken = false
        var encrypts = 0

        fun store() = SecretUrlStore(
            plaintext = { plain[it] },
            removePlaintext = { plain.remove(it) },
            decrypt = { key -> sealed[key]?.removePrefix("sealed:") },
            encrypt = ::seal
        )

        /** Like `commit()` on Android: a failed disk write still updates the in-memory copy. */
        var commitFails = false

        private fun seal(key: String, value: String?): Boolean {
            if (value == null) {
                sealed.remove(key)
                return !commitFails
            }
            check(!cipherBroken) { "no key" }
            encrypts++
            sealed[key] = "sealed:$value"
            return !commitFails
        }
    }

    private val hook = "http://ha.example.test/api/webhook/abc"

    @Test
    fun aLegacyPlaintextUrlIsEncryptedOnceAndRemoved() {
        val files = Files().apply { plain["hook"] = hook }
        assertEquals(hook, files.store().read("hook"))
        assertFalse(files.plain.containsKey("hook"))
        assertEquals(listOf("sealed:$hook"), files.sealed.values.toList())
        assertEquals(hook, files.store().read("hook"))
        assertEquals(1, files.encrypts)
    }

    @Test
    fun aFailedMoveKeepsTheUrlAndIsRetried() {
        val files = Files().apply { plain["hook"] = hook; cipherBroken = true }
        assertEquals(hook, files.store().read("hook"))
        assertEquals(hook, files.plain["hook"])
        files.cipherBroken = false
        assertEquals(hook, files.store().read("hook"))
        assertTrue(files.plain.isEmpty())
    }

    /** Data-loss guard: the encrypted copy reads back from memory but never reached disk. */
    @Test
    fun aFailedCommitKeepsThePlaintext_andASucceedingOneRemovesIt() {
        val files = Files().apply { plain["hook"] = hook; commitFails = true }
        assertEquals(hook, files.store().read("hook"))
        assertEquals(hook, files.plain["hook"])
        files.store().write("hook", "http://new.example.test/y")
        assertEquals(hook, files.plain["hook"])
        files.commitFails = false
        assertEquals(hook, files.store().read("hook"))
        assertTrue(files.plain.isEmpty())
        assertEquals(listOf("sealed:$hook"), files.sealed.values.toList())
    }

    @Test
    fun plaintextLeftByAnOlderBuildIsNewerThanTheEncryptedCopy() {
        val files = Files()
        files.store().write("hook", hook)
        files.plain["hook"] = "http://new.example.test/x"
        assertEquals("http://new.example.test/x", files.store().read("hook"))
        files.plain["hook"] = "" // cleared on the older build
        assertEquals("", files.store().read("hook"))
        assertTrue(files.plain.isEmpty() && files.sealed.isEmpty())
    }

    @Test
    fun writingNeverLeavesPlaintextAndBlankClears() {
        val files = Files().apply { plain["hook"] = "http://old.example.test" }
        files.store().write("hook", hook)
        assertTrue(files.plain.isEmpty())
        assertEquals(hook, files.store().read("hook"))
        files.store().write("hook", "")
        assertEquals("", files.store().read("hook"))
        assertTrue(files.sealed.isEmpty())
    }

    @Test
    fun theMemoLoadsOnceAndFollowsWrites() {
        val memo = SecretMemo()
        var loads = 0
        var stored = ""
        val load = { loads++; stored }
        assertEquals("", memo.get(load))
        stored = hook
        assertEquals(hook, memo.get(load)) // an empty result is not kept
        assertEquals(hook, memo.get(load))
        assertEquals(2, loads)
        memo.set("http://other.example.test") { stored = "http://other.example.test" }
        assertEquals("http://other.example.test", memo.get(load))
        assertEquals(2, loads)
    }
}
