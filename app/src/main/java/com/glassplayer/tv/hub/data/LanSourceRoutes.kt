package com.glassplayer.tv.hub.data

/**
 * Form rendering and the one-tap "build my film source" route for [LanConfigServer], kept in a
 * separate file so LanConfigServer.kt stays within its size baseline. Nothing here renders, logs
 * or returns an addon URL, and user-supplied links are never touched.
 */

/** Offer the one-tap button only when a cached config exists, an RD API key is stored and no user link is. */
internal fun LanConfigServer.canBuildFilmSource(creds: HubCredentials): Boolean =
    sourceConfigProvider?.invoke() != null &&
        AutoSourceLinks.apiKeyOrNull(creds) != null &&
        (creds.scraperBaseUrls.isEmpty() || creds.autoFilmSources)

internal fun LanConfigServer.formHtml(
    s: LanConfigServer.FormSnapshot,
    saved: Boolean = false,
    invalidAddonCount: Int = 0,
    invalidSkipListUrl: Boolean = false,
    buildOutcome: AutoSourceOutcome? = null,
    /** The submit that produced this page used up the setup link; nothing more can be posted from it. */
    linkSpent: Boolean = false
): String = LanMoreOptionsPage.render(
    creds = s.creds,
    currentSkipListUrl = s.skipListUrl,
    saved = saved,
    invalidAddonCount = invalidAddonCount,
    invalidSkipListUrl = invalidSkipListUrl,
    revision = s.revision,
    canBuildFilmSource = !linkSpent && canBuildFilmSource(s.creds),
    buildOutcome = buildOutcome,
    linkSpent = linkSpent
)

/**
 * POST /build-sources: builds from the cached, verified config under the settings lock, returns the page.
 * A setup submit like /save: the link is re-checked inside the lock (null = already spent, nothing written)
 * and a build that changed something spends it.
 */
internal fun LanConfigServer.buildSourcesHtml(presented: String?): String? {
    var snap: LanConfigServer.FormSnapshot? = null
    var linkSpent = false
    val outcome = synchronized(saveLock) {
        if (!linkStillValid(presented)) return null
        var built: AutoSourceOutcome? = null
        commitSetupWrite {
            val o = AutoSourceLinks.ensure(keyStore, sourceConfigProvider?.invoke()) // bumps the revision itself
            if (AutoSourceLinks.changed(o)) linkSpent = spendSetupLink()
            snap = snapshotForForm()
            built = o
        }?.let { return it.page() }
        built!!
    }
    if (AutoSourceLinks.changed(outcome)) runCatching { onConfigSaved?.invoke(snap!!.creds) }
    return formHtml(snap!!, buildOutcome = outcome, linkSpent = linkSpent)
}
