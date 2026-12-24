package com.glassplayer.tv

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import com.glassplayer.tv.hub.data.ProfileStore
import com.glassplayer.tv.hub.ui.PinGraceWindow
import com.glassplayer.tv.hub.ui.PinUnlock
import com.glassplayer.tv.hub.ui.ProfilePinPolicy
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/*
 * The launch PIN lock for the standalone phone server. Strictly read-only: no profile is created, no unlock is
 * erased and no key is provisioned. Reads the preference file and key alias that SecureKeyStore owns.
 */

/** Null = unknown, which callers treat as locked. */
internal fun storedPinLocked(
    index: File,
    activeId: String,
    hasStoredPin: (String) -> Boolean,
    unlock: () -> String?,
    window: () -> String?,
    nowMs: Long,
    bootCount: Int?
): Boolean? = runCatching {
    val profiles = if (index.exists()) ProfileStore.decodeProfilesJson(index.readText(Charsets.UTF_8)) else null
    val active = profiles?.firstOrNull { it.id == activeId }
    // An unreadable index, or an active profile nobody stored, is unknown.
    if (active == null && (profiles != null || activeId != ProfileStore.DEFAULT_PROFILE_ID)) return@runCatching null
    if (!hasStoredPin(activeId)) {
        // The index says PIN but the credential is gone: contradictory.
        return@runCatching if (active?.hasPin == true) null else false
    }
    val parts = unlock()?.split('|', limit = 3)
    val boot = parts?.getOrNull(0)?.toIntOrNull()
    val atMs = parts?.getOrNull(1)?.toLongOrNull()
    val id = parts?.getOrNull(2)
    val graced = active != null && !active.isKids && boot != null && atMs != null && id != null &&
        ProfilePinPolicy.isUnlockValid(
            PinUnlock(id, atMs, boot), activeId, PinGraceWindow.fromKey(window()), nowMs, bootCount
        )
    !graced
}.getOrNull()

/** Disk and key-store reads: never call on the main thread. */
internal fun storedPinLocked(context: Context): Boolean? = runCatching {
    val app = context.applicationContext
    val prefs = app.getSharedPreferences("glassplayer_hub_secure_prefs", Context.MODE_PRIVATE)
    fun decrypt(name: String): String? = runCatching {
        val payload = Base64.decode(prefs.getString(name, null)!!, Base64.NO_WRAP)
        val ivEnd = 1 + (payload[0].toInt() and 0xFF)
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = keys.getKey("glassplayer_hub_aes_gcm_v1", null) as SecretKey
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, payload.copyOfRange(1, ivEnd)))
        String(cipher.doFinal(payload.copyOfRange(ivEnd, payload.size)), Charsets.UTF_8)
    }.getOrNull()
    val activeId = prefs.getString("active_profile_id", null)?.trim()?.takeIf { it.isNotEmpty() }
        ?: ProfileStore.DEFAULT_PROFILE_ID
    storedPinLocked(
        index = File(app.filesDir, ProfileStore.INDEX_FILE_NAME),
        activeId = activeId,
        hasStoredPin = { prefs.contains("profile_pin_hash_" + it.replace(Regex("[^A-Za-z0-9_-]"), "_")) },
        unlock = { decrypt("profile_pin_unlock") },
        window = { decrypt("profile_pin_grace_window") },
        nowMs = SystemClock.elapsedRealtime(),
        bootCount = runCatching { Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT) }.getOrNull()
    )
}.getOrNull()
