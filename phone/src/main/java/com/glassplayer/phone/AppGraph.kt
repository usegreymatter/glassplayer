package com.glassplayer.phone

import com.glassplayer.phone.auth.AuthRepository
import com.glassplayer.phone.auth.TokenStore
import com.glassplayer.phone.data.LibraryRepository
import com.glassplayer.phone.data.TmdbApi
import com.glassplayer.tv.hub.data.TraktClient
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** The app's object graph: one of each, shared by every screen. */
class AppGraph(config: AppConfig, store: TokenStore) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
    private val trakt = TraktClient(http)

    val auth = AuthRepository(config, store, trakt)
    val tmdb = TmdbApi(config.tmdbKey, http)
    val library = LibraryRepository(config.traktClientId, trakt, auth, tmdb)
}
