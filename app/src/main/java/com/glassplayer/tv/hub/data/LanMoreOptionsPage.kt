package com.glassplayer.tv.hub.data

import com.glassplayer.tv.hub.data.LanConfigHtmlPages.escapeHtml
import com.glassplayer.tv.hub.data.LanConfigHtmlPages.statusLabel

/** GET /more: every setting the phone can change, posted to /save. */
internal object LanMoreOptionsPage {

    fun render(
        creds: HubCredentials,
        currentSkipListUrl: String,
        saved: Boolean = false,
        invalidAddonCount: Int = 0,
        invalidSkipListUrl: Boolean = false,
        /** Config revision embedded in the form; /save rejects any other value (stale form). */
        revision: Long = 0L,
        /** True when a verified source config is cached and a one-tap build would work. */
        canBuildFilmSource: Boolean = false,
        /** Set only on the response to the one-tap build; drives a short status banner. */
        buildOutcome: AutoSourceOutcome? = null,
        linkSpent: Boolean = false
    ): String {
        val showBuildButton = canBuildFilmSource && creds.scraperBaseUrls.isEmpty()
        val sourceSection = sourceBuildSectionHtml(
            buildOutcome, showBuildButton, creds.autoFilmSources && creds.scraperBaseUrls.isNotEmpty()
        )
        // Credential-bearing URLs are WRITE-ONLY: stored entries are listed as (ID, safe label)
        // rows; the stored value itself never reaches the page and is never accepted back.
        val scraperRows = creds.scraperBaseUrls.withIndex().joinToString("\n") { (i, url) ->
            """<div class="entry"><div class="check-row"><input type="checkbox" id="scraper_keep_$i" name="scraper_keep" value="$i" checked>""" +
                """<label for="scraper_keep_$i">${if (creds.autoFilmSources) "Film source ${i + 1} (auto)" else escapeHtml(LanConfigServer.safeUrlLabel(url))} <span class="status">keep</span></label></div>""" +
                """<input type="text" name="scraper_replace_$i" placeholder="Replace this link (paste a new one)" autocomplete="off"></div>"""
        }
        val homeCacheRow = singleUrlRowHtml("home_cache_url", creds.homeCacheServerUrl, "http://192.168.4.50:8780")
        val smartLightsRow = singleUrlRowHtml("smart_lights_webhook", creds.smartLightsWebhookUrl, "http://homeassistant.local:8123/api/webhook/movie_night")
        val watchPartyRelayRow = singleUrlRowHtml("watch_party_relay", creds.watchPartyRelayUrl, "https://ntfy.sh")
        val familySkipListRow = singleUrlRowHtml(
            "family_skip_list_url", currentSkipListUrl, "https://example.com/movie.edl or .json", inputType = "url"
        )
        val familySkipListStatus = if (currentSkipListUrl.isNotBlank()) "Connected" else "Not set"
        val banner = savedBannerHtml(saved, creds, invalidAddonCount, invalidSkipListUrl, showBuildButton, linkSpent)
        val subOptions = LanConfigHtmlPages.subtitleLangOptionsHtml(creds.preferredSubtitleLang)

        return """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1">
              <title>More options</title>
              <style>
                ${LanConnectPages.PAGE_CSS}
                ${LanConnectPages.NAV_BANNER_CSS}
                .banner.warn { background: rgba(245,158,11,0.18); border-color: rgba(245,158,11,0.50); color: #fde68a; }
                .status { font-size: 11px; color: #7dd3fc; float: right; }
                textarea { min-height: 76px; resize: vertical; }
                .check-row {
                  display: flex; align-items: center; gap: 10px; margin-top: 12px; margin-bottom: 8px;
                  padding: 8px 12px; border-radius: 10px; background: rgba(0,0,0,0.28);
                  border: 1px solid rgba(255,255,255,0.12);
                }
                .check-row input[type="checkbox"] { width: 24px; height: 24px; min-height: 24px; margin: 0; flex-shrink: 0; }
                .check-row label { margin: 0; min-width: 0; color: #e2e8f0; cursor: pointer; }
                .hint, .field-hint { font-size: 12px; color: #8b95a5; margin-top: 6px; line-height: 1.4; }
                .panel-buttons { display: flex; flex-wrap: wrap; gap: 8px; }
                .panel-buttons > * {
                  flex: 1; min-width: 0; margin-top: 8px; min-height: 44px; padding: 12px; border-radius: 12px;
                  background: #1f2937; color: #fff; text-align: center; text-decoration: none; font-size: 14px; font-weight: 600;
                }
                .save-bar { position: sticky; bottom: 0; padding-block: 10px; background: #14161b; }
                .save-bar button { margin-top: 0; }
              </style>
            </head>
            <body>
              <div class="card">
                ${LanConfigHtmlPages.renderNav("/")}
                <h1>More options</h1>
                <p class="sub">Leave a box empty to keep what is saved.</p>
                $banner
                $sourceSection
                <form method="POST" action="/save">
                  <input type="hidden" name="revision" value="$revision">
                  <input type="hidden" name="scraper_list_present" value="1">

                  <h2>Accounts</h2>
                  <label>Real-Debrid key <span class="status">${statusLabel(creds.rdAccessToken)}</span></label>
                  <input type="password" name="rd_api_key" placeholder="Paste key from real-debrid.com/apitoken" autocomplete="off">
                  <div class="field-hint">Watch in 4K. All profiles on your home Wi-Fi can share one key. Just do not play from two different networks at once.</div>

                  <label>TorBox key (optional) <span class="status">${statusLabel(creds.torBoxApiKey)}</span></label>
                  <input type="password" name="torbox_api_key" placeholder="Optional — torbox.app/settings" autocomplete="off">
                  <label>AllDebrid key (optional) <span class="status">${statusLabel(creds.allDebridApiKey)}</span></label>
                  <input type="password" name="alldebrid_api_key" placeholder="Optional — alldebrid.com/apikeys" autocomplete="off">
                  <label>Premiumize key (optional) <span class="status">${statusLabel(creds.premiumizeApiKey)}</span></label>
                  <input type="password" name="premiumize_api_key" placeholder="Optional — premiumize.me/account" autocomplete="off">

                  ${if (showBuildButton) "<details><summary>Use my own film source instead</summary>" else ""}
                  <label>Film source links (optional) <span class="status">${if (creds.scraperBaseUrls.isEmpty()) "None" else "${creds.scraperBaseUrls.size} Active ✓"}</span></label>
                  $scraperRows
                  <label>Add film source links</label>
                  <textarea name="scraper_urls" rows="3" placeholder="https://films-1.example.com&#10;https://films-2.example.com"></textarea>
                  <div class="field-hint">Saved links stay hidden to keep them private. Untick one to remove it, or paste a new one to replace it. To add more, paste 2–3 Stremio links, one per line. If one is slow, GlassPlayer uses another.</div>
                  ${if (showBuildButton) "</details>" else ""}

                  <label>TMDB key or token <span class="status">${statusLabel(creds.tmdbApiKey)}</span></label>
                  <input type="password" name="tmdb_key" placeholder="Optional — free at themoviedb.org" autocomplete="off">
                  <div class="field-hint">Posters and search already work. Add this for Netflix and Apple TV+ rows, trailers and film collections.</div>
                  <label>OpenAI key <span class="status">${statusLabel(creds.openAiApiKey)}</span></label>
                  <input type="password" name="openai_key" placeholder="Optional — sk-..." autocomplete="off">
                  <div class="field-hint">Adds voice, answers with no spoilers, subtitle translation and chapters.</div>
                  <label>Trakt ID <span class="status">${statusLabel(creds.traktClientId)}</span></label>
                  <input type="password" name="trakt_client_id" placeholder="Optional — syncs your watch history" autocomplete="off">
                  <label>Trakt secret <span class="status">${statusLabel(creds.traktClientSecret)}</span></label>
                  <input type="password" name="trakt_client_secret" placeholder="Optional — your Trakt secret" autocomplete="off">

                  <h2>Subtitles</h2>
                  <label>Subtitle language</label>
                  <select name="preferred_sub_lang">
                    $subOptions
                  </select>
                  <label>SubDL key <span class="status">${statusLabel(creds.subdlApiKey)}</span></label>
                  <input type="password" name="subdl_key" placeholder="Optional — free at subdl.com" autocomplete="off">
                  <div class="field-hint">Gets missing subtitles in your language.</div>
                  <label>OpenSubtitles key <span class="status">${statusLabel(creds.openSubtitlesApiKey)}</span></label>
                  <input type="password" name="opensubtitles_key" placeholder="Optional backup subtitle key" autocomplete="off">
                  <label>Family skip-list link (.edl or .json) <span class="status">$familySkipListStatus</span></label>
                  $familySkipListRow
                  <div class="field-hint">Public https:// links only. Used when your TV skips explicit scenes.</div>

                  <h2>Backup and activity log</h2>
                  ${LanBackupPanels.PANELS}
                  <details>
                    <summary>Advanced</summary>
                    <label>Smart lights link (Home Assistant / Hue / Govee)</label>
                    $smartLightsRow
                    <label>Watch Party server link (default https://ntfy.sh)</label>
                    $watchPartyRelayRow
                    <label>Home server link (optional)</label>
                    $homeCacheRow
                  </details>
                  <p class="hint">Your keys are locked and kept on your TV.</p>
                  <div class="save-bar"><button type="submit">Save to TV</button></div>
                </form>
                ${LanBackupPanels.SCRIPT}
              </div>
              ${LanConfigHtmlPages.TOKEN_STRIP_SCRIPT}
            </body>
            </html>
        """.trimIndent()
    }

    /**
     * One write-only single-valued URL setting: when set, shows only its safe label plus a
     * "remove" checkbox; the (blank) input replaces it. Blank input = keep the stored value.
     */
    private fun singleUrlRowHtml(field: String, stored: String, placeholder: String, inputType: String = "text"): String {
        val current = if (stored.isBlank()) {
            ""
        } else {
            """<div class="field-hint">Saved: ${escapeHtml(LanConfigServer.safeUrlLabel(stored))} (hidden to keep it private)</div>""" +
                """<div class="check-row"><input type="checkbox" id="${field}_clear" name="${field}_clear" value="1"><label for="${field}_clear">Remove the saved link</label></div>"""
        }
        val hint = if (stored.isBlank()) placeholder else "Paste a new link to replace it"
        return current + """<input type="$inputType" name="$field" value="" placeholder="${escapeHtml(hint)}" autocomplete="off">"""
    }
}
