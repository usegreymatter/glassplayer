package com.glassplayer.tv.hub.data

import android.content.SharedPreferences

/**
 * Storage helpers for the hashes of automatically built addon links (never the URLs themselves).
 * Kept out of SecureKeyStore.kt so that file stays within its size baseline.
 */
private const val KEY_AUTO_SOURCE_HASHES = "auto_source_hashes"

internal fun readAutoSourceHashes(prefs: SharedPreferences): Set<String> =
    prefs.getString(KEY_AUTO_SOURCE_HASHES, null)
        ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet().orEmpty()

internal fun writeAutoSourceHashes(prefs: SharedPreferences, hashes: Set<String>) {
    if (hashes.isEmpty()) prefs.edit().remove(KEY_AUTO_SOURCE_HASHES).apply()
    else prefs.edit().putString(KEY_AUTO_SOURCE_HASHES, hashes.joinToString(",")).apply()
}
