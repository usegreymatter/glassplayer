package com.glassplayer.tv.hub.data

/**
 * Status banners and the one-tap build form for the companion setup page. Split out of
 * LanConfigHtmlPages.kt to keep that file within its size baseline. None of these ever render
 * an addon URL.
 */

/** Banner shown after /save. */
internal fun savedBannerHtml(
    saved: Boolean,
    creds: HubCredentials,
    invalidAddonCount: Int,
    invalidSkipListUrl: Boolean,
    showBuildButton: Boolean,
    linkSpent: Boolean = false
): String {
    // Spending the link is a separate fact from "saved": /build-sources spends it without a save banner.
    val spent = if (linkSpent) {
        """<div class="banner warn">This link is now used. To change anything else, scan the new code on your TV.</div>"""
    } else ""
    if (!saved) return spent
    val banner = when {
        invalidSkipListUrl ->
            """<div class="banner err">Saved to GlassPlayer TV — Family Skip-List URL was rejected. Use a public https:// .edl or .json URL (or leave blank to clear).</div>"""
        invalidAddonCount > 0 -> {
            val plural = if (invalidAddonCount == 1) "URL was" else "URLs were"
            """<div class="banner err">Saved to GlassPlayer TV — $invalidAddonCount invalid addon $plural skipped. Use a valid URL (e.g. https://addon.example.com).</div>"""
        }
        !creds.hasAnyDebridAuth ->
            """<div class="banner warn">Saved to GlassPlayer TV — Still needed: paste a Debrid API key (Real-Debrid, TorBox, AllDebrid, or Premiumize) to start watching.</div>"""
        creds.scraperBaseUrls.isEmpty() && showBuildButton ->
            """<div class="banner warn">Saved to GlassPlayer TV — Last step: tap Build my film source.</div>"""
        creds.scraperBaseUrls.isEmpty() ->
            """<div class="banner warn">Saved to GlassPlayer TV — Still needed: add an Addon Link so GlassPlayer can find playable streams.</div>"""
        else ->
            """<div class="banner">Saved to GlassPlayer TV. Ready to watch — you can return to your TV now.</div>"""
    }
    return if (linkSpent) "$banner\n$spent" else banner
}

/** Build-outcome banner + "film sources ready" chip + the one-tap build button, in page order. */
internal fun sourceBuildSectionHtml(
    outcome: AutoSourceOutcome?,
    showBuildButton: Boolean,
    filmSourcesReady: Boolean
): String {
    // Root cause (r6): the outcome banner and the "ready" chip were two independent emitters of the same
    // message, so a successful build rendered it twice. The chip is now suppressed when the banner shows it.
    val readyHtml = """<div class="banner">Film sources: ready ✓ (from your Real-Debrid)</div>"""
    val buildBanner = when (outcome) {
        null -> ""
        AutoSourceOutcome.CREATED, AutoSourceOutcome.REPLACED, AutoSourceOutcome.UNCHANGED -> readyHtml
        AutoSourceOutcome.USER_LINKS_PRESENT ->
            """<div class="banner">You already have your own addon link, so it was left as is.</div>"""
        AutoSourceOutcome.NO_RD_KEY ->
            """<div class="banner warn">Save your Real-Debrid API key first, then tap Build my film source.</div>"""
        AutoSourceOutcome.NO_CONFIG ->
            """<div class="banner warn">Automatic film source setup is not available right now. Paste an addon link below instead.</div>"""
    }
    val chip = if (filmSourcesReady && !buildBanner.contains(readyHtml)) readyHtml else ""
    val form = if (showBuildButton) {
        """<form method="POST" action="/build-sources" style="margin-bottom:14px;"><button type="submit" style="margin-top:0;">Build my film source</button><div class="field-hint">One tap. Uses your saved Real-Debrid key. Nothing to paste.</div></form>"""
    } else ""
    return "$buildBanner\n$chip\n$form"
}
