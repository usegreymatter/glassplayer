package com.glassplayer.tv.hub.data

/**
 * Minimal credential store contract for [RealDebridClient] and [LanConfigServer].
 */
interface CredentialStore : ProfilePinRecords {
    /** PIN grace window persistence: the last unlock (boot count, time, profile id; never the PIN) and the chosen length. */
    fun getPinUnlock(): String? = null
    fun setPinUnlock(value: String?) {}
    fun getPinGraceWindow(): String? = null
    fun setPinGraceWindow(key: String) {}

    fun getCredentials(): HubCredentials
    fun saveRdClientCreds(clientId: String, clientSecret: String)
    fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long)
    fun setRdApiKey(apiKey: String) {}

    /** A whole device sign-in. A persistent store writes it in one step, so it is never half saved. */
    fun saveRdLogin(clientId: String, clientSecret: String, token: RdTokenResponse) {
        saveRdClientCreds(clientId, clientSecret)
        saveRdTokens(token.accessToken, token.refreshToken, token.expiresInSec)
    }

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
