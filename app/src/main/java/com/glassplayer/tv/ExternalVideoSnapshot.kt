package com.glassplayer.tv

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.glassplayer.tv.hub.data.ProfileStore
import com.glassplayer.tv.hub.data.SecureKeyStore
import com.glassplayer.tv.hub.data.StoredPin
import com.glassplayer.tv.hub.data.readStoredPin
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/*
 * A strict, read-only look at the stored profiles for the external-video gate. Unlike ProfileStore it never
 * creates a profile or a key, and it keeps "nothing stored" apart from "stored but unreadable".
 */

internal data class GateProfile(val id: String, val name: String, val isKids: Boolean, val pinRecord: String?) {
    override fun toString(): String = "GateProfile(id=$id, isKids=$isKids)" // never the PIN record
}

internal sealed interface ProfileSnapshot {
    /** No profile state of any kind was ever stored. */
    data object Absent : ProfileSnapshot
    /** Unreadable, contradictory or ambiguous: refused. */
    data object Unknown : ProfileSnapshot
    data class Known(val activeId: String, val profiles: List<GateProfile>) : ProfileSnapshot
}

private const val PIN_UNLOCK_KEY = "profile_pin_unlock"
private const val PIN_GRACE_KEY = "profile_pin_grace_window"

/** Disk and key-store reads: never call on the main thread. */
internal fun readProfileSnapshot(context: Context): ProfileSnapshot = try {
    val app = context.applicationContext
    readProfileSnapshot(
        app.filesDir,
        app.getSharedPreferences(SecureKeyStore.PREFS_NAME, Context.MODE_PRIVATE),
        ::openWithExistingKey
    )
} catch (_: Throwable) {
    ProfileSnapshot.Unknown
}

/** [open] decrypts one stored value; null = it cannot be read. */
internal fun readProfileSnapshot(
    filesDir: File,
    prefs: SharedPreferences,
    open: (String) -> String?
): ProfileSnapshot = try {
    strictSnapshot(filesDir, prefs.all, open) ?: ProfileSnapshot.Unknown
} catch (_: Throwable) {
    ProfileSnapshot.Unknown
}

/** Null = unknown. */
private fun strictSnapshot(filesDir: File, stored: Map<String, *>, open: (String) -> String?): ProfileSnapshot? {
    val index = File(filesDir, ProfileStore.INDEX_FILE_NAME)
    val pinKeys = stored.keys.filter { it.startsWith(SecureKeyStore.KEY_PROFILE_PIN_PREFIX) }
    val rdKeys = stored.keys.filter { it.startsWith(SecureKeyStore.KEY_PROFILE_RD_PREFIX) }
    if (!index.exists()) {
        val traces = SecureKeyStore.KEY_ACTIVE_PROFILE_ID in stored || PIN_UNLOCK_KEY in stored ||
            PIN_GRACE_KEY in stored || pinKeys.isNotEmpty() || rdKeys.isNotEmpty() ||
            File(filesDir, ProfileStore.INDEX_FILE_NAME + ".tmp").exists() ||
            !File(filesDir, "profiles").list().isNullOrEmpty()
        return if (traces) null else ProfileSnapshot.Absent
    }

    val entries = strictIndex(index.readText(Charsets.UTF_8)) ?: return null
    val ids = entries.map { it.id }
    val keys = ids.map { SecureKeyStore.sanitizeProfileKey(it) }
    if (ids.toSet().size != ids.size || keys.toSet().size != keys.size) return null
    if (ProfileStore.DEFAULT_PROFILE_ID !in ids) return null

    val activeId = if (SecureKeyStore.KEY_ACTIVE_PROFILE_ID in stored) {
        stored[SecureKeyStore.KEY_ACTIVE_PROFILE_ID] as? String ?: return null
    } else {
        ProfileStore.DEFAULT_PROFILE_ID
    }
    if (activeId !in ids) return null
    if (pinKeys.any { it.removePrefix(SecureKeyStore.KEY_PROFILE_PIN_PREFIX) !in keys }) return null
    if (rdKeys.any { it.removePrefix(SecureKeyStore.KEY_PROFILE_RD_PREFIX) !in keys }) return null

    val profiles = entries.map { entry ->
        val key = SecureKeyStore.sanitizeProfileKey(entry.id)
        val rdName = SecureKeyStore.KEY_PROFILE_RD_PREFIX + key
        if (rdName in stored && (stored[rdName] as? String)?.let(open) == null) return null
        val pinName = SecureKeyStore.KEY_PROFILE_PIN_PREFIX + key
        val record = when (val pin = readStoredPin(pinName in stored) { (stored[pinName] as? String)?.let(open) }) {
            StoredPin.Absent -> null
            StoredPin.Unreadable -> return null
            is StoredPin.Readable -> pin.record
        }
        if ((record != null) != entry.hasPin) return null // contradicts the index, in either direction
        GateProfile(entry.id, entry.name, entry.isKids, record)
    }
    return ProfileSnapshot.Known(activeId, profiles)
}

private class IndexEntry(val id: String, val name: String, val isKids: Boolean, val hasPin: Boolean)

private fun strictIndex(raw: String): List<IndexEntry>? {
    val tokener = JSONTokener(raw)
    val array = tokener.nextValue() as? JSONArray ?: return null
    if (tokener.nextClean() != '\u0000') return null // trailing text
    if (array.length() == 0) return null
    return (0 until array.length()).map { i ->
        val item = array.opt(i) as? JSONObject ?: return null
        val id = (item.opt("id") as? String)?.takeIf { it.isNotBlank() && it == it.trim() } ?: return null
        val name = (item.opt("name") as? String)?.takeIf { it.isNotBlank() } ?: return null
        val isKids = item.opt("isKids") as? Boolean ?: return null
        val hasPin = item.opt("hasPin") as? Boolean ?: return null
        IndexEntry(id, name.trim(), isKids, hasPin)
    }
}

/** Decrypts with the key that already exists. A missing key is a failure, never a reason to make one. */
private fun openWithExistingKey(encoded: String): String? = try {
    val payload = Base64.decode(encoded, Base64.NO_WRAP)
    val ivLength = payload[0].toInt() and 0xFF
    val keyStore = KeyStore.getInstance(SecureKeyStore.ANDROID_KEYSTORE).apply { load(null) }
    val key = keyStore.getKey(SecureKeyStore.KEY_ALIAS, null) as? SecretKey
    if (key == null || ivLength == 0 || payload.size <= 1 + ivLength) {
        null
    } else {
        val cipher = Cipher.getInstance(SecureKeyStore.TRANSFORMATION)
        val iv = payload.copyOfRange(1, 1 + ivLength)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(SecureKeyStore.GCM_TAG_BITS, iv))
        String(cipher.doFinal(payload.copyOfRange(1 + ivLength, payload.size)), StandardCharsets.UTF_8)
    }
} catch (_: Throwable) {
    null
}
