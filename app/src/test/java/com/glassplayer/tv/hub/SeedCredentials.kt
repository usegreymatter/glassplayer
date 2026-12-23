package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.SecureKeyStore

/**
 * Robolectric has no AndroidKeyStore, so nothing encrypted can be saved: place [creds] in the read cache.
 * The write holds the store's monitor. The ViewModel's init reads credentials on an IO thread, and a read
 * that is still building when an unlocked write lands stores its empty result over the seed. Under the
 * monitor no read is in flight, and every later one returns the seed.
 */
internal fun SecureKeyStore.seedCredentials(creds: HubCredentials) = synchronized(this) {
    SecureKeyStore::class.java.getDeclaredField("cachedCredentials").apply { isAccessible = true }
        .set(this, creds)
}
