package com.glassplayer.tv.hub.data

/**
 * Companion web UI HTML/CSS/JS templates served by [LanConfigServer] on port 8765.
 * Kept separate from HTTP routing, session auth, CSRF, and SSRF security logic.
 */
internal object LanConfigHtmlPages {

    private const val TOKEN_STRIP_SCRIPT =
        "<script>(function(){try{var u=new URL(window.location.href);if(u.searchParams.has('token')){u.searchParams.delete('token');window.history.replaceState({},'',u.pathname+(u.search?u.search:'')+u.hash);}}catch(e){}})();</script>"

    fun renderScanQrRequiredHtml(): String = """
        <!doctype html>
        <html lang="en">
        <head>
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width,initial-scale=1">
          <title>GlassPlayer TV Setup</title>
          <style>
            :root { color-scheme: dark; }
            body {
              margin: 0; padding: 24px; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
              background: #0a0c10; color: #f2f5fa;
            }
            .card {
              max-width: 440px; margin: 48px auto 0; padding: 26px; border-radius: 18px;
              background: rgba(255,255,255,0.06); border: 1px solid rgba(255,255,255,0.12);
              text-align: center;
            }
            h1 { margin: 0 0 10px; font-size: 20px; font-weight: 600; }
            p { margin: 0; font-size: 14px; color: #9aa4b2; line-height: 1.5; }
          </style>
        </head>
        <body>
          <div class="card">
            <h1>GlassPlayer TV Setup</h1>
            <p>Scan the QR code on your TV to open GlassPlayer Setup.</p>
          </div>
        </body>
        </html>
    """.trimIndent()

    /**
     * `<option>` list for the subtitle-language select. Always offers "Off", and keeps a stored value that is
     * not in the supported list selectable, so saving unrelated settings never silently rewrites the preference.
     */
    internal fun subtitleLangOptionsHtml(currentSubLang: String): String {
        val current = currentSubLang.trim().lowercase()
        val supported = LanConfigServer.SUPPORTED_SUB_LANGS
        val entries = buildList {
            add(SUBTITLE_PREF_OFF to "Off (no subtitles)")
            addAll(supported)
            if (current.isNotEmpty() && current != SUBTITLE_PREF_OFF && supported.none { it.first == current }) {
                add(current to current.uppercase())
            }
        }
        return entries.joinToString("\n") { (code, label) ->
            val sel = if (code == current) " selected" else ""
            val text = if (code == SUBTITLE_PREF_OFF) escapeHtml(label) else "${escapeHtml(label)} (${escapeHtml(code)})"
            """<option value="${escapeHtml(code)}"$sel>$text</option>"""
        }
    }

    fun renderFormHtml(
        creds: HubCredentials,
        backupRdApiKey: String?,
        currentSkipListUrl: String,
        saved: Boolean,
        invalidAddonCount: Int = 0,
        invalidSkipListUrl: Boolean = false,
        /** Config revision embedded in the form; /save rejects any other value (stale form). */
        revision: Long = 0L
    ): String {
        // Credential-bearing URLs are WRITE-ONLY: stored entries are listed as (ID, safe label)
        // rows; the stored value itself never reaches the page and is never accepted back.
        val scraperRows = creds.scraperBaseUrls.withIndex().joinToString("\n") { (i, url) ->
            """<div class="entry"><div class="check-row"><input type="checkbox" id="scraper_keep_$i" name="scraper_keep" value="$i" checked>""" +
                """<label for="scraper_keep_$i">${escapeHtml(LanConfigServer.safeUrlLabel(url))} <span class="status">keep</span></label></div>""" +
                """<input type="text" name="scraper_replace_$i" placeholder="Replace this addon (paste a new URL)" autocomplete="off"></div>"""
        }
        val homeCacheRow = singleUrlRowHtml("home_cache_url", creds.homeCacheServerUrl, "http://192.168.4.50:8780")
        val smartLightsRow = singleUrlRowHtml("smart_lights_webhook", creds.smartLightsWebhookUrl, "http://homeassistant.local:8123/api/webhook/movie_night")
        val watchPartyRelayRow = singleUrlRowHtml("watch_party_relay", creds.watchPartyRelayUrl, "https://ntfy.sh")
        val familySkipListRow = singleUrlRowHtml(
            "family_skip_list_url", currentSkipListUrl, "https://example.com/movie.edl or .json", inputType = "url"
        )
        val familySkipListStatus = if (currentSkipListUrl.isNotBlank()) "Connected" else "Not set"
        val regionValue = escapeHtml(creds.watchRegion)
        val currentSubLang = creds.preferredSubtitleLang.lowercase()
        val dvChecked = if (creds.tvSupportsDolbyVision) " checked" else ""
        val banner = if (saved) {
            when {
                invalidSkipListUrl ->
                    """<div class="banner err">Saved to GlassPlayer TV — Family Skip-List URL was rejected. Use a public https:// .edl or .json URL (or leave blank to clear).</div>"""
                invalidAddonCount > 0 -> {
                    val plural = if (invalidAddonCount == 1) "URL was" else "URLs were"
                    """<div class="banner err">Saved to GlassPlayer TV — $invalidAddonCount invalid addon $plural skipped. Use a valid URL (e.g. https://addon.example.com).</div>"""
                }
                !creds.hasAnyDebridAuth && creds.scraperBaseUrls.isEmpty() ->
                    """<div class="banner warn">Saved to GlassPlayer TV — Still needed: paste a Debrid API key (Real-Debrid, TorBox, AllDebrid, or Premiumize) and an Addon Link to start watching.</div>"""
                !creds.hasAnyDebridAuth ->
                    """<div class="banner warn">Saved to GlassPlayer TV — Still needed: paste a Debrid API key (Real-Debrid, TorBox, AllDebrid, or Premiumize) to start watching.</div>"""
                creds.scraperBaseUrls.isEmpty() ->
                    """<div class="banner warn">Saved to GlassPlayer TV — Still needed: add an Addon Link so GlassPlayer can find playable streams.</div>"""
                else ->
                    """<div class="banner">Saved to GlassPlayer TV. Ready to watch — you can return to your TV now.</div>"""
            }
        } else ""
        val subOptions = subtitleLangOptionsHtml(currentSubLang)

        return """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1">
              <title>GlassPlayer TV Setup</title>
              <style>
                :root { color-scheme: dark; }
                body {
                  margin: 0; padding: 20px; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                  background: #0a0c10; color: #f2f5fa;
                }
                .card {
                  max-width: 520px; margin: 0 auto; padding: 24px; border-radius: 18px;
                  background: rgba(255,255,255,0.06); border: 1px solid rgba(255,255,255,0.12);
                }
                .nav { display: flex; gap: 8px; margin-bottom: 18px; }
                .nav a {
                  flex: 1; text-align: center; padding: 9px 12px; border-radius: 10px;
                  text-decoration: none; font-size: 13px; font-weight: 600;
                  color: #c7d0dd; background: rgba(255,255,255,0.05); border: 1px solid rgba(255,255,255,0.10);
                }
                .nav a.active { background: rgba(59,130,246,0.22); border-color: rgba(59,130,246,0.55); color: #fff; }
                h1 { margin: 0 0 6px; font-size: 22px; font-weight: 600; }
                p.sub { margin: 0 0 20px; font-size: 13px; color: #9aa4b2; }
                .banner {
                  background: rgba(52, 199, 89, 0.18); border: 1px solid rgba(52, 199, 89, 0.45);
                  color: #b7f5c6; padding: 12px 14px; border-radius: 12px; margin-bottom: 18px; font-size: 14px;
                }
                .banner.warn {
                  background: rgba(245, 158, 11, 0.18); border-color: rgba(245, 158, 11, 0.50); color: #fde68a;
                }
                .banner.err {
                  background: rgba(239, 68, 68, 0.18); border-color: rgba(239, 68, 68, 0.45); color: #fecaca;
                }
                label { display: block; font-size: 13px; color: #c7d0dd; margin: 14px 0 6px; }
                .status { font-size: 11px; color: #7dd3fc; float: right; }
                input, textarea, select {
                  width: 100%; box-sizing: border-box; padding: 12px; border-radius: 10px;
                  border: 1px solid rgba(255,255,255,0.16); background: rgba(0,0,0,0.35);
                  color: #fff; font-size: 14px;
                }
                .check-row {
                  display: flex; align-items: center; gap: 10px; margin-top: 16px;
                  padding: 12px; border-radius: 10px; background: rgba(0,0,0,0.28);
                  border: 1px solid rgba(255,255,255,0.12);
                }
                .check-row input[type="checkbox"] { width: 18px; height: 18px; margin: 0; }
                .check-row label { margin: 0; font-size: 13px; color: #e2e8f0; cursor: pointer; }
                textarea { min-height: 76px; resize: vertical; }
                button {
                  margin-top: 22px; width: 100%; padding: 14px; border: 0; border-radius: 12px;
                  background: #3b82f6; color: #fff; font-size: 15px; font-weight: 600; cursor: pointer;
                }
                .hint { font-size: 12px; color: #8b95a5; margin-top: 12px; }
                .field-hint { font-size: 11px; color: #8b95a5; margin-top: 5px; line-height: 1.4; }
                .rd-box {
                  padding: 14px; border-radius: 12px; margin-bottom: 14px;
                  background: rgba(59,130,246,0.10); border: 1px solid rgba(59,130,246,0.32);
                }
                .rd-box label { margin-top: 0; color: #e2e8f0; font-weight: 600; }
              </style>
            </head>
            <body>
              <div class="card">
                ${renderNav("/")}
                <h1>GlassPlayer TV Setup</h1>
                <p class="sub">Only 2 things are needed to start watching. Everything else is optional and tucked below. Blank fields keep saved values.</p>
                <div style="display:flex;gap:8px;flex-wrap:wrap;margin-bottom:14px;font-size:12px;">
                  <span style="padding:5px 10px;border-radius:999px;background:${if (creds.hasRdAuth) "rgba(52,199,89,0.18);color:#86efac" else "rgba(255,255,255,0.08);color:#c7d0dd"};">${if (creds.hasRdAuth) "✓" else "1."} Real-Debrid</span>
                  <span style="padding:5px 10px;border-radius:999px;background:${if (creds.hasTorBoxKey) "rgba(52,199,89,0.18);color:#86efac" else "rgba(255,255,255,0.08);color:#c7d0dd"};">${if (creds.hasTorBoxKey) "✓ " else ""}TorBox</span>
                  <span style="padding:5px 10px;border-radius:999px;background:${if (creds.hasAllDebridKey) "rgba(52,199,89,0.18);color:#86efac" else "rgba(255,255,255,0.08);color:#c7d0dd"};">${if (creds.hasAllDebridKey) "✓ " else ""}AllDebrid</span>
                  <span style="padding:5px 10px;border-radius:999px;background:${if (creds.hasPremiumizeKey) "rgba(52,199,89,0.18);color:#86efac" else "rgba(255,255,255,0.08);color:#c7d0dd"};">${if (creds.hasPremiumizeKey) "✓ " else ""}Premiumize</span>
                  <span style="padding:5px 10px;border-radius:999px;background:${if (creds.scraperBaseUrls.isNotEmpty()) "rgba(52,199,89,0.18);color:#86efac" else "rgba(255,255,255,0.08);color:#c7d0dd"};">${if (creds.scraperBaseUrls.isNotEmpty()) "✓" else "2."} Addon Link</span>
                </div>
                $banner
                <form method="POST" action="/save">
                  <input type="hidden" name="revision" value="$revision">
                  <input type="hidden" name="scraper_list_present" value="1">
                  <div class="rd-box">
                    <label>1. Real-Debrid API Key (Direct Paste) <span class="status">${statusLabel(creds.rdAccessToken)}</span></label>
                    <input type="password" name="rd_api_key" placeholder="Paste key from real-debrid.com/apitoken" autocomplete="off">
                    <div class="field-hint">Streams 4K HDR movies with zero buffering. All profiles on your home Wi-Fi can share one key. Just don't stream from two different Wi-Fi/VPN networks at the same time.</div>

                    <label style="margin-top:16px;">2. Addon Links (Stream Sources) <span class="status">${if (creds.scraperBaseUrls.isEmpty()) "None" else "${creds.scraperBaseUrls.size} Active ✓"}</span></label>
                    $scraperRows
                    <label style="margin-top:10px;">Add addon links</label>
                    <textarea name="scraper_urls" rows="4" placeholder="https://addon-1.example.com&#10;https://addon-2.example.com"></textarea>
                    <div class="field-hint">Saved addon links are hidden because they can contain private tokens. Untick one to remove it, or paste a new URL to replace it. Paste 2–3 Stremio-compatible addon URLs (one per line) to add more. GlassPlayer queries all of them in parallel so if one is slow or uncached, another finds an instant 4K stream automatically.</div>
                  </div>

                  <button type="submit">Save to TV</button>

                  <details style="margin-top:16px;padding:12px;border-radius:12px;background:rgba(255,255,255,0.03);border:1px solid rgba(255,255,255,0.09);">
                    <summary style="cursor:pointer;font-size:13px;font-weight:600;color:#e2e8f0;">Multi-Debrid Failover (TorBox, AllDebrid, Premiumize)</summary>
                    <div class="field-hint">Add 1 or more Debrid keys — GlassPlayer automatically fails over to find instant 4K streams.</div>

                    <label>TorBox API Key (Optional — Multi-IP) <span class="status">${statusLabel(creds.torBoxApiKey)}</span></label>
                    <input type="password" name="torbox_api_key" placeholder="Optional — torbox.app/settings" autocomplete="off">

                    <label>AllDebrid API Key (Optional — Backup Cache) <span class="status">${statusLabel(creds.allDebridApiKey)}</span></label>
                    <input type="password" name="alldebrid_api_key" placeholder="Optional — alldebrid.com/apikeys" autocomplete="off">

                    <label>Premiumize API Key (Optional — Rare &amp; Usenet Cache) <span class="status">${statusLabel(creds.premiumizeApiKey)}</span></label>
                    <input type="password" name="premiumize_api_key" placeholder="Optional — premiumize.me/account" autocomplete="off">
                  </details>

                  <details style="margin-top:10px;padding:12px;border-radius:12px;background:rgba(255,255,255,0.03);border:1px solid rgba(255,255,255,0.09);">
                    <summary style="cursor:pointer;font-size:13px;font-weight:600;color:#e2e8f0;">Optional Features (Posters+, Voice AI, Subtitles, Sync)</summary>

                    <label>TMDB API Key or Read Token <span class="status">${statusLabel(creds.tmdbApiKey)}</span></label>
                    <input type="password" name="tmdb_key" placeholder="Optional — free at themoviedb.org" autocomplete="off">
                    <div class="field-hint">Posters &amp; search already work out of the box. Add this for Netflix/Apple TV+ rows, trailers &amp; movie collections.</div>

                    <label>OpenAI API Key <span class="status">${statusLabel(creds.openAiApiKey)}</span></label>
                    <input type="password" name="openai_key" placeholder="Optional — sk-..." autocomplete="off">
                    <div class="field-hint">Unlocks Voice AI, mid-movie zero-spoiler Q&amp;A, 1-click subtitle translation &amp; AI chapters.</div>

                    <label>SubDL API Key <span class="status">${statusLabel(creds.subdlApiKey)}</span></label>
                    <input type="password" name="subdl_key" placeholder="Optional — free at subdl.com" autocomplete="off">
                    <div class="field-hint">Automatically downloads missing subtitles in your preferred language.</div>

                    <label>OpenSubtitles API Key <span class="status">${statusLabel(creds.openSubtitlesApiKey)}</span></label>
                    <input type="password" name="opensubtitles_key" placeholder="Optional fallback subtitle key" autocomplete="off">

                    <label>Trakt Client ID <span class="status">${statusLabel(creds.traktClientId)}</span></label>
                    <input type="password" name="trakt_client_id" placeholder="Optional — syncs watch history across devices" autocomplete="off">

                    <label>Trakt Client Secret <span class="status">${statusLabel(creds.traktClientSecret)}</span></label>
                    <input type="password" name="trakt_client_secret" placeholder="Trakt OAuth Client Secret" autocomplete="off">
                  </details>

                  <details style="margin-top:10px;padding:12px;border-radius:12px;background:rgba(255,255,255,0.03);border:1px solid rgba(255,255,255,0.09);">
                    <summary style="cursor:pointer;font-size:13px;font-weight:600;color:#c7d0dd;">Picture, Language &amp; Family Safe Mode</summary>

                    <label>Preferred Subtitle Language</label>
                    <select name="preferred_sub_lang">
                      $subOptions
                    </select>

                    <label>Watch Region (2-letter code, e.g. US, GB, AE)</label>
                    <input type="text" name="watch_region" value="$regionValue" maxlength="2" placeholder="US">

                    <input type="hidden" name="tv_supports_dv_present" value="1">
                    <div class="check-row">
                      <input type="checkbox" id="tv_supports_dv" name="tv_supports_dv" value="1"$dvChecked>
                      <label for="tv_supports_dv">TV supports Dolby Vision (leave off for Samsung / HDR10+ / SDR TVs)</label>
                    </div>

                    <label>Family Safe Mode Skip-List URL (.edl or .json) <span class="status">$familySkipListStatus</span></label>
                    $familySkipListRow
                    <div class="field-hint">Public https:// URL only. Used when Auto-Skip Marked Explicit Scenes is enabled on your TV.</div>

                    <label>Backup Real-Debrid API Key <span class="status">${statusLabel(backupRdApiKey)}</span></label>
                    <input type="password" name="rd_backup_api_key" placeholder="Optional failover key" autocomplete="off">
                    <div class="field-hint">Used automatically if your main key ever expires or hits a 2-network conflict.</div>
                  </details>

                  <details style="margin-top:10px;padding:12px;border-radius:12px;background:rgba(255,255,255,0.03);border:1px solid rgba(255,255,255,0.09);">
                    <summary style="cursor:pointer;font-size:13px;font-weight:600;color:#c7d0dd;">Advanced (Smart Lights, Watch Party Relay, Home Cache)</summary>
                    <label>Smart Lights Webhook URL (Home Assistant / Hue / Govee)</label>
                    $smartLightsRow
                    <label>Custom Watch Party Relay URL (defaults to https://ntfy.sh)</label>
                    $watchPartyRelayRow
                    <label>Home Cache Server URL (Optional LAN / NAS)</label>
                    $homeCacheRow
                  </details>
                </form>

                <details style="margin-top:16px;padding:12px;border-radius:12px;background:rgba(255,255,255,0.03);border:1px solid rgba(255,255,255,0.09);">
                  <summary style="cursor:pointer;font-size:13px;font-weight:600;color:#c7d0dd;">Clone to Another TV (Backup &amp; Restore)</summary>
                  <p class="hint" style="margin:8px 0 10px;">Export your addons &amp; preferences to set up a 2nd TV in 10 seconds.</p>
                  <div class="check-row" style="margin-bottom:10px;">
                    <input type="checkbox" id="backup_include_keys">
                    <label for="backup_include_keys">Include API keys (only for your own 2nd TV)</label>
                  </div>
                  <div style="display:flex;gap:8px;flex-wrap:wrap;">
                    <button type="button" onclick="downloadBackup()" style="flex:1;margin-top:0;background:#1f2937;">Download Backup</button>
                    <button type="button" onclick="document.getElementById('backup_file').click()" style="flex:1;margin-top:0;background:#1f2937;">Restore Backup</button>
                  </div>
                  <input type="file" id="backup_file" accept=".json,application/json" style="display:none" onchange="restoreBackup(this)">
                  <div id="backup_status" class="hint" style="margin-top:8px;"></div>
                </details>
                <details style="margin-top:10px;padding:12px;border-radius:12px;background:rgba(255,255,255,0.03);border:1px solid rgba(255,255,255,0.09);">
                  <summary style="cursor:pointer;font-size:13px;font-weight:600;color:#c7d0dd;">Flight Recorder (Local Diagnostics Log)</summary>
                  <p class="hint" style="margin:8px 0 10px;">View or download the last 250 playback, add-on &amp; subtitle events. 100% local on your TV — all API keys and private URLs are automatically redacted.</p>
                  <div style="display:flex;gap:8px;flex-wrap:wrap;">
                    <a href="/diagnostics" style="flex:1;text-align:center;padding:12px;border-radius:12px;background:#1f2937;color:#fff;text-decoration:none;font-size:14px;font-weight:600;">Open Live Log</a>
                    <button type="button" onclick="downloadDiagnostics()" style="flex:1;margin-top:0;background:#1f2937;">Download Log (.txt)</button>
                  </div>
                  <div id="diag_status" class="hint" style="margin-top:8px;"></div>
                </details>
                <script>
                  function downloadDiagnostics() {
                    var st = document.getElementById('diag_status');
                    fetch('/api/diagnostics.txt')
                      .then(function(r) { if (!r.ok) throw new Error('Scan the TV QR code first.'); return r.text(); })
                      .then(function(txt) {
                        var a = document.createElement('a');
                        a.href = 'data:text/plain;charset=utf-8,' + encodeURIComponent(txt);
                        a.download = 'glassplayer-flight-log.txt';
                        a.click();
                        st.textContent = 'Flight log downloaded.';
                      })
                      .catch(function(e) { st.textContent = e.message; });
                  }
                  function downloadBackup(code, skipKeys) {
                    var wantKeys = document.getElementById('backup_include_keys').checked && !skipKeys;
                    var st = document.getElementById('backup_status');
                    var url = '/api/export-setup?includeKeys=' + (wantKeys ? '1' : '0') +
                      (code ? '&confirm=' + encodeURIComponent(code) : '');
                    fetch(url)
                      .then(function(r) { if (!r.ok) throw new Error('Scan the TV QR code first.'); return r.text(); })
                      .then(function(txt) {
                        if (wantKeys) {
                          var parsed = {};
                          try { parsed = JSON.parse(txt); } catch (e) {}
                          if (!parsed.keysIncluded) {
                            var entered = window.prompt('Keys need approval on the TV. Press Approve on the TV, then type the code it shows here. Cancel downloads the backup without keys.');
                            if (entered && entered.trim()) { downloadBackup(entered.trim(), false); }
                            else { downloadBackup('', true); }
                            return;
                          }
                        }
                        var a = document.createElement('a');
                        a.href = 'data:application/json;charset=utf-8,' + encodeURIComponent(txt);
                        a.download = 'glassplayer-setup.json';
                        a.click();
                        st.textContent = 'Backup downloaded.';
                      })
                      .catch(function(e) { st.textContent = e.message; });
                  }
                  function restoreBackup(input) {
                    var file = input.files && input.files[0];
                    if (!file) return;
                    var st = document.getElementById('backup_status');
                    file.text().then(function(txt) {
                      return fetch('/api/import-setup', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/json' },
                        body: txt
                      });
                    }).then(function(r) { return r.json(); })
                      .then(function(j) {
                        st.textContent = j.message || (j.ok ? 'Restored!' : 'Failed.');
                        // The restore bumped the config revision and changed the URL lists this page shows. Do NOT
                        // adopt the new revision into this stale form (its list IDs may now point elsewhere): reload.
                        if (j.ok) setTimeout(function() { window.location.reload(); }, 1500);
                      })
                      .catch(function() { st.textContent = 'Restore failed. Scan the TV QR code first.'; });
                  }
                </script>
                <p class="hint">Keys are encrypted locally on your TV using Android Keystore AES-GCM.</p>
              </div>
              $TOKEN_STRIP_SCRIPT
            </body>
            </html>
        """.trimIndent()
    }

    fun renderOrderHtml(
        successMessage: String? = null,
        errorMessage: String? = null,
        prefillTitle: String? = null,
        prefillYear: String? = null
    ): String {
        val banner = when {
            !successMessage.isNullOrBlank() ->
                """<div class="banner">${escapeHtml(successMessage)}</div>"""
            !errorMessage.isNullOrBlank() ->
                """<div class="banner err">${escapeHtml(errorMessage)}</div>"""
            else -> ""
        }
        val cleanTitle = prefillTitle?.trim()?.takeIf { it.isNotEmpty() }
        val cleanYear = prefillYear?.trim()?.takeIf { it.isNotEmpty() }
        val titleHintValue = when {
            cleanTitle != null && cleanYear != null -> "$cleanTitle ($cleanYear)"
            cleanTitle != null -> cleanTitle
            else -> ""
        }
        val searchQuery = if (cleanTitle != null) {
            listOfNotNull(cleanTitle, cleanYear, "2160p").joinToString(" ")
        } else null
        val quickSearchBox = if (searchQuery != null) {
            val escapedQuery = escapeHtml(searchQuery)
            """
                <div class="quick-box">
                  <div class="quick-label">Quick Search Query</div>
                  <div class="quick-row">
                    <input type="text" id="quick_query" value="$escapedQuery" readonly>
                    <button type="button" class="copy-btn" id="copy_btn" onclick="copyQuery()">Copy Search Query</button>
                  </div>
                </div>
            """.trimIndent()
        } else ""
        val copyScript = if (searchQuery != null) {
            """
              <script>
                function copyQuery() {
                  var el = document.getElementById('quick_query');
                  var btn = document.getElementById('copy_btn');
                  if (!el) return;
                  var txt = el.value;
                  function markCopied() {
                    if (btn) {
                      btn.textContent = 'Copied!';
                      setTimeout(function() { btn.textContent = 'Copy Search Query'; }, 1800);
                    }
                  }
                  if (navigator.clipboard && navigator.clipboard.writeText) {
                    navigator.clipboard.writeText(txt).then(markCopied).catch(function() {
                      el.select();
                      el.setSelectionRange(0, 99999);
                      document.execCommand('copy');
                      markCopied();
                    });
                  } else {
                    el.select();
                    el.setSelectionRange(0, 99999);
                    document.execCommand('copy');
                    markCopied();
                  }
                }
              </script>
            """.trimIndent()
        } else ""
        return """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1">
              <title>Order Magnet — GlassPlayer TV</title>
              <style>
                :root { color-scheme: dark; }
                body {
                  margin: 0; padding: 20px; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                  background: #0a0c10; color: #f2f5fa;
                }
                .card {
                  max-width: 520px; margin: 0 auto; padding: 24px; border-radius: 18px;
                  background: rgba(255,255,255,0.06); border: 1px solid rgba(255,255,255,0.12);
                }
                .nav { display: flex; gap: 8px; margin-bottom: 18px; }
                .nav a {
                  flex: 1; text-align: center; padding: 9px 12px; border-radius: 10px;
                  text-decoration: none; font-size: 13px; font-weight: 600;
                  color: #c7d0dd; background: rgba(255,255,255,0.05); border: 1px solid rgba(255,255,255,0.10);
                }
                .nav a.active { background: rgba(59,130,246,0.22); border-color: rgba(59,130,246,0.55); color: #fff; }
                h1 { margin: 0 0 6px; font-size: 22px; font-weight: 600; }
                p.sub { margin: 0 0 20px; font-size: 13px; color: #9aa4b2; }
                .banner {
                  background: rgba(52, 199, 89, 0.18); border: 1px solid rgba(52, 199, 89, 0.45);
                  color: #b7f5c6; padding: 12px 14px; border-radius: 12px; margin-bottom: 18px; font-size: 14px;
                }
                .banner.warn {
                  background: rgba(245, 158, 11, 0.18); border-color: rgba(245, 158, 11, 0.50); color: #fde68a;
                }
                .banner.err {
                  background: rgba(239, 68, 68, 0.18); border-color: rgba(239, 68, 68, 0.45); color: #fecaca;
                }
                .banner.err {
                  background: rgba(239, 68, 68, 0.18); border-color: rgba(239, 68, 68, 0.45); color: #fecaca;
                }
                .quick-box {
                  margin-bottom: 18px; padding: 12px 14px; border-radius: 12px;
                  background: rgba(59,130,246,0.12); border: 1px solid rgba(59,130,246,0.35);
                }
                .quick-label { font-size: 12px; color: #93c5fd; font-weight: 600; margin-bottom: 8px; }
                .quick-row { display: flex; gap: 8px; align-items: center; }
                .quick-row input { flex: 1; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 13px; }
                .copy-btn {
                  margin-top: 0; width: auto; white-space: nowrap; padding: 11px 14px; font-size: 13px;
                  background: rgba(59,130,246,0.9);
                }
                label { display: block; font-size: 13px; color: #c7d0dd; margin: 14px 0 6px; }
                input, textarea {
                  width: 100%; box-sizing: border-box; padding: 12px; border-radius: 10px;
                  border: 1px solid rgba(255,255,255,0.16); background: rgba(0,0,0,0.35);
                  color: #fff; font-size: 14px;
                }
                textarea { min-height: 110px; resize: vertical; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
                button {
                  margin-top: 22px; width: 100%; padding: 14px; border: 0; border-radius: 12px;
                  background: #3b82f6; color: #fff; font-size: 15px; font-weight: 600; cursor: pointer;
                }
                .hint { font-size: 12px; color: #8b95a5; margin-top: 12px; }
              </style>
            </head>
            <body>
              <div class="card">
                ${renderNav("/order")}
                <h1>Order Now to Real-Debrid</h1>
                <p class="sub">Paste a magnet:?xt= URI or bare 40-char infoHash. Video files will be queued on your TV's Real-Debrid cloud.</p>
                $banner
                $quickSearchBox
                <form method="POST" action="/order">
                  <label>Magnet Link or InfoHash</label>
                  <textarea name="magnet" placeholder="magnet:?xt=urn:btih:... or 40-char infoHash" required></textarea>

                  <label>Optional Title Note</label>
                  <input type="text" name="title_hint" value="${escapeHtml(titleHintValue)}" placeholder="e.g. Severance Season 2 (4K)" autocomplete="off">

                  <button type="submit">Queue on Real-Debrid</button>
                </form>
                <p class="hint">Uncached torrents stay queued in your Real-Debrid Cloud tab until ready to stream.</p>
              </div>
              $copyScript
              $TOKEN_STRIP_SCRIPT
            </body>
            </html>
        """.trimIndent()
    }

    fun renderPlayHtml(
        successMessage: String? = null,
        errorMessage: String? = null,
        prefillQuery: String? = null
    ): String {
        val banner = when {
            !successMessage.isNullOrBlank() ->
                """<div class="banner">${escapeHtml(successMessage)}</div>"""
            !errorMessage.isNullOrBlank() ->
                """<div class="banner err">${escapeHtml(errorMessage)}</div>"""
            else -> ""
        }
        val queryValue = escapeHtml(prefillQuery.orEmpty())
        return """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1">
              <title>Send to TV — GlassPlayer TV</title>
              <style>
                :root { color-scheme: dark; }
                body {
                  margin: 0; padding: 20px; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                  background: #0a0c10; color: #f2f5fa;
                }
                .card {
                  max-width: 520px; margin: 0 auto; padding: 24px; border-radius: 18px;
                  background: rgba(255,255,255,0.06); border: 1px solid rgba(255,255,255,0.12);
                }
                .nav { display: flex; gap: 8px; margin-bottom: 18px; }
                .nav a {
                  flex: 1; text-align: center; padding: 9px 10px; border-radius: 10px;
                  text-decoration: none; font-size: 13px; font-weight: 600;
                  color: #c7d0dd; background: rgba(255,255,255,0.05); border: 1px solid rgba(255,255,255,0.10);
                }
                .nav a.active { background: rgba(59,130,246,0.22); border-color: rgba(59,130,246,0.55); color: #fff; }
                h1 { margin: 0 0 6px; font-size: 22px; font-weight: 600; }
                p.sub { margin: 0 0 20px; font-size: 13px; color: #9aa4b2; }
                .banner {
                  background: rgba(52, 199, 89, 0.18); border: 1px solid rgba(52, 199, 89, 0.45);
                  color: #b7f5c6; padding: 12px 14px; border-radius: 12px; margin-bottom: 18px; font-size: 14px;
                }
                .banner.warn {
                  background: rgba(245, 158, 11, 0.18); border-color: rgba(245, 158, 11, 0.50); color: #fde68a;
                }
                .banner.err {
                  background: rgba(239, 68, 68, 0.18); border-color: rgba(239, 68, 68, 0.45); color: #fecaca;
                }
                .banner.err {
                  background: rgba(239, 68, 68, 0.18); border-color: rgba(239, 68, 68, 0.45); color: #fecaca;
                }
                label { display: block; font-size: 13px; color: #c7d0dd; margin: 14px 0 6px; }
                input {
                  width: 100%; box-sizing: border-box; padding: 14px; border-radius: 12px;
                  border: 1px solid rgba(255,255,255,0.16); background: rgba(0,0,0,0.35);
                  color: #fff; font-size: 15px;
                }
                button {
                  margin-top: 20px; width: 100%; padding: 14px; border: 0; border-radius: 12px;
                  background: #3b82f6; color: #fff; font-size: 15px; font-weight: 600; cursor: pointer;
                }
                .hint { font-size: 12px; color: #8b95a5; margin-top: 14px; line-height: 1.5; }
              </style>
            </head>
            <body>
              <div class="card">
                ${renderNav("/play")}
                <h1>Send to TV</h1>
                <p class="sub">Type any movie or TV show name, or paste an IMDb (tt...) or TMDB link to open it right on your TV.</p>
                $banner
                <form method="POST" action="/play">
                  <label>Movie, Show, IMDb ID, or TMDB Link</label>
                  <input type="text" name="query" value="$queryValue" placeholder="e.g. Interstellar, tt0816692, or themoviedb.org/movie/157336" autocomplete="off" required>
                  <button type="submit">Play on TV</button>
                </form>
                <p class="hint">Works instantly over your home Wi-Fi without typing on the TV remote.</p>
              </div>
              $TOKEN_STRIP_SCRIPT
            </body>
            </html>
        """.trimIndent()
    }

    fun renderRemoteHtml(): String {
        return """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1">
              <title>Remote — GlassPlayer TV</title>
              <style>
                :root { color-scheme: dark; }
                body {
                  margin: 0; padding: 20px; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                  background: #0a0c10; color: #f2f5fa;
                }
                .card {
                  max-width: 520px; margin: 0 auto; padding: 22px; border-radius: 18px;
                  background: rgba(255,255,255,0.06); border: 1px solid rgba(255,255,255,0.12);
                }
                .nav { display: flex; gap: 6px; margin-bottom: 18px; }
                .nav a {
                  flex: 1; text-align: center; padding: 9px 6px; border-radius: 10px;
                  text-decoration: none; font-size: 12px; font-weight: 600;
                  color: #c7d0dd; background: rgba(255,255,255,0.05); border: 1px solid rgba(255,255,255,0.10);
                }
                .nav a.active { background: rgba(59,130,246,0.22); border-color: rgba(59,130,246,0.55); color: #fff; }
                h1 { margin: 0 0 4px; font-size: 20px; font-weight: 600; }
                .sub { margin: 0 0 14px; font-size: 13px; color: #9aa4b2; }
                .np-box {
                  padding: 16px; border-radius: 14px; margin-bottom: 16px;
                  background: rgba(255,255,255,0.04); border: 1px solid rgba(255,255,255,0.10);
                }
                .np-title { font-size: 18px; font-weight: 600; color: #fff; }
                .np-sub { font-size: 13px; color: #9aa4b2; margin-top: 3px; }
                .progress-wrap {
                  margin-top: 12px; height: 6px; border-radius: 999px;
                  background: rgba(255,255,255,0.12); overflow: hidden;
                }
                .progress-fill {
                  height: 100%; width: 0%; background: #3b82f6; border-radius: 999px;
                  transition: width 0.4s ease;
                }
                .time-row {
                  display: flex; justify-content: space-between; margin-top: 6px;
                  font-size: 11px; color: #8b95a5; font-variant-numeric: tabular-nums;
                }
                .btn-row { display: flex; gap: 8px; margin-top: 12px; }
                .btn {
                  flex: 1; padding: 13px 10px; border: 1px solid rgba(255,255,255,0.14);
                  border-radius: 12px; background: rgba(255,255,255,0.08); color: #fff;
                  font-size: 14px; font-weight: 600; cursor: pointer;
                }
                .btn.primary { background: #3b82f6; border-color: rgba(59,130,246,0.7); }
                .btn.active-toggle { background: rgba(168,85,247,0.28); border-color: rgba(168,85,247,0.65); color: #e9d5ff; }
                .section-title {
                  margin: 18px 0 8px; font-size: 12px; font-weight: 600;
                  letter-spacing: 0.06em; text-transform: uppercase; color: #8b95a5;
                }
                .ask-row { display: flex; gap: 8px; }
                .ask-row input {
                  flex: 1; padding: 12px; border-radius: 10px;
                  border: 1px solid rgba(255,255,255,0.16); background: rgba(0,0,0,0.35);
                  color: #fff; font-size: 14px;
                }
                .ask-row button {
                  padding: 12px 16px; border: 0; border-radius: 10px;
                  background: #3b82f6; color: #fff; font-size: 14px; font-weight: 600; cursor: pointer;
                }
                .ai-reply {
                  display: none; margin-top: 10px; padding: 12px 14px; border-radius: 12px;
                  background: rgba(59,130,246,0.14); border: 1px solid rgba(59,130,246,0.35);
                  color: #e2e8f0; font-size: 13px; line-height: 1.5;
                }
                .toast {
                  min-height: 18px; margin-top: 8px; font-size: 12px; color: #7dd3fc;
                }
                .cast-list { display: flex; flex-direction: column; gap: 8px; }
                .cast-item {
                  display: flex; align-items: center; gap: 10px; padding: 9px 11px;
                  border-radius: 10px; background: rgba(255,255,255,0.04);
                  border: 1px solid rgba(255,255,255,0.08);
                }
                .cast-avatar {
                  width: 36px; height: 36px; border-radius: 50%; object-fit: cover;
                  background: rgba(255,255,255,0.10); flex-shrink: 0;
                }
                .cast-name { font-size: 14px; font-weight: 600; color: #f2f5fa; }
                .cast-role { font-size: 12px; color: #9aa4b2; }
              </style>
            </head>
            <body>
              <div class="card">
                ${renderNav("/remote")}
                <h1>Live TV Remote</h1>
                <p class="sub">Second-screen playback, zero-spoiler AI, and live X-Ray cast.</p>

                <div class="np-box">
                  <div class="np-title" id="np_title">Nothing playing on TV</div>
                  <div class="np-sub" id="np_sub">Start a movie or episode on GlassPlayer TV</div>
                  <div class="progress-wrap"><div class="progress-fill" id="np_progress"></div></div>
                  <div class="time-row">
                    <span id="np_pos">00:00</span>
                    <span id="np_dur">00:00</span>
                  </div>
                </div>

                <div class="btn-row">
                  <button type="button" class="btn" onclick="sendCmd('seek_rel', '-10')">-10s</button>
                  <button type="button" class="btn primary" id="btn_play_pause" onclick="sendCmd('play_pause')">Play / Pause</button>
                  <button type="button" class="btn" onclick="sendCmd('seek_rel', '10')">+10s</button>
                </div>

                <div class="btn-row">
                  <button type="button" class="btn" onclick="sendCmd('what_said')">What Did They Say?</button>
                  <button type="button" class="btn" id="btn_night" onclick="sendCmd('night_mode')">Night Mode</button>
                </div>
                <div class="toast" id="cmd_toast"></div>

                <div class="section-title">Phone Voice / Ask AI (Zero-Spoiler)</div>
                <form class="ask-row" onsubmit="askAi(event)">
                  <input type="text" id="ai_input" placeholder="Ask about this movie so far..." autocomplete="off">
                  <button type="submit">Ask</button>
                </form>
                <div class="ai-reply" id="ai_reply"></div>

                <div class="section-title">2-House Online Watch Party</div>
                <div class="sub" id="wp_status" style="margin-bottom:8px;">Sync Play, Pause &amp; Seek with a friend in another house.</div>
                <div class="ask-row" style="margin-bottom:8px;">
                  <input type="text" id="wp_code" placeholder="Friend's code (e.g. GP-ABCD-1234)" autocomplete="off">
                  <button type="button" onclick="wpCmd('join')">Join</button>
                </div>
                <div class="btn-row">
                  <button type="button" class="btn primary" onclick="wpCmd('host')">Host New Room</button>
                  <button type="button" class="btn" onclick="wpCmd('leave')">Leave Room</button>
                </div>

                <div class="section-title">X-Ray Cast</div>
                <div class="cast-list" id="cast_list">
                  <div class="sub">No cast info yet.</div>
                </div>
              </div>

              <script>
                function fmtTime(ms) {
                  var total = Math.max(0, Math.floor((ms || 0) / 1000));
                  var h = Math.floor(total / 3600);
                  var m = Math.floor((total % 3600) / 60);
                  var s = total % 60;
                  var mm = (m < 10 ? '0' : '') + m;
                  var ss = (s < 10 ? '0' : '') + s;
                  return h > 0 ? (h + ':' + mm + ':' + ss) : (mm + ':' + ss);
                }

                function esc(str) {
                  return String(str || '')
                    .replace(/&/g, '&amp;')
                    .replace(/</g, '&lt;')
                    .replace(/>/g, '&gt;')
                    .replace(/"/g, '&quot;');
                }

                function sendCmd(cmd, value) {
                  var body = 'cmd=' + encodeURIComponent(cmd);
                  if (value !== undefined && value !== null) {
                    body += '&value=' + encodeURIComponent(value);
                  }
                  return fetch('/api/remote-cmd', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
                    body: body
                  })
                  .then(function(r) { return r.json(); })
                  .then(function(data) {
                    var toast = document.getElementById('cmd_toast');
                    if (toast) toast.textContent = data.message || (data.ok ? 'Sent' : 'Failed');
                    pollNowPlaying();
                    return data;
                  })
                  .catch(function() {
                    var toast = document.getElementById('cmd_toast');
                    if (toast) toast.textContent = 'Connection error';
                  });
                }

                function askAi(e) {
                  e.preventDefault();
                  var input = document.getElementById('ai_input');
                  var reply = document.getElementById('ai_reply');
                  var q = (input ? input.value : '').trim();
                  if (!q) return;
                  if (reply) {
                    reply.style.display = 'block';
                    reply.textContent = 'Thinking...';
                  }
                  sendCmd('ask_ai', q).then(function(data) {
                    if (reply && data) {
                      reply.style.display = 'block';
                      reply.textContent = data.message || 'No answer.';
                    }
                    if (input && data && data.ok) input.value = '';
                  });
                }

                function pollNowPlaying() {
                  fetch('/api/now-playing')
                    .then(function(r) { return r.json(); })
                    .then(function(d) {
                      var titleEl = document.getElementById('np_title');
                      var subEl = document.getElementById('np_sub');
                      var progEl = document.getElementById('np_progress');
                      var posEl = document.getElementById('np_pos');
                      var durEl = document.getElementById('np_dur');
                      var ppBtn = document.getElementById('btn_play_pause');
                      var nightBtn = document.getElementById('btn_night');
                      var castEl = document.getElementById('cast_list');

                      if (!d || !d.active) {
                        if (titleEl) titleEl.textContent = 'Nothing playing on TV';
                        if (subEl) subEl.textContent = 'Start a movie or episode on GlassPlayer TV';
                        if (progEl) progEl.style.width = '0%';
                        if (posEl) posEl.textContent = '00:00';
                        if (durEl) durEl.textContent = '00:00';
                        if (ppBtn) ppBtn.textContent = 'Play / Pause';
                        if (nightBtn) nightBtn.classList.remove('active-toggle');
                        if (castEl) castEl.innerHTML = '<div class="sub">No cast info yet.</div>';
                        return;
                      }

                      if (titleEl) titleEl.textContent = d.title || 'Now Playing';
                      if (subEl) subEl.textContent = d.subtitle || '';
                      var pct = d.durationMs > 0 ? Math.min(100, Math.max(0, (d.positionMs / d.durationMs) * 100)) : 0;
                      if (progEl) progEl.style.width = pct.toFixed(1) + '%';
                      if (posEl) posEl.textContent = fmtTime(d.positionMs);
                      if (durEl) durEl.textContent = fmtTime(d.durationMs);
                      if (ppBtn) ppBtn.textContent = d.isPaused ? 'Play' : 'Pause';
                      if (nightBtn) {
                        if (d.nightMode) nightBtn.classList.add('active-toggle');
                        else nightBtn.classList.remove('active-toggle');
                      }
                      if (castEl) {
                        var cast = d.cast || [];
                        if (!cast.length) {
                          castEl.innerHTML = '<div class="sub">No cast info available.</div>';
                        } else {
                          castEl.innerHTML = cast.slice(0, 12).map(function(c) {
                            var img = c.profileUrl ? '<img class="cast-avatar" src="' + esc(c.profileUrl) + '" alt="">' : '<div class="cast-avatar"></div>';
                            var role = c.character ? '<div class="cast-role">' + esc(c.character) + '</div>' : '';
                            return '<div class="cast-item">' + img + '<div><div class="cast-name">' + esc(c.name) + '</div>' + role + '</div></div>';
                          }).join('');
                        }
                      }
                    })
                    .catch(function() {});
                }

                function wpCmd(action) {
                  var code = (document.getElementById('wp_code') || {}).value || '';
                  fetch('/api/watch-party', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ action: action, roomCode: code })
                  }).then(function(r){ return r.json(); }).then(function(d){
                    var el = document.getElementById('wp_status');
                    if (el) el.textContent = d.active ? ('Live Room: ' + d.roomCode + ' — share with your friend!') : (d.message || 'Not in a room');
                    if (d.active && document.getElementById('wp_code')) document.getElementById('wp_code').value = d.roomCode;
                  });
                }

                fetch('/api/watch-party').then(function(r){ return r.json(); }).then(function(d){
                  var el = document.getElementById('wp_status');
                  if (el && d.active) {
                    el.textContent = 'Live Room: ' + d.roomCode + ' — share with your friend!';
                    if (document.getElementById('wp_code')) document.getElementById('wp_code').value = d.roomCode;
                  }
                }).catch(function(){});

                pollNowPlaying();
                setInterval(pollNowPlaying, 2000);
              </script>
              $TOKEN_STRIP_SCRIPT
            </body>
            </html>
        """.trimIndent()
    }

    fun renderMovieNightPickerHtml(): String {
        return """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1">
              <title>GlassPlayer · Movie Night Picker</title>
              <style>
                :root { color-scheme: dark; }
                body { margin: 0; padding: 18px; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; background: #000; color: #fff; }
                .card { max-width: 440px; margin: 0 auto; padding: 20px; border-radius: 20px; background: #111113; border: 1px solid rgba(255,255,255,0.12); }
                .nav { display: flex; gap: 6px; margin-bottom: 16px; flex-wrap: wrap; }
                .nav a { flex: 1; text-align: center; padding: 8px 10px; border-radius: 10px; text-decoration: none; font-size: 12px; font-weight: 600; color: #9a9aa0; background: rgba(255,255,255,0.05); }
                .nav a.active { background: #fff; color: #000; }
                .poster { width: 100%; aspect-ratio: 2/3; object-fit: cover; border-radius: 14px; background: #1a1a1d; }
                .title { font-size: 20px; font-weight: 700; margin: 14px 0 4px; }
                .meta { font-size: 13px; color: #9a9aa0; margin-bottom: 10px; }
                .overview { font-size: 13px; color: #d0d0d6; line-height: 1.45; margin-bottom: 16px; }
                .actions { display: flex; gap: 12px; }
                button { flex: 1; padding: 14px; border-radius: 999px; border: 0; font-size: 15px; font-weight: 700; cursor: pointer; }
                .btn-no { background: #1f1f24; color: #fff; }
                .btn-yes { background: #fff; color: #000; }
                .match-box { text-align: center; padding: 20px 10px; }
                .match-title { font-size: 22px; font-weight: 800; margin: 10px 0 16px; color: #7ce8a8; }
              </style>
            </head>
            <body>
              <div class="card">
                ${renderNav("/pick")}
                <div id="stage">Loading Movie Night deck...</div>
              </div>
              <script>
                var voterId = localStorage.getItem('gp_voter') || ('v_' + Math.random().toString(36).slice(2, 10));
                localStorage.setItem('gp_voter', voterId);
                var deck = [], idx = 0, matchedId = null, matchedTitle = '';

                function esc(s) { return String(s || '').replace(/[&<>"']/g, function(c) { return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]; }); }

                function render() {
                  var el = document.getElementById('stage');
                  if (matchedId) {
                    el.innerHTML = '<div class="match-box"><div>It\'s a Match!</div><div class="match-title">' + esc(matchedTitle) + '</div>' +
                      '<div class="actions"><button class="btn-yes" onclick="playMatched()">▶ Play on TV</button>' +
                      '<button class="btn-no" onclick="resetDeck()">New Round</button></div></div>';
                    return;
                  }
                  if (!deck.length) { el.innerHTML = '<p class="meta">Open GlassPlayer Home on your TV first to load movies.</p>'; return; }
                  if (idx >= deck.length) { el.innerHTML = '<div class="match-box"><p class="meta">End of deck — waiting for another phone to match!</p><button class="btn-no" onclick="resetDeck()">Reset Round</button></div>'; return; }
                  var m = deck[idx];
                  el.innerHTML = (m.posterUrl ? '<img class="poster" src="' + esc(m.posterUrl) + '">' : '') +
                    '<div class="title">' + esc(m.title) + '</div>' +
                    '<div class="meta">' + (m.year || '') + (m.rating ? ' · ★ ' + Number(m.rating).toFixed(1) : '') + ' · ' + (idx + 1) + '/' + deck.length + '</div>' +
                    '<div class="overview">' + esc(m.overview) + '</div>' +
                    '<div class="actions"><button class="btn-no" onclick="vote(false)">✕ Skip</button><button class="btn-yes" onclick="vote(true)">♥ Watch</button></div>';
                }

                function loadCatalog() {
                  fetch('/api/pick-catalog').then(function(r){ return r.json(); }).then(function(d){
                    deck = d.items || [];
                    matchedId = d.matchedId || null;
                    matchedTitle = d.matchedTitle || '';
                    render();
                  });
                }

                function vote(liked) {
                  var m = deck[idx]; if (!m) return;
                  fetch('/api/pick-vote', {
                    method: 'POST', headers: {'Content-Type': 'application/json'},
                    body: JSON.stringify({ voterId: voterId, tmdbId: m.tmdbId, liked: liked })
                  }).then(function(r){ return r.json(); }).then(function(d){
                    if (d.matched) { matchedId = d.matchedId; matchedTitle = d.matchedTitle; }
                    else { idx++; }
                    render();
                  });
                }

                function playMatched() {
                  fetch('/api/pick-play', { method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify({ tmdbId: matchedId }) })
                    .then(function(){ alert('Launching on your TV!'); });
                }

                function resetDeck() {
                  fetch('/api/pick-vote', { method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify({ reset: true }) })
                    .then(function(){ idx = 0; matchedId = null; matchedTitle = ''; loadCatalog(); });
                }

                loadCatalog();
                setInterval(function(){ if (!matchedId) fetch('/api/pick-catalog').then(function(r){ return r.json(); }).then(function(d){ if (d.matchedId) { matchedId = d.matchedId; matchedTitle = d.matchedTitle; render(); } }); }, 3000);
              </script>
              $TOKEN_STRIP_SCRIPT
            </body>
            </html>
        """.trimIndent()
    }

    fun renderDiagnosticsHtml(): String {
        return """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1">
              <title>Flight Recorder — GlassPlayer TV</title>
              <style>
                :root { color-scheme: dark; }
                body {
                  margin: 0; padding: 20px; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                  background: #0a0c10; color: #f2f5fa;
                }
                .card {
                  max-width: 680px; margin: 0 auto; padding: 22px; border-radius: 18px;
                  background: rgba(255,255,255,0.06); border: 1px solid rgba(255,255,255,0.12);
                }
                .nav { display: flex; gap: 6px; margin-bottom: 18px; flex-wrap: wrap; }
                .nav a {
                  flex: 1; text-align: center; padding: 9px 6px; border-radius: 10px;
                  text-decoration: none; font-size: 12px; font-weight: 600;
                  color: #c7d0dd; background: rgba(255,255,255,0.05); border: 1px solid rgba(255,255,255,0.10);
                }
                .nav a.active { background: rgba(59,130,246,0.22); border-color: rgba(59,130,246,0.55); color: #fff; }
                h1 { margin: 0 0 4px; font-size: 20px; font-weight: 600; }
                .sub { margin: 0 0 14px; font-size: 13px; color: #9aa4b2; }
                .pills { display: flex; gap: 8px; flex-wrap: wrap; margin-bottom: 14px; font-size: 12px; }
                .pill {
                  padding: 5px 10px; border-radius: 999px;
                  background: rgba(255,255,255,0.08); color: #d6deeb;
                }
                .pill.ok { background: rgba(52,199,89,0.18); color: #86efac; }
                .pill.warn { background: rgba(245,158,11,0.18); color: #fde68a; }
                .pill.err { background: rgba(239,68,68,0.18); color: #fecaca; }
                .actions { display: flex; gap: 8px; flex-wrap: wrap; margin-bottom: 14px; }
                .btn {
                  flex: 1; min-width: 120px; padding: 11px 12px; border: 1px solid rgba(255,255,255,0.14);
                  border-radius: 11px; background: rgba(255,255,255,0.08); color: #fff;
                  font-size: 13px; font-weight: 600; cursor: pointer;
                }
                .btn.primary { background: #3b82f6; border-color: rgba(59,130,246,0.7); }
                pre {
                  margin: 0; padding: 14px; border-radius: 12px;
                  background: rgba(0,0,0,0.45); border: 1px solid rgba(255,255,255,0.10);
                  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
                  font-size: 11.5px; line-height: 1.5; color: #dce4f0;
                  max-height: 55vh; overflow: auto; white-space: pre-wrap; word-break: break-word;
                }
                .toast { min-height: 18px; margin-top: 8px; font-size: 12px; color: #7dd3fc; }
              </style>
            </head>
            <body>
              <div class="card">
                ${renderNav("/diagnostics")}
                <h1>Flight Recorder</h1>
                <p class="sub">100% local ring buffer (last 250 events). All API keys, tokens, and private URLs are automatically redacted.</p>
                <div class="pills" id="diag_pills">
                  <span class="pill">Loading...</span>
                </div>
                <div class="actions">
                  <button type="button" class="btn primary" onclick="downloadLog()">Download .txt</button>
                  <button type="button" class="btn" onclick="copyLog()">Copy</button>
                  <button type="button" class="btn" onclick="refreshLog()">Refresh</button>
                  <button type="button" class="btn" onclick="clearLog()">Clear</button>
                </div>
                <pre id="diag_log">Loading flight log...</pre>
                <div class="toast" id="diag_toast"></div>
              </div>
              <script>
                var latestText = '';
                function toast(msg) {
                  var el = document.getElementById('diag_toast');
                  if (el) el.textContent = msg;
                }
                function refreshLog() {
                  Promise.all([
                    fetch('/api/diagnostics').then(function(r){ return r.json(); }),
                    fetch('/api/diagnostics.txt').then(function(r){ return r.text(); })
                  ]).then(function(res) {
                    var meta = res[0], txt = res[1];
                    latestText = txt;
                    document.getElementById('diag_log').textContent = txt;
                    var pills = [];
                    pills.push('<span class="pill">Events: ' + (meta.totalEvents || 0) + '</span>');
                    if (meta.lastEngine) pills.push('<span class="pill ok">Engine: ' + meta.lastEngine + '</span>');
                    if (meta.lastTtffMs !== null && meta.lastTtffMs !== undefined) pills.push('<span class="pill ok">Last Start: ' + meta.lastTtffMs + ' ms</span>');
                    if (meta.warnCount > 0) pills.push('<span class="pill warn">Warnings: ' + meta.warnCount + '</span>');
                    if (meta.errorCount > 0) pills.push('<span class="pill err">Errors: ' + meta.errorCount + '</span>');
                    if (meta.crashCount > 0) pills.push('<span class="pill err">Crashes: ' + meta.crashCount + '</span>');
                    document.getElementById('diag_pills').innerHTML = pills.join('');
                  }).catch(function() {
                    toast('Could not load flight log. Scan the TV QR code first.');
                  });
                }
                function downloadLog() {
                  if (!latestText) return;
                  var a = document.createElement('a');
                  a.href = 'data:text/plain;charset=utf-8,' + encodeURIComponent(latestText);
                  a.download = 'glassplayer-flight-log.txt';
                  a.click();
                  toast('Downloaded glassplayer-flight-log.txt');
                }
                function copyLog() {
                  if (!latestText) return;
                  if (navigator.clipboard && navigator.clipboard.writeText) {
                    navigator.clipboard.writeText(latestText).then(function(){ toast('Copied to clipboard.'); });
                  } else {
                    toast('Use Download .txt on this browser.');
                  }
                }
                function clearLog() {
                  fetch('/api/diagnostics/clear', { method: 'POST' })
                    .then(function(r){ return r.json(); })
                    .then(function(){ toast('Flight log cleared.'); refreshLog(); })
                    .catch(function(){ toast('Failed to clear log.'); });
                }
                refreshLog();
              </script>
              $TOKEN_STRIP_SCRIPT
            </body>
            </html>
        """.trimIndent()
    }

    private fun renderNav(activePath: String): String {
        val setupClass = if (activePath == "/") """ class="active"""" else ""
        val playClass = if (activePath == "/play") """ class="active"""" else ""
        val remoteClass = if (activePath == "/remote") """ class="active"""" else ""
        val pickClass = if (activePath == "/pick") """ class="active"""" else ""
        val orderClass = if (activePath == "/order") """ class="active"""" else ""
        val diagClass = if (activePath == "/diagnostics") """ class="active"""" else ""
        return """
            <div class="nav">
              <a href="/"$setupClass>Setup</a>
              <a href="/play"$playClass>Send to TV</a>
              <a href="/remote"$remoteClass>Remote</a>
              <a href="/pick"$pickClass>Movie Night</a>
              <a href="/order"$orderClass>Order</a>
              <a href="/diagnostics"$diagClass>Logs</a>
            </div>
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
            """<div class="field-hint">Saved: ${escapeHtml(LanConfigServer.safeUrlLabel(stored))} (hidden — it may contain a private token)</div>""" +
                """<div class="check-row"><input type="checkbox" id="${field}_clear" name="${field}_clear" value="1"><label for="${field}_clear">Remove the saved URL</label></div>"""
        }
        val hint = if (stored.isBlank()) placeholder else "Paste a new URL to replace the saved one"
        return current + """<input type="$inputType" name="$field" value="" placeholder="${escapeHtml(hint)}" autocomplete="off">"""
    }

    /** Page shown when /save is refused (stale form, unknown/duplicate entry, placeholder value). */
    fun renderSaveRejectedHtml(message: String): String = """
        <!doctype html>
        <html lang="en">
        <head>
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width,initial-scale=1">
          <title>GlassPlayer TV Setup</title>
          <style>
            :root { color-scheme: dark; }
            body { margin: 0; padding: 24px; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; background: #0a0c10; color: #f2f5fa; }
            .card { max-width: 440px; margin: 48px auto 0; padding: 26px; border-radius: 18px; background: rgba(255,255,255,0.06); border: 1px solid rgba(255,255,255,0.12); }
            h1 { margin: 0 0 10px; font-size: 20px; font-weight: 600; }
            p { margin: 0 0 14px; font-size: 14px; color: #fecaca; line-height: 1.5; }
            a { color: #7dd3fc; }
          </style>
        </head>
        <body>
          <div class="card">
            <h1>Not saved</h1>
            <p>${escapeHtml(message)}</p>
            <a href="/">Reload setup page</a>
          </div>
        </body>
        </html>
    """.trimIndent()

    internal fun statusLabel(secret: String?): String = when {
        secret.isNullOrBlank() -> "Not set"
        secret.length <= 4 -> "Saved (••••)"
        else -> "Saved (••••${escapeHtml(secret.takeLast(4))})"
    }

    private fun escapeHtml(raw: String): String =
        raw.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")
}
