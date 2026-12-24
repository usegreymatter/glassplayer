package com.glassplayer.tv.hub.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.glassplayer.tv.PlayerPrefs
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Minimal credential store contract for [RealDebridClient] and [LanConfigServer].
 */
interface CredentialStore : PinGraceStorage, ProfilePinRecords {
    fun getCredentials(): HubCredentials
    fun saveRdClientCreds(clientId: String, clientSecret: String)
    fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long)
    fun setRdApiKey(apiKey: String) {}
    fun updateFromLanConfig(
        openAiKey: String? = null,
        tmdbKey: String? = null,
        subdlKey: String? = null,
        openSubtitlesKey: String? = null,
        scraperUrls: List<String>? = null,
        watchRegion: String? = null
    )
    fun updateExtendedLanConfig(
        traktClientId: String? = null,
        traktClientSecret: String? = null,
        preferredSubtitleLang: String? = null,
        tvSupportsDolbyVision: Boolean? = null
    ) {}

    /**
     * Monotonic revision of the credential-bearing URL settings (addon list, home cache, smart
     * lights, watch-party relay). The companion form embeds it and /save rejects any other value,
     * so a stale form can never overwrite newer settings. Default 0 = store without revisions.
     */
    fun getConfigRevision(): Long = 0L
    fun bumpConfigRevision() {}

    fun getBackupRdApiKey(): String? = null
    fun setBackupRdApiKey(key: String?) {}

    /** SHA-256 hashes of addon links built automatically from the source config (never the URLs). */
    fun getAutoSourceHashes(): Set<String> = emptySet()
    fun setAutoSourceHashes(hashes: Set<String>) {}

    fun saveTorBoxApiKey(key: String) {}
    fun saveAllDebridApiKey(key: String) {}
    fun savePremiumizeApiKey(key: String) {}

    fun getProfileRdApiKey(profileId: String): String? = null
    fun setProfileRdApiKey(profileId: String, key: String?) {}

    fun getActiveProfileId(): String = DEFAULT_PROFILE_ID
    fun setActiveProfileId(profileId: String) {}

    fun getPreferredAudioLang(): String = getCredentials().preferredAudioLang
    fun setPreferredAudioLang(lang: String) {}

    fun getAlwaysChooseSource(): Boolean = getCredentials().alwaysChooseSource
    fun setAlwaysChooseSource(enabled: Boolean) {}

    fun getThemeMode(): String = getCredentials().themeMode
    fun setThemeMode(mode: String) {}

    fun getHomeLayout(): String = getCredentials().homeLayout
    fun setHomeLayout(layout: String) {}

    fun getAmbientScreensaverEnabled(): Boolean = getCredentials().ambientScreensaverEnabled
    fun setAmbientScreensaverEnabled(enabled: Boolean) {}

    fun getSmartLightsWebhookUrl(): String = getCredentials().smartLightsWebhookUrl
    fun setSmartLightsWebhookUrl(url: String) {}

    fun getWatchPartyRelayUrl(): String = getCredentials().watchPartyRelayUrl
    fun setWatchPartyRelayUrl(url: String) {}

    fun getHomeCacheServerUrl(): String = getCredentials().homeCacheServerUrl
    fun setHomeCacheServerUrl(url: String) {}

    fun getHdrMode(): String = getCredentials().hdrMode
    fun setHdrMode(mode: String) {}

    fun getCinemaClarity(): String = getCredentials().cinemaClarity
    fun setCinemaClarity(clarity: String) {}

    fun getAutoDayNightTheme(): Boolean = getCredentials().autoDayNightTheme
    fun setAutoDayNightTheme(enabled: Boolean) {}

    fun getEffectiveRdAccessToken(): String? {
        val activeId = getActiveProfileId()
        val profileKey = getProfileRdApiKey(activeId)?.takeIf { it.isNotBlank() }
        if (profileKey != null) return profileKey
        return getCredentials().rdAccessToken?.takeIf { it.isNotBlank() }
    }

    companion object {
        const val DEFAULT_PROFILE_ID = "default"
    }
}

/**
 * Lightweight Android Keystore AES/GCM/NoPadding wrapper over SharedPreferences.
 * Stores sensitive API keys and OAuth tokens encrypted at rest without extra Gradle dependencies.
 */
class SecureKeyStore(context: Context) : CredentialStore, SetupSessionStore {
    override fun getSetupSession(): String? = getEncrypted("setup_session_v1")
    override fun setSetupSession(value: String?) { commitEncrypted("setup_session_v1", value) } // durable: a spent link stays spent

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    internal fun secretUrlsOver(plaintext: SharedPreferences) = SecretUrlStore.over(plaintext, ::getEncrypted, ::commitEncrypted)
    private val secretUrls = secretUrlsOver(prefs)
    internal val traktSignedOut = TraktSignedOutMarker(context.applicationContext.getSharedPreferences("glassplayer_trakt_state", Context.MODE_PRIVATE))

    @Volatile
    private var cachedSecretKey: SecretKey? = null

    @Volatile
    private var cachedCredentials: HubCredentials? = null

    @Synchronized
    override fun getCredentials(): HubCredentials {
        cachedCredentials?.let { return traktSignedOut.hide(it) }
        val scraperUrlsRaw = getEncrypted(KEY_SCRAPER_URLS)
        val parsedUrls = scraperUrlsRaw
            ?.split('\n', ',')
            ?.map { StreamScraperClient.normalizeBaseUrl(it) }
            ?.filter { it.startsWith("http://") || it.startsWith("https://") }
            ?.distinct()
            ?: HubCredentials.DEFAULT_SCRAPER_URLS

        val region = resolveWatchRegion(prefs.getString(KEY_WATCH_REGION, null), java.util.Locale.getDefault().country)

        val subLang = storedPreferredSubtitleLang() ?: defaultSubtitleLang(uiLanguage(), PlayerPrefs.SUBTITLE_LANGUAGE_CODES)

        val audioLang = resolveAudioLang(storedPreferredAudioLang(), uiLanguage())

        val supportsDv = prefs.getBoolean(KEY_TV_SUPPORTS_DV, false)
        val hideCam = prefs.getBoolean(KEY_HIDE_CAM_STREAMS, false)
        val alwaysChooseSource = prefs.getBoolean(KEY_ALWAYS_CHOOSE_SOURCE, false)
        val themeMode = prefs.getString(KEY_THEME_MODE, DEFAULT_THEME_MODE)
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_THEME_MODE
        val rawHomeLayout = prefs.getString(KEY_HOME_LAYOUT, null)
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotEmpty() }
        val homeLayout = if (!prefs.getBoolean(KEY_MIGRATED_SPATIAL_V75, false)) {
            val migrated = if (rawHomeLayout == null || rawHomeLayout == "left_rail") {
                DEFAULT_HOME_LAYOUT
            } else {
                rawHomeLayout
            }
            prefs.edit()
                .putBoolean(KEY_MIGRATED_SPATIAL_V75, true)
                .putString(KEY_HOME_LAYOUT, migrated)
                .apply()
            migrated
        } else {
            rawHomeLayout ?: DEFAULT_HOME_LAYOUT
        }
        val ambientScreensaver = prefs.getBoolean(KEY_AMBIENT_SCREENSAVER, true)
        val smartLightsWebhook = SmartHomeWebhook.normalizeUrl(secretUrls.read(KEY_SMART_LIGHTS_WEBHOOK))
        val watchPartyRelay = secretUrls.read(KEY_WATCH_PARTY_RELAY).trim()
        val homeCacheServerUrl = HomeCacheClient.normalizeServerUrl(secretUrls.read(KEY_HOME_CACHE_SERVER_URL))
        val rawHdrMode = prefs.getString(KEY_HDR_MODE, null)
        val hdrMode = if (rawHdrMode != null) {
            HdrMode.fromKey(rawHdrMode).key
        } else if (supportsDv) {
            HdrMode.DOLBY_VISION.key
        } else {
            DEFAULT_HDR_MODE
        }
        val cinemaClarity = CinemaClarity.fromKey(
            prefs.getString(KEY_CINEMA_CLARITY, DEFAULT_CINEMA_CLARITY)
        ).key
        val autoDayNightTheme = prefs.getBoolean(KEY_AUTO_DAY_NIGHT_THEME, false)
        val hasBackupRd = !getBackupRdApiKey().isNullOrBlank()

        val creds = HubCredentials(
            rdAccessToken = getEncrypted(KEY_RD_ACCESS_TOKEN),
            rdRefreshToken = getEncrypted(KEY_RD_REFRESH_TOKEN),
            rdClientId = getEncrypted(KEY_RD_CLIENT_ID),
            rdClientSecret = getEncrypted(KEY_RD_CLIENT_SECRET),
            rdTokenExpiresAtMs = prefs.getLong(KEY_RD_EXPIRES_AT, 0L),
            traktAccessToken = getEncrypted(KEY_TRAKT_ACCESS_TOKEN),
            traktRefreshToken = getEncrypted(KEY_TRAKT_REFRESH_TOKEN),
            traktClientId = getEncrypted(KEY_TRAKT_CLIENT_ID),
            traktClientSecret = getEncrypted(KEY_TRAKT_CLIENT_SECRET),
            traktTokenExpiresAtMs = prefs.getLong(KEY_TRAKT_EXPIRES_AT, 0L),
            openAiApiKey = getEncrypted(KEY_OPENAI_API_KEY),
            tmdbApiKey = getEncrypted(KEY_TMDB_API_KEY),
            subdlApiKey = getEncrypted(KEY_SUBDL_API_KEY),
            openSubtitlesApiKey = getEncrypted(KEY_OPENSUBTITLES_API_KEY),
            scraperBaseUrls = parsedUrls,
            watchRegion = region,
            preferredSubtitleLang = subLang,
            tvSupportsDolbyVision = supportsDv,
            hideCamStreams = hideCam,
            hasBackupRdKey = hasBackupRd,
            preferredAudioLang = audioLang,
            alwaysChooseSource = alwaysChooseSource,
            themeMode = themeMode,
            homeLayout = homeLayout,
            ambientScreensaverEnabled = ambientScreensaver,
            smartLightsWebhookUrl = smartLightsWebhook,
            watchPartyRelayUrl = watchPartyRelay,
            homeCacheServerUrl = homeCacheServerUrl,
            hdrMode = hdrMode,
            cinemaClarity = cinemaClarity,
            autoDayNightTheme = autoDayNightTheme,
            torBoxApiKey = getEncrypted(KEY_TORBOX_API_KEY).orEmpty(),
            allDebridApiKey = getEncrypted(KEY_ALLDEBRID_API_KEY).orEmpty(),
            premiumizeApiKey = getEncrypted(KEY_PREMIUMIZE_API_KEY).orEmpty(),
            builtInTmdbKey = com.glassplayer.tv.BuildConfig.TMDB_API_KEY,
            autoFilmSources = AutoSourceLinks.allAuto(parsedUrls, readAutoSourceHashes(prefs))
        )
        cachedCredentials = creds
        return traktSignedOut.hide(creds)
    }

    @Synchronized
    override fun saveRdClientCreds(clientId: String, clientSecret: String) {
        putEncrypted(KEY_RD_CLIENT_ID, clientId.trim())
        putEncrypted(KEY_RD_CLIENT_SECRET, clientSecret.trim())
        cachedCredentials = null
    }

    @Synchronized
    override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {
        putEncrypted(KEY_RD_ACCESS_TOKEN, accessToken.trim())
        putEncrypted(KEY_RD_REFRESH_TOKEN, refreshToken.trim())
        val expiresAt = System.currentTimeMillis() + (expiresInSec.coerceIn(60L, MAX_TOKEN_TTL_SEC) * 1000L)
        prefs.edit().putLong(KEY_RD_EXPIRES_AT, expiresAt).apply()
        cachedCredentials = null
    }

    @Synchronized
    override fun setRdApiKey(apiKey: String) {
        val clean = apiKey.trim()
        if (clean.isEmpty()) return
        putEncrypted(KEY_RD_ACCESS_TOKEN, clean)
        prefs.edit()
            .remove(KEY_RD_REFRESH_TOKEN)
            .remove(KEY_RD_CLIENT_ID)
            .remove(KEY_RD_CLIENT_SECRET)
            .putLong(KEY_RD_EXPIRES_AT, Long.MAX_VALUE)
            .apply()
        cachedCredentials = null
    }

    override fun getAutoSourceHashes(): Set<String> = readAutoSourceHashes(prefs)

    @Synchronized
    override fun setAutoSourceHashes(hashes: Set<String>) {
        writeAutoSourceHashes(prefs, hashes); cachedCredentials = null
    }

    @Synchronized
    fun clearRdAuth() {
        prefs.edit()
            .remove(KEY_RD_ACCESS_TOKEN)
            .remove(KEY_RD_REFRESH_TOKEN)
            .remove(KEY_RD_CLIENT_ID)
            .remove(KEY_RD_CLIENT_SECRET)
            .remove(KEY_RD_EXPIRES_AT)
            .apply()
        cachedCredentials = null
    }

    /** False when the write did not reach disk; this process's preferences hold it all the same. */
    @Synchronized
    fun saveTraktTokens(accessToken: String, refreshToken: String, expiresAtMs: Long): Boolean {
        val editor = editEncrypted(KEY_TRAKT_ACCESS_TOKEN, accessToken.trim())
        editEncrypted(KEY_TRAKT_REFRESH_TOKEN, refreshToken.trim(), editor)
        cachedCredentials = null
        return editor.putLong(KEY_TRAKT_EXPIRES_AT, expiresAtMs).commit()
    }

    @Synchronized
    fun clearTraktAuth(): Boolean {
        cachedCredentials = null
        return prefs.edit().remove(KEY_TRAKT_ACCESS_TOKEN).remove(KEY_TRAKT_REFRESH_TOKEN)
            .remove(KEY_TRAKT_EXPIRES_AT).commit() // durable: a disconnected login stays gone
    }

    fun getOpenAiApiKey(): String? = getCredentials().openAiApiKey
    @Synchronized
    fun setOpenAiApiKey(key: String?) {
        putEncrypted(KEY_OPENAI_API_KEY, key?.trim())
        cachedCredentials = null
    }

    /** The key the user saved (never the built-in one); used by backup/LAN pages. */
    fun getTmdbApiKey(): String? = getCredentials().tmdbApiKey
    /** User key if set, else the built-in build-time key. Use this for TMDB requests. */
    fun getEffectiveTmdbApiKey(): String? = getCredentials().effectiveTmdbKey
    @Synchronized
    fun setTmdbApiKey(key: String?) {
        putEncrypted(KEY_TMDB_API_KEY, key?.trim())
        cachedCredentials = null
    }

    fun getSubdlApiKey(): String? = getCredentials().subdlApiKey
    @Synchronized
    fun setSubdlApiKey(key: String?) {
        putEncrypted(KEY_SUBDL_API_KEY, key?.trim())
        cachedCredentials = null
    }

    fun getOpenSubtitlesApiKey(): String? = getCredentials().openSubtitlesApiKey
    @Synchronized
    fun setOpenSubtitlesApiKey(key: String?) {
        putEncrypted(KEY_OPENSUBTITLES_API_KEY, key?.trim())
        cachedCredentials = null
    }

    fun getScraperBaseUrls(): List<String> = getCredentials().scraperBaseUrls

    @Synchronized
    fun setScraperBaseUrls(urls: List<String>) {
        val cleaned = urls.map { StreamScraperClient.normalizeBaseUrl(it) }
            .filter { it.startsWith("http://") || it.startsWith("https://") }
            .distinct()
        if (cleaned.isEmpty()) prefs.edit().remove(KEY_SCRAPER_URLS).apply()
        else putEncrypted(KEY_SCRAPER_URLS, cleaned.joinToString("\n"))
        cachedCredentials = null
        bumpConfigRevision()
    }

    fun getWatchRegion(): String = getCredentials().watchRegion

    @Synchronized
    fun setWatchRegion(region: String) {
        val clean = region.trim().uppercase()
        if (clean.length == 2 && clean.all { it in 'A'..'Z' }) {
            prefs.edit().putString(KEY_WATCH_REGION, clean).apply()
            cachedCredentials = null
        }
    }

    fun getPreferredSubtitleLang(): String = getCredentials().preferredSubtitleLang

    /** Only what was actually saved (null = never chosen). */
    fun storedPreferredSubtitleLang(): String? = normalizeSubtitlePref(prefs.getString(KEY_PREFERRED_SUB_LANG, null))
    fun storedPreferredAudioLang(): String? = prefs.getString(KEY_PREFERRED_AUDIO_LANG, null)?.trim()?.lowercase()

    @Synchronized
    fun setPreferredSubtitleLang(lang: String) {
        val clean = normalizeSubtitlePref(lang)
        if (clean != null) {
            prefs.edit().putString(KEY_PREFERRED_SUB_LANG, clean).apply()
            cachedCredentials = null
        }
    }

    override fun getPreferredAudioLang(): String = getCredentials().preferredAudioLang

    @Synchronized
    override fun setPreferredAudioLang(lang: String) {
        val clean = lang.trim().lowercase()
        if (clean.length == 2 && clean.all { it in 'a'..'z' }) {
            prefs.edit().putString(KEY_PREFERRED_AUDIO_LANG, clean).apply()
            cachedCredentials = null
        }
    }

    @Synchronized
    fun setTvSupportsDolbyVision(supported: Boolean) {
        prefs.edit().putBoolean(KEY_TV_SUPPORTS_DV, supported).apply()
        cachedCredentials = null
    }

    @Synchronized
    fun setHideCamStreams(hide: Boolean) {
        prefs.edit().putBoolean(KEY_HIDE_CAM_STREAMS, hide).apply()
        cachedCredentials = null
    }

    override fun getAlwaysChooseSource(): Boolean = getCredentials().alwaysChooseSource

    @Synchronized
    override fun setAlwaysChooseSource(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ALWAYS_CHOOSE_SOURCE, enabled).apply()
        cachedCredentials = null
    }

    override fun getThemeMode(): String = getCredentials().themeMode

    @Synchronized
    override fun setThemeMode(mode: String) {
        val clean = mode.trim().lowercase().ifEmpty { DEFAULT_THEME_MODE }
        prefs.edit().putString(KEY_THEME_MODE, clean).apply()
        cachedCredentials = null
    }

    override fun getHomeLayout(): String = getCredentials().homeLayout

    @Synchronized
    override fun setHomeLayout(layout: String) {
        val clean = layout.trim().lowercase().ifEmpty { DEFAULT_HOME_LAYOUT }
        prefs.edit().putString(KEY_HOME_LAYOUT, clean).apply()
        cachedCredentials = null
    }

    override fun getAmbientScreensaverEnabled(): Boolean = getCredentials().ambientScreensaverEnabled

    @Synchronized
    override fun setAmbientScreensaverEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AMBIENT_SCREENSAVER, enabled).apply()
        cachedCredentials = null
    }

    override fun getSmartLightsWebhookUrl(): String = getCredentials().smartLightsWebhookUrl

    @Synchronized
    override fun setSmartLightsWebhookUrl(url: String) {
        secretUrls.write(KEY_SMART_LIGHTS_WEBHOOK, SmartHomeWebhook.normalizeUrl(url))
        cachedCredentials = null
        bumpConfigRevision()
    }

    override fun getWatchPartyRelayUrl(): String = getCredentials().watchPartyRelayUrl

    @Synchronized
    override fun setWatchPartyRelayUrl(url: String) {
        secretUrls.write(KEY_WATCH_PARTY_RELAY, url.trim().trimEnd('/'))
        cachedCredentials = null
        bumpConfigRevision()
    }

    override fun getHomeCacheServerUrl(): String = getCredentials().homeCacheServerUrl

    @Synchronized
    override fun setHomeCacheServerUrl(url: String) {
        secretUrls.write(KEY_HOME_CACHE_SERVER_URL, HomeCacheClient.normalizeServerUrl(url))
        cachedCredentials = null
        bumpConfigRevision()
    }

    override fun getConfigRevision(): Long = prefs.getLong(KEY_CONFIG_REVISION, 0L)

    @Synchronized
    override fun bumpConfigRevision() {
        prefs.edit().putLong(KEY_CONFIG_REVISION, getConfigRevision() + 1L).apply()
    }

    override fun getHdrMode(): String = getCredentials().hdrMode

    @Synchronized
    override fun setHdrMode(mode: String) {
        val resolved = HdrMode.fromKey(mode)
        prefs.edit()
            .putString(KEY_HDR_MODE, resolved.key)
            .putBoolean(KEY_TV_SUPPORTS_DV, resolved == HdrMode.DOLBY_VISION)
            .apply()
        cachedCredentials = null
    }

    override fun getCinemaClarity(): String = getCredentials().cinemaClarity

    @Synchronized
    override fun setCinemaClarity(clarity: String) {
        val resolved = CinemaClarity.fromKey(clarity)
        prefs.edit().putString(KEY_CINEMA_CLARITY, resolved.key).apply()
        cachedCredentials = null
    }

    override fun getAutoDayNightTheme(): Boolean = getCredentials().autoDayNightTheme

    @Synchronized
    override fun setAutoDayNightTheme(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_DAY_NIGHT_THEME, enabled).apply()
        cachedCredentials = null
    }

    override fun getBackupRdApiKey(): String? =
        getEncrypted(KEY_RD_BACKUP_API_KEY)?.takeIf { it.isNotBlank() }

    @Synchronized
    override fun setBackupRdApiKey(key: String?) {
        putEncrypted(KEY_RD_BACKUP_API_KEY, key?.trim()?.takeIf { it.isNotEmpty() })
        cachedCredentials = null
    }

    @Synchronized
    override fun saveTorBoxApiKey(key: String) {
        putEncrypted(KEY_TORBOX_API_KEY, key.trim().takeIf { it.isNotEmpty() })
        cachedCredentials = null
    }

    @Synchronized
    override fun saveAllDebridApiKey(key: String) {
        putEncrypted(KEY_ALLDEBRID_API_KEY, key.trim().takeIf { it.isNotEmpty() })
        cachedCredentials = null
    }

    @Synchronized
    override fun savePremiumizeApiKey(key: String) {
        putEncrypted(KEY_PREMIUMIZE_API_KEY, key.trim().takeIf { it.isNotEmpty() })
        cachedCredentials = null
    }

    override fun getProfileRdApiKey(profileId: String): String? =
        getEncrypted(profileRdKey(profileId))?.takeIf { it.isNotBlank() }

    @Synchronized
    override fun setProfileRdApiKey(profileId: String, key: String?) {
        putEncrypted(profileRdKey(profileId), key?.trim()?.takeIf { it.isNotEmpty() })
        cachedCredentials = null
    }

    override fun getProfilePinHash(profileId: String): String? =
        getEncrypted(profilePinKey(profileId))?.takeIf { it.isNotBlank() }

    override fun readProfilePin(profileId: String): StoredPin =
        profilePinKey(profileId).let { key -> readStoredPin(prefs.contains(key)) { getEncrypted(key) } }

    @Synchronized
    override fun setProfilePinHash(profileId: String, hash: String?) {
        putEncrypted(profilePinKey(profileId), hash?.trim()?.takeIf { it.isNotEmpty() })
    }

    override fun getPinUnlock(): String? = getEncrypted("profile_pin_unlock")
    override fun setPinUnlock(value: String?) { commitEncrypted("profile_pin_unlock", value) } // durable: an ended window stays ended
    override fun getPinGraceWindow(): String? = getEncrypted("profile_pin_grace_window")
    override fun setPinGraceWindow(key: String) { commitEncrypted("profile_pin_grace_window", key) }

    override fun getActiveProfileId(): String =
        prefs.getString(KEY_ACTIVE_PROFILE_ID, CredentialStore.DEFAULT_PROFILE_ID)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: CredentialStore.DEFAULT_PROFILE_ID

    @Synchronized
    override fun setActiveProfileId(profileId: String) {
        val clean = profileId.trim().ifEmpty { CredentialStore.DEFAULT_PROFILE_ID }
        prefs.edit().putString(KEY_ACTIVE_PROFILE_ID, clean).apply()
        cachedCredentials = null
    }

    private fun profileRdKey(profileId: String): String =
        "${KEY_PROFILE_RD_PREFIX}${sanitizeProfileKey(profileId)}"

    private fun profilePinKey(profileId: String): String =
        "${KEY_PROFILE_PIN_PREFIX}${sanitizeProfileKey(profileId)}"

    /**
     * Updates only non-blank fields submitted from the LAN configuration page.
     */
    @Synchronized
    override fun updateFromLanConfig(
        openAiKey: String?,
        tmdbKey: String?,
        subdlKey: String?,
        openSubtitlesKey: String?,
        scraperUrls: List<String>?,
        watchRegion: String?
    ) {
        if (!openAiKey.isNullOrBlank()) setOpenAiApiKey(openAiKey)
        if (!tmdbKey.isNullOrBlank()) setTmdbApiKey(tmdbKey)
        if (!subdlKey.isNullOrBlank()) setSubdlApiKey(subdlKey)
        if (!openSubtitlesKey.isNullOrBlank()) setOpenSubtitlesApiKey(openSubtitlesKey)
        if (scraperUrls != null) setScraperBaseUrls(scraperUrls)
        if (!watchRegion.isNullOrBlank()) setWatchRegion(watchRegion)
    }

    @Synchronized
    override fun updateExtendedLanConfig(
        traktClientId: String?,
        traktClientSecret: String?,
        preferredSubtitleLang: String?,
        tvSupportsDolbyVision: Boolean?
    ) {
        if (!traktClientId.isNullOrBlank()) {
            putEncrypted(KEY_TRAKT_CLIENT_ID, traktClientId.trim())
            cachedCredentials = null
        }
        if (!traktClientSecret.isNullOrBlank()) {
            putEncrypted(KEY_TRAKT_CLIENT_SECRET, traktClientSecret.trim())
            cachedCredentials = null
        }
        if (!preferredSubtitleLang.isNullOrBlank()) {
            setPreferredSubtitleLang(preferredSubtitleLang)
        }
        if (tvSupportsDolbyVision != null) {
            setTvSupportsDolbyVision(tvSupportsDolbyVision)
        }
    }

    private fun putEncrypted(key: String, value: String?) = editEncrypted(key, value).apply()

    /** Synchronous write (plaintext migration, setup session): false means it did not reach disk. */
    private fun commitEncrypted(key: String, value: String?): Boolean = editEncrypted(key, value).commit()

    private fun editEncrypted(key: String, value: String?, editor: SharedPreferences.Editor = prefs.edit()): SharedPreferences.Editor {
        if (value.isNullOrBlank()) return editor.remove(key)
        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(value.toByteArray(StandardCharsets.UTF_8))
        val payload = ByteArray(1 + iv.size + ciphertext.size)
        payload[0] = iv.size.toByte()
        System.arraycopy(iv, 0, payload, 1, iv.size)
        System.arraycopy(ciphertext, 0, payload, 1 + iv.size, ciphertext.size)
        val encoded = Base64.encodeToString(payload, Base64.NO_WRAP)
        return editor.putString(key, encoded)
    }

    private fun getEncrypted(key: String): String? {
        val encoded = prefs.getString(key, null) ?: return null
        return try {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            if (payload.size < 2) return null
            val ivLen = payload[0].toInt() and 0xFF
            if (ivLen == 0 || payload.size <= 1 + ivLen) return null
            val iv = payload.copyOfRange(1, 1 + ivLen)
            val ciphertext = payload.copyOfRange(1 + ivLen, payload.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
    }

    @Synchronized
    private fun getOrCreateSecretKey(): SecretKey {
        cachedSecretKey?.let { return it }
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) {
            cachedSecretKey = existing
            return existing
        }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey().also { cachedSecretKey = it }
    }

    companion object {
        internal fun sanitizeProfileKey(profileId: String): String =
            profileId.trim().ifEmpty { CredentialStore.DEFAULT_PROFILE_ID }
                .replace(Regex("[^A-Za-z0-9_-]"), "_")

        internal const val ANDROID_KEYSTORE = "AndroidKeyStore"
        internal const val KEY_ALIAS = "glassplayer_hub_aes_gcm_v1"
        internal const val TRANSFORMATION = "AES/GCM/NoPadding"
        internal const val GCM_TAG_BITS = 128
        internal const val PREFS_NAME = "glassplayer_hub_secure_prefs"
        private const val DEFAULT_THEME_MODE = "oled"
        private const val DEFAULT_HOME_LAYOUT = "spatial_stage"
        private const val DEFAULT_HDR_MODE = "auto"
        private const val DEFAULT_CINEMA_CLARITY = "subtle"
        private const val MAX_TOKEN_TTL_SEC = 365L * 24L * 3600L

        private const val KEY_RD_ACCESS_TOKEN = "rd_access_token"
        private const val KEY_RD_REFRESH_TOKEN = "rd_refresh_token"
        private const val KEY_RD_CLIENT_ID = "rd_client_id"
        private const val KEY_RD_CLIENT_SECRET = "rd_client_secret"
        private const val KEY_RD_EXPIRES_AT = "rd_expires_at"

        private const val KEY_TRAKT_ACCESS_TOKEN = "trakt_access_token"
        private const val KEY_TRAKT_REFRESH_TOKEN = "trakt_refresh_token"
        private const val KEY_TRAKT_CLIENT_ID = "trakt_client_id"
        private const val KEY_TRAKT_CLIENT_SECRET = "trakt_client_secret"
        private const val KEY_TRAKT_EXPIRES_AT = "trakt_expires_at"

        private const val KEY_OPENAI_API_KEY = "openai_api_key"
        private const val KEY_TMDB_API_KEY = "tmdb_api_key"
        private const val KEY_SUBDL_API_KEY = "subdl_api_key"
        private const val KEY_OPENSUBTITLES_API_KEY = "opensubtitles_api_key"
        private const val KEY_SCRAPER_URLS = "scraper_urls"
        private const val KEY_WATCH_REGION = "watch_region"
        private const val KEY_PREFERRED_SUB_LANG = "preferred_subtitle_lang"
        private const val KEY_PREFERRED_AUDIO_LANG = "preferred_audio_lang"
        private const val KEY_TV_SUPPORTS_DV = "tv_supports_dolby_vision"
        private const val KEY_HIDE_CAM_STREAMS = "hide_cam_streams"
        private const val KEY_ALWAYS_CHOOSE_SOURCE = "always_choose_source"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_HOME_LAYOUT = "home_layout"
        private const val KEY_MIGRATED_SPATIAL_V75 = "migrated_spatial_stage_v75"
        private const val KEY_AMBIENT_SCREENSAVER = "ambient_screensaver_enabled"
        private const val KEY_SMART_LIGHTS_WEBHOOK = "smart_lights_webhook_url"
        private const val KEY_WATCH_PARTY_RELAY = "watch_party_relay_url"
        private const val KEY_CONFIG_REVISION = "lan_config_revision"
        private const val KEY_HOME_CACHE_SERVER_URL = "home_cache_server_url"
        private const val KEY_HDR_MODE = "hdr_mode"
        private const val KEY_CINEMA_CLARITY = "cinema_clarity"
        private const val KEY_AUTO_DAY_NIGHT_THEME = "auto_day_night_theme"
        private const val KEY_RD_BACKUP_API_KEY = "rd_backup_api_key"
        private const val KEY_TORBOX_API_KEY = "torbox_api_key"
        private const val KEY_ALLDEBRID_API_KEY = "alldebrid_api_key"
        private const val KEY_PREMIUMIZE_API_KEY = "premiumize_api_key"
        internal const val KEY_ACTIVE_PROFILE_ID = "active_profile_id"
        internal const val KEY_PROFILE_RD_PREFIX = "profile_rd_key_"
        internal const val KEY_PROFILE_PIN_PREFIX = "profile_pin_hash_"
    }
}
