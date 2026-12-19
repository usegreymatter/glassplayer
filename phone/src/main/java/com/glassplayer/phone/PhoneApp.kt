package com.glassplayer.phone

import android.app.Application
import com.glassplayer.phone.auth.EncryptedTokenStore

class PhoneApp : Application() {
    val config = AppConfig(BuildConfig.TRAKT_CLIENT_ID, BuildConfig.TMDB_API_KEY)

    /** Lazy: opening the encrypted store needs a Context and is skipped on an unconfigured build. */
    val graph by lazy { AppGraph(config, EncryptedTokenStore(this)) }
}
