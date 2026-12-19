package com.glassplayer.phone

/** Build-time keys. Not a data class, so no generated `toString` can print them. */
class AppConfig(val traktClientId: String, val tmdbKey: String) {
    val isConfigured: Boolean get() = traktClientId.isNotBlank() && tmdbKey.isNotBlank()
}
