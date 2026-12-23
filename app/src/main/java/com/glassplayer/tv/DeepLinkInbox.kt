package com.glassplayer.tv

import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** A deep link together with the intent it was parsed from. Compared by identity: each arrival is its own. */
internal class PendingDeepLink(val link: Pair<String, Int>, val source: Intent)

/** Holds a deep link until the Hub view model takes it, then makes sure that intent cannot replay it. */
internal class DeepLinkInbox {
    var pending: PendingDeepLink? by mutableStateOf(null)
        private set

    /** The last consumed URI, saved with the Activity state: a restored process gets the original intent again. */
    var consumedUri: String? = null
        private set

    fun receive(link: Pair<String, Int>, source: Intent) {
        consumedUri = null
        pending = PendingDeepLink(link, source)
    }

    /** Consumes only [origin]: a newer arrival between receipt and consumption stays pending. */
    fun consume(origin: PendingDeepLink) {
        consumedUri = origin.source.dataString
        origin.source.data = null
        if (pending === origin) pending = null
    }

    fun restore(savedUri: String?, intent: Intent?) {
        consumedUri = savedUri
        if (savedUri != null && intent?.dataString == savedUri) intent.data = null
    }
}
