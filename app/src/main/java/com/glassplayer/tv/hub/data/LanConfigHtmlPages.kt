package com.glassplayer.tv.hub.data

/**
 * Companion web UI HTML/CSS/JS templates served by [LanConfigServer] on port 8765.
 * Kept separate from HTTP routing, session auth, CSRF, and SSRF security logic.
 */
internal object LanConfigHtmlPages {

    const val TOKEN_STRIP_SCRIPT =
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

    internal fun renderNav(activePath: String): String {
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
            <a href="/more">Reload setup page</a>
          </div>
        </body>
        </html>
    """.trimIndent()

    internal fun statusLabel(secret: String?): String = when {
        secret.isNullOrBlank() -> "Not set"
        secret.length <= 4 -> "Saved (••••)"
        else -> "Saved (••••${escapeHtml(secret.takeLast(4))})"
    }

    internal fun escapeHtml(raw: String): String =
        raw.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")
}
