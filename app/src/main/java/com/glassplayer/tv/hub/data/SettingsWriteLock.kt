package com.glassplayer.tv.hub.data

/**
 * The ONE process-wide writer lock for the addon list, its auto-built hashes and the config revision.
 *
 * Every writer that does read -> decide -> write on those settings holds it for the whole sequence:
 * the phone page's /save, /api/import-setup and /build-sources ([LanConfigServer.saveLock] IS this
 * lock) and the background source sync ([AutoSourceLinks.ensure]). Never hold it across network I/O,
 * and never take another lock while holding it (so no lock-order inversion is possible).
 */
internal object SettingsWriteLock {
    val lock = Any()
}
