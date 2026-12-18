package com.glassplayer.tv.hub.data

import java.security.MessageDigest

/** Result of one [AutoSourceLinks.ensure] call. Carries no URLs, keys or hosts. */
enum class AutoSourceOutcome { CREATED, REPLACED, UNCHANGED, USER_LINKS_PRESENT, NO_CONFIG, NO_RD_KEY }

/**
 * Builds addon links from the verified source config for a Real-Debrid API key and saves them as
 * ordinary addon entries through the store's normal (encrypted) path.
 *
 * Rules: a user-entered link always wins and is never touched; auto-built entries are only
 * remembered as SHA-256 hashes (never the URL) so they can be told apart from user links and be
 * replaced when the RD key changes. Nothing here logs.
 */
object AutoSourceLinks {

    /** Only a pasted RD API key can fill the template; OAuth access tokens are not API keys. */
    internal fun apiKeyOrNull(creds: HubCredentials): String? =
        creds.rdAccessToken?.trim()?.takeIf {
            it.isNotEmpty() && creds.rdTokenExpiresAtMs == Long.MAX_VALUE
        }

    fun hash(url: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(StreamScraperClient.normalizeBaseUrl(url).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** True when there is at least one addon link and every one of them was auto-built. */
    fun allAuto(urls: List<String>, autoHashes: Set<String>): Boolean =
        urls.isNotEmpty() && autoHashes.isNotEmpty() && urls.all { hash(it) in autoHashes }

    /**
     * Root cause (r6): the "no user links" check and the write were not atomic with the phone page's
     * /save (different locks), so a user link saved between them was overwritten by the sync. The whole
     * read -> decide -> write now runs under [SettingsWriteLock] (the same lock /save holds), and bumps
     * the config revision when it changes anything so stale forms cannot clobber it either.
     * [config] is fetched by the caller BEFORE this call, so no network I/O happens under the lock.
     */
    fun ensure(store: CredentialStore, config: SourceConfig?): AutoSourceOutcome =
        synchronized(SettingsWriteLock.lock) { ensureLocked(store, config) }

    private fun ensureLocked(store: CredentialStore, config: SourceConfig?): AutoSourceOutcome {
        val creds = store.getCredentials()
        val key = apiKeyOrNull(creds) ?: return AutoSourceOutcome.NO_RD_KEY
        val existing = creds.scraperBaseUrls
        val autoHashes = store.getAutoSourceHashes()
        val userLinks = existing.filter { hash(it) !in autoHashes }
        if (userLinks.isNotEmpty()) return AutoSourceOutcome.USER_LINKS_PRESENT
        if (config == null) return AutoSourceOutcome.NO_CONFIG
        val built = config.buildAddons(key)
            .map { StreamScraperClient.normalizeBaseUrl(it.url) }
            .filter { it.startsWith("https://") }
            .distinct()
        if (built.isEmpty()) return AutoSourceOutcome.NO_CONFIG
        if (existing == built) return AutoSourceOutcome.UNCHANGED
        store.updateFromLanConfig(scraperUrls = built)
        store.setAutoSourceHashes(built.map { hash(it) }.toSet())
        store.bumpConfigRevision()
        return if (existing.isEmpty()) AutoSourceOutcome.CREATED else AutoSourceOutcome.REPLACED
    }

    /**
     * Launch-time refresh only maintains links that are already auto-built (config rotated). It never
     * creates links for a user who has none, so deleting them is respected until the RD key is saved again.
     */
    fun ensureOnLaunch(store: CredentialStore, config: SourceConfig?): AutoSourceOutcome =
        // The "already auto-built" check is part of the decision, so it is made inside the lock too.
        synchronized(SettingsWriteLock.lock) {
            if (store.getCredentials().autoFilmSources) ensureLocked(store, config) else AutoSourceOutcome.UNCHANGED
        }

    fun changed(o: AutoSourceOutcome): Boolean = o == AutoSourceOutcome.CREATED || o == AutoSourceOutcome.REPLACED
}

/** Process-wide wiring: one manager, at most one launch refresh, plus a refresh after an RD key save. */
object SourceConfigRuntime {
    private val launchStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    @Volatile
    private var manager: SourceConfigManager? = null

    @Synchronized
    fun manager(filesDir: java.io.File): SourceConfigManager =
        manager ?: SourceConfigManager.fromBuildConfig(filesDir).also { manager = it }

    fun cached(): SourceConfig? = manager?.cached()

    /** Blocking; call off the main thread. Null when this launch already refreshed. */
    fun onLaunch(filesDir: java.io.File, store: CredentialStore): AutoSourceOutcome? {
        if (!launchStarted.compareAndSet(false, true)) return null
        val m = manager(filesDir)
        if (!m.isConfigured) return null
        return AutoSourceLinks.ensureOnLaunch(store, m.refreshBlocking())
    }

    /** Blocking; call off the main thread after a new RD key was stored. */
    fun onRdKeySaved(filesDir: java.io.File, store: CredentialStore): AutoSourceOutcome {
        val m = manager(filesDir)
        return AutoSourceLinks.ensure(store, if (m.isConfigured) m.refreshBlocking() else null)
    }
}

/** What counts as "set up". Real-Debrid (or another debrid) is the ONLY required item. */
object SetupReadiness {
    fun requiredTotal(): Int = 1

    fun requiredDone(creds: HubCredentials): Int = if (creds.hasRdAuth) 1 else 0

    /** Any connected debrid is enough; addon links and TMDB are never required. */
    fun isReady(creds: HubCredentials): Boolean = creds.hasAnyDebridAuth

    /** "Built-in ✓" only when a build-time key exists and the user has not supplied their own. */
    fun tmdbChipLabel(creds: HubCredentials): String = when {
        // No "✓" here: CompactStatusPill owns the checkmark for active chips (it doubled to "✓ ✓").
        creds.usesBuiltInTmdbKey -> "TMDB Built-in"
        creds.hasTmdbKey -> "TMDB"
        else -> "TMDB (Optional)"
    }
}
