package com.glassplayer.tv.hub.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * The backup (`/api/export-setup`) and sync (`/api/sync`) JSON of [LanConfigServer], kept in a separate
 * file so LanConfigServer.kt stays within its size baseline. API keys and credential-bearing URLs are
 * included only when [keysApproved], which only a POST with an on-TV approved code can set.
 */
internal fun LanConfigServer.exportSetupJson(keysApproved: Boolean, keyExportStatus: String?): JSONObject {
    val creds = keyStore.getCredentials()
    val scraperArray = JSONArray()
    // URLs can embed credentials (addon tokens, webhook secrets): without approval
    // they are omitted entirely (field absent, never ""), same as the API keys,
    // so importing the backup elsewhere cannot be mistaken for "clear this value".
    var omittedUrlFields = 0
    creds.scraperBaseUrls.forEach {
        val u = LanConfigServer.disclosableUrlOrNull(it, keysApproved)
        if (u == null) omittedUrlFields++ else scraperArray.put(u)
    }
    val backupJson = JSONObject()
        .put("schema", "glassplayer-setup-v1")
        .put("keysIncluded", keysApproved)
        .put("scraperUrls", scraperArray)
        .put("watchRegion", creds.watchRegion)
        .put("preferredSubtitleLang", creds.preferredSubtitleLang)
        .put("preferredAudioLang", creds.preferredAudioLang)
        .put("tvSupportsDolbyVision", creds.tvSupportsDolbyVision)
    listOf(
        "homeCacheUrl" to creds.homeCacheServerUrl,
        "smartLightsWebhook" to creds.smartLightsWebhookUrl,
        "watchPartyRelay" to creds.watchPartyRelayUrl
    ).forEach { (field, value) ->
        val u = LanConfigServer.disclosableUrlOrNull(value, keysApproved)
        if (u != null) backupJson.put(field, u) else omittedUrlFields++
    }
    if (omittedUrlFields > 0) backupJson.put("credentialUrlsOmitted", omittedUrlFields)
    keyExportStatus?.let { backupJson.put("keyExport", it) }
    if (keysApproved) {
        listOf(
            "rdApiKey" to creds.rdAccessToken,
            "torBoxApiKey" to creds.torBoxApiKey,
            "allDebridApiKey" to creds.allDebridApiKey,
            "premiumizeApiKey" to creds.premiumizeApiKey,
            "tmdbKey" to creds.tmdbApiKey,
            "openAiKey" to creds.openAiApiKey,
            "subdlKey" to creds.subdlApiKey,
            "openSubtitlesKey" to creds.openSubtitlesApiKey
        ).forEach { (field, value) -> value?.takeIf { it.isNotBlank() }?.let { backupJson.put(field, it) } }
    }
    return backupJson
}

/** Same disclosure policy as the backup: no approval, no credential-bearing URLs. */
internal fun LanConfigServer.syncJson(keysApproved: Boolean): JSONObject {
    val creds = keyStore.getCredentials()
    val scraperArray = JSONArray()
    creds.scraperBaseUrls.forEach { u ->
        LanConfigServer.disclosableUrlOrNull(u, keysApproved)?.let { scraperArray.put(it) }
    }
    val json = JSONObject().put("scraperUrls", scraperArray)
    LanConfigServer.disclosableUrlOrNull(creds.homeCacheServerUrl, keysApproved)?.let { json.put("homeCacheUrl", it) }
    return json
}
