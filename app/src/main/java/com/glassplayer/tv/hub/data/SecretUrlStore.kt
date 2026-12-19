package com.glassplayer.tv.hub.data

import android.content.SharedPreferences

/**
 * URL settings that may embed a credential. They are kept encrypted; a plaintext entry left by an older
 * build is moved over the first time it is read. A plaintext entry, when present, is always the newest
 * value, because every write here removes it.
 */
internal class SecretUrlStore(
    private val plaintext: (String) -> String?,
    private val removePlaintext: (String) -> Unit,
    private val decrypt: (String) -> String?,
    /** Stores (null removes) an encrypted entry; true only when the write is known to be on disk. */
    private val encrypt: (String, String?) -> Boolean
) {
    /** The URL under the legacy plaintext name [key], or "" when none is stored. */
    fun read(key: String): String = synchronized(LOCK) {
        val legacy = plaintext(key)
        if (legacy == null) {
            decrypt(encryptedKey(key)).orEmpty()
        } else {
            moveToEncrypted(key, legacy)
            legacy
        }
    }

    /**
     * The plaintext goes only once the encrypted copy is durably written AND reads back; a failed move is
     * retried next time. Reading back alone is not enough: a failed disk write still reads back from memory.
     */
    private fun moveToEncrypted(key: String, legacy: String) {
        runCatching {
            val durable = encrypt(encryptedKey(key), legacy.ifBlank { null })
            if (durable && decrypt(encryptedKey(key)).orEmpty() == legacy.ifBlank { "" }) removePlaintext(key)
        }
    }

    /** Stores [value] encrypted; blank clears it. Any old plaintext stays if the write did not reach disk. */
    fun write(key: String, value: String) {
        synchronized(LOCK) {
            if (encrypt(encryptedKey(key), value.ifBlank { null })) removePlaintext(key)
        }
    }

    private fun encryptedKey(key: String) = "enc_$key"

    companion object {
        /** Shared by every instance: several stores open the same preference files. */
        private val LOCK = Any()

        fun over(prefs: SharedPreferences, decrypt: (String) -> String?, encrypt: (String, String?) -> Boolean) =
            SecretUrlStore(
                plaintext = { prefs.getString(it, null) },
                removePlaintext = { prefs.edit().remove(it).apply() },
                decrypt = decrypt,
                encrypt = encrypt
            )
    }
}

/**
 * In-memory copy of one secret that is read on every recomposition, so it is not decrypted each time.
 * An empty result is not kept: reading an absent entry is cheap, and a failed read gets another try.
 */
internal class SecretMemo {
    private var value: String? = null

    @Synchronized
    fun get(load: () -> String): String = value ?: load().also { if (it.isNotEmpty()) value = it }

    @Synchronized
    fun set(newValue: String, save: () -> Unit) {
        save()
        value = newValue.ifEmpty { null }
    }
}
