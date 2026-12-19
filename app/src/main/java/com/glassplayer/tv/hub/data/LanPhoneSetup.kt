package com.glassplayer.tv.hub.data

import com.glassplayer.tv.hub.ui.FirstRunFlow
import org.json.JSONObject

/**
 * The phone's one-field setup (POST /connect) and the backup restore it shares with
 * /api/import-setup. Nothing here logs, renders or returns the pasted value.
 *
 * There is no separate short "setup code" format in this codebase: the setup code a user can paste
 * is the text of a `glassplayer-setup-v1` backup.
 */
internal sealed class PhoneInput {
    class Backup(val json: JSONObject) : PhoneInput()
    class Addon(val url: String) : PhoneInput()
    class RdKey(val key: String) : PhoneInput()
    class Invalid(val message: String) : PhoneInput()
}

private val HOST_LIKE = Regex("""[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+(:\d{1,5})?([/?#]\S*)?""")
private val RD_KEY = Regex("[A-Za-z0-9_-]{20,80}")

internal const val PHONE_EMPTY_MESSAGE = "Paste something first."
internal const val PHONE_UNKNOWN_MESSAGE =
    "That does not look right. Paste your Real-Debrid key, a film source link, or a setup backup."
internal const val PHONE_BAD_LINK_MESSAGE = "That link does not work. Copy the whole link and paste it again."
internal const val BAD_BACKUP_MESSAGE = "Invalid GlassPlayer backup file."

/** A `glassplayer-setup-v1` backup, or null for anything else. */
internal fun parseSetupBackup(text: String): JSONObject? =
    runCatching { JSONObject(text) }.getOrNull()?.takeIf { it.optString("schema") == "glassplayer-setup-v1" }

/** Decides what was pasted; every branch hands the value to the parser that already owns it. */
internal fun detectPhoneInput(raw: String): PhoneInput {
    val value = raw.trim()
    return when {
        value.isEmpty() -> PhoneInput.Invalid(PHONE_EMPTY_MESSAGE)
        value.startsWith("{") ->
            parseSetupBackup(value)?.let { PhoneInput.Backup(it) } ?: PhoneInput.Invalid(BAD_BACKUP_MESSAGE)
        "://" in value || HOST_LIKE.matches(value) ->
            LanConfigServer.normalizeAddonInputUrl(value)
                ?.takeUnless { LanConfigServer.looksLikePlaceholder(value) }
                ?.let { PhoneInput.Addon(it) }
                ?: PhoneInput.Invalid(PHONE_BAD_LINK_MESSAGE)
        RD_KEY.matches(value) -> PhoneInput.RdKey(value)
        else -> PhoneInput.Invalid(PHONE_UNKNOWN_MESSAGE)
    }
}

internal class PhoneReply(val status: Int, val statusText: String, val html: String)

private fun spentReply() = PhoneReply(403, "Forbidden", LanConnectPages.renderSpentHtml())

/** Applies one pasted value. A success uses up the setup link, exactly like /save. */
internal fun LanConfigServer.connectPhone(raw: String, presented: String?): PhoneReply {
    val input = detectPhoneInput(raw)
    val creds = when (input) {
        is PhoneInput.Invalid ->
            return PhoneReply(400, "Bad Request", LanConnectPages.renderConnectHtml(input.message))
        is PhoneInput.Backup -> restoreSetupBackup(input.json, presented)?.first
        is PhoneInput.Addon, is PhoneInput.RdKey -> synchronized(saveLock) {
            if (!linkStillValid(presented)) return@synchronized null
            if (input is PhoneInput.Addon) {
                val stored = keyStore.getCredentials().scraperBaseUrls
                val next = (stored + input.url).distinct()
                if (next != stored) keyStore.updateFromLanConfig(scraperUrls = next)
            } else if (input is PhoneInput.RdKey) {
                keyStore.setRdApiKey(input.key)
                AutoSourceLinks.ensure(keyStore, sourceConfigProvider?.invoke())
            }
            keyStore.bumpConfigRevision()
            spendSetupLink()
            keyStore.getCredentials()
        }
    } ?: return spentReply()

    if (input is PhoneInput.RdKey) runCatching { onRdKeySaved?.invoke() }
    onConfigSaved?.invoke(creds)
    // A backup without keys or links restores preferences only: the TV is not connected yet.
    return PhoneReply(200, "OK", LanConnectPages.renderConnectedHtml(FirstRunFlow.hasSource(creds)))
}

/**
 * Writes a parsed backup under the settings lock and uses up the setup link. Returns the stored
 * credentials and revision, or null (nothing written) when the link is already spent.
 */
internal fun LanConfigServer.restoreSetupBackup(json: JSONObject, presented: String?): Pair<HubCredentials, Long>? {
    // A backup without keys (keysIncluded != true) never carried secret-bearing
    // values: absent OR empty ("" / [] from older builds) must not wipe stored ones.
    val backupHasKeys = json.optBoolean("keysIncluded", false)
    // Same lock as /save: the stored-list merge and every write below are one critical section.
    return synchronized(saveLock) {
        if (!linkStillValid(presented)) return@synchronized null
        val storedForImport = keyStore.getCredentials()
        val importedScraper = if (json.has("scraperUrls")) {
            val arr = json.optJSONArray("scraperUrls")
            buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val u = StreamScraperClient.normalizeBaseUrl(arr.optString(i))
                        if (u.startsWith("http://") || u.startsWith("https://")) add(u)
                    }
                }
            }.distinct()
        } else null
        val scraperUrls = when {
            importedScraper == null -> null
            backupHasKeys -> importedScraper
            importedScraper.isEmpty() -> null
            // Key-less: take the plain URLs, keep stored credential-bearing addons.
            else -> (storedForImport.scraperBaseUrls.filter { LanConfigServer.isCredentialBearingUrl(it) } + importedScraper).distinct()
        }
        /** Value to write for a URL field, or null to leave the stored one untouched. */
        fun importedUrl(field: String): String? {
            if (!json.has(field) || json.isNull(field)) return null
            val v = json.optString(field).trim()
            return if (v.isEmpty() && !backupHasKeys) null else v
        }
        fun text(field: String): String? = json.optString(field).trim().takeIf { it.isNotEmpty() }

        text("rdApiKey")?.let { keyStore.setRdApiKey(it) }
        text("torBoxApiKey")?.let { keyStore.saveTorBoxApiKey(it) }
        text("allDebridApiKey")?.let { keyStore.saveAllDebridApiKey(it) }
        text("premiumizeApiKey")?.let { keyStore.savePremiumizeApiKey(it) }
        keyStore.updateFromLanConfig(
            openAiKey = text("openAiKey"),
            tmdbKey = text("tmdbKey"),
            subdlKey = text("subdlKey"),
            openSubtitlesKey = text("openSubtitlesKey"),
            scraperUrls = scraperUrls,
            watchRegion = text("watchRegion")
        )
        keyStore.updateExtendedLanConfig(
            preferredSubtitleLang = text("preferredSubtitleLang"),
            tvSupportsDolbyVision = if (json.has("tvSupportsDolbyVision")) json.optBoolean("tvSupportsDolbyVision") else null
        )
        text("preferredAudioLang")?.let { keyStore.setPreferredAudioLang(it) }
        importedUrl("homeCacheUrl")?.let { keyStore.setHomeCacheServerUrl(it) }
        importedUrl("smartLightsWebhook")?.let { keyStore.setSmartLightsWebhookUrl(it) }
        importedUrl("watchPartyRelay")?.let { keyStore.setWatchPartyRelayUrl(it) }
        // A restore always invalidates every open form, even if only key fields changed.
        keyStore.bumpConfigRevision()
        spendSetupLink()
        keyStore.getCredentials() to keyStore.getConfigRevision()
    }
}
