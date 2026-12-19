package com.glassplayer.phone.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class EncryptedTokenStore(context: Context) : TokenStore {
    private val prefs: SharedPreferences = context.applicationContext.let { app ->
        // A file whose Keystore key is lost can never be read again: start over (signed out).
        runCatching { open(app) }.getOrElse {
            app.deleteSharedPreferences(FILE)
            open(app)
        }
    }

    override fun load(): Tokens? {
        val access = prefs.getString(ACCESS, null) ?: return null
        val refresh = prefs.getString(REFRESH, null) ?: return null
        return Tokens(access, refresh, prefs.getLong(EXPIRES_AT, 0L))
    }

    // commit(), not apply(): a refresh token works once, so the new one must be on disk.
    override fun save(tokens: Tokens) {
        prefs.edit()
            .putString(ACCESS, tokens.accessToken)
            .putString(REFRESH, tokens.refreshToken)
            .putLong(EXPIRES_AT, tokens.expiresAtMs)
            .commit()
    }

    override fun clear() {
        prefs.edit().clear().commit()
    }

    private fun open(app: Context): SharedPreferences = EncryptedSharedPreferences.create(
        app,
        FILE,
        MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    private companion object {
        const val FILE = "trakt_tokens"
        const val ACCESS = "access"
        const val REFRESH = "refresh"
        const val EXPIRES_AT = "expires_at"
    }
}
