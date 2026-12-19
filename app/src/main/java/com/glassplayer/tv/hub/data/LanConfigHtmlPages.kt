package com.glassplayer.tv.hub.data

/**
 * Companion web UI HTML/CSS/JS templates served by [LanConfigServer] on port 8765.
 * Kept separate from HTTP routing, session auth, CSRF, and SSRF security logic.
 */
internal object LanConfigHtmlPages {

    const val TOKEN_STRIP_SCRIPT =
        "<script>(function(){try{var u=new URL(window.location.href);if(u.searchParams.has('token')){u.searchParams.delete('token');window.history.replaceState({},'',u.pathname+(u.search?u.search:'')+u.hash);}}catch(e){}})();</script>"

    fun renderScanQrRequiredHtml(): String = LanConnectPages.shell(
        title = "GlassPlayer TV",
        body = """
            <h1>${LanConnectPages.SPENT_HEADING}</h1>
            <p class="sub">Open the QR code on your TV and scan it with your phone.</p>
        """
    )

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

    private fun bannerHtml(successMessage: String?, errorMessage: String?): String = when {
        !successMessage.isNullOrBlank() -> """<div class="banner">${escapeHtml(successMessage)}</div>"""
        !errorMessage.isNullOrBlank() -> """<div class="banner err">${escapeHtml(errorMessage)}</div>"""
        else -> ""
    }

    fun renderOrderHtml(
        successMessage: String? = null,
        errorMessage: String? = null,
        prefillTitle: String? = null,
        prefillYear: String? = null
    ): String {
        val cleanTitle = prefillTitle?.trim()?.takeIf { it.isNotEmpty() }
        val cleanYear = prefillYear?.trim()?.takeIf { it.isNotEmpty() }
        val titleHintValue = when {
            cleanTitle != null && cleanYear != null -> "$cleanTitle ($cleanYear)"
            cleanTitle != null -> cleanTitle
            else -> ""
        }
        val searchQuery = cleanTitle?.let { listOfNotNull(it, cleanYear, "2160p").joinToString(" ") }
        val quickSearchBox = if (searchQuery != null) {
            """
            <div class="quick-box">
              <div class="quick-label">Search text</div>
              <div class="quick-row">
                <input type="text" id="quick_query" value="${escapeHtml(searchQuery)}" readonly>
                <button type="button" class="copy-btn" id="copy_btn" onclick="copyQuery()">Copy</button>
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
                function markCopied() {
                  if (btn) {
                    btn.textContent = 'Copied';
                    setTimeout(function() { btn.textContent = 'Copy'; }, 1800);
                  }
                }
                if (navigator.clipboard && navigator.clipboard.writeText) {
                  navigator.clipboard.writeText(el.value).then(markCopied).catch(function() {
                    el.select(); el.setSelectionRange(0, 99999); document.execCommand('copy'); markCopied();
                  });
                } else {
                  el.select(); el.setSelectionRange(0, 99999); document.execCommand('copy'); markCopied();
                }
              }
            </script>
            """.trimIndent()
        } else ""
        return LanConnectPages.shell(
            title = "Add to Real-Debrid",
            extraCss = """
                ${LanConnectPages.NAV_BANNER_CSS}
                textarea { min-height: 96px; resize: vertical; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
                .quick-box {
                  margin-top: 16px; padding: 12px 14px; border-radius: 12px;
                  background: rgba(59,130,246,0.12); border: 1px solid rgba(59,130,246,0.35);
                }
                .quick-label { font-size: 12px; color: #93c5fd; font-weight: 600; margin-bottom: 8px; }
                .quick-row { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
                .quick-row input { flex: 1 1 160px; min-width: 0; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
                .copy-btn { margin-top: 0; width: auto; flex: 0 0 auto; white-space: nowrap; padding: 11px 16px; font-size: 14px; }
            """,
            body = """
                ${renderNav("/order")}
                <h1>Add to Real-Debrid</h1>
                <p class="sub">Paste a download link to add it to your TV.</p>
                ${bannerHtml(successMessage, errorMessage)}
                <form method="POST" action="/order">
                  <textarea name="magnet" placeholder="Paste download link here" aria-label="Download link" required></textarea>
                  <label for="title_hint">Title (optional)</label>
                  <input type="text" id="title_hint" name="title_hint" value="${escapeHtml(titleHintValue)}" placeholder="Movie or show name" autocomplete="off">
                  <button type="submit">Add to Real-Debrid</button>
                </form>
                $quickSearchBox
                <p class="hint">It will appear in Real-Debrid on your TV when ready.</p>
            """,
            tail = copyScript
        )
    }

    fun renderPlayHtml(
        successMessage: String? = null,
        errorMessage: String? = null,
        prefillQuery: String? = null
    ): String = LanConnectPages.shell(
        title = "Send to TV",
        extraCss = LanConnectPages.NAV_BANNER_CSS,
        body = """
            ${renderNav("/play")}
            <h1>Send to TV</h1>
            <p class="sub">Type a movie or show name, or paste an IMDb or TMDB link.</p>
            ${bannerHtml(successMessage, errorMessage)}
            <form method="POST" action="/play">
              <input type="text" class="big" name="query" value="${escapeHtml(prefillQuery.orEmpty())}" placeholder="Movie or show name" aria-label="Movie or show name" autocomplete="off" required>
              <button type="submit">Play on TV</button>
            </form>
        """
    )

    fun renderRemoteHtml(): String = LanConnectPages.shell(
        title = "Remote",
        extraCss = """
            ${LanConnectPages.NAV_BANNER_CSS}
            .np-box {
              padding: 16px; border-radius: 14px; margin-bottom: 14px;
              background: rgba(255,255,255,0.04); border: 1px solid rgba(255,255,255,0.10);
            }
            .np-title { font-size: 18px; font-weight: 600; color: #fff; }
            .np-sub { font-size: 13px; color: #9aa4b2; margin-top: 3px; }
            .progress-wrap { margin-top: 12px; height: 6px; border-radius: 999px; background: rgba(255,255,255,0.12); overflow: hidden; }
            .progress-fill { height: 100%; width: 0%; background: #3b82f6; border-radius: 999px; transition: width 0.4s ease; }
            .time-row { display: flex; justify-content: space-between; margin-top: 6px; font-size: 12px; color: #8b95a5; font-variant-numeric: tabular-nums; }
            .btn-row { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 10px; }
            .btn {
              flex: 1 1 0; min-width: 84px; width: auto; margin-top: 0; padding: 12px 10px;
              border: 1px solid rgba(255,255,255,0.14); border-radius: 12px;
              background: rgba(255,255,255,0.08); color: #fff; font-size: 14px; font-weight: 600;
            }
            .btn.primary { background: #3b82f6; border-color: rgba(59,130,246,0.7); }
            .btn.active-toggle { background: rgba(168,85,247,0.28); border-color: rgba(168,85,247,0.65); color: #e9d5ff; }
            .ask-row { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 12px; }
            .ask-row input { flex: 1 1 160px; min-width: 0; }
            .ask-row button { flex: 0 0 auto; width: auto; margin-top: 0; padding: 12px 18px; font-size: 15px; }
            .ai-reply {
              display: none; margin-top: 10px; padding: 12px 14px; border-radius: 12px;
              background: rgba(59,130,246,0.14); border: 1px solid rgba(59,130,246,0.35);
              color: #e2e8f0; font-size: 14px; line-height: 1.5;
            }
            .toast { min-height: 18px; margin-top: 8px; font-size: 13px; color: #7dd3fc; }
            details { margin-top: 14px; border-top: 1px solid rgba(255,255,255,0.08); padding-top: 4px; }
            .cast-list { display: flex; flex-direction: column; gap: 8px; margin-top: 8px; }
            .cast-item {
              display: flex; align-items: center; gap: 10px; padding: 9px 11px;
              border-radius: 10px; background: rgba(255,255,255,0.04); border: 1px solid rgba(255,255,255,0.08);
            }
            .cast-avatar { width: 36px; height: 36px; border-radius: 50%; object-fit: cover; background: rgba(255,255,255,0.10); flex-shrink: 0; }
            .cast-name { font-size: 14px; font-weight: 600; color: #f2f5fa; }
            .cast-role { font-size: 12px; color: #9aa4b2; }
        """,
        body = """
            ${renderNav("/remote")}
            <h1>Remote</h1>
            <p class="sub">Control what is playing on your TV.</p>

            <div class="np-box">
              <div class="np-title" id="np_title">Nothing playing on TV</div>
              <div class="np-sub" id="np_sub">Start a movie or episode on your TV</div>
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
              <button type="button" class="btn" onclick="sendCmd('what_said')">What did they say?</button>
              <button type="button" class="btn" id="btn_night" onclick="sendCmd('night_mode')">Night mode</button>
            </div>
            <div class="toast" id="cmd_toast"></div>

            <form class="ask-row" onsubmit="askAi(event)">
              <input type="text" id="ai_input" placeholder="Ask about this movie" aria-label="Ask about this movie" autocomplete="off">
              <button type="submit">Ask</button>
            </form>
            <div class="ai-reply" id="ai_reply"></div>

            <details>
              <summary>Watch with a friend</summary>
              <p class="sub" id="wp_status">Watch together from another home.</p>
              <div class="ask-row">
                <input type="text" id="wp_code" placeholder="Room code" aria-label="Room code" autocomplete="off">
                <button type="button" onclick="wpCmd('join')">Join</button>
              </div>
              <div class="btn-row">
                <button type="button" class="btn primary" onclick="wpCmd('host')">Start room</button>
                <button type="button" class="btn" onclick="wpCmd('leave')">Leave</button>
              </div>
            </details>

            <details>
              <summary>Cast</summary>
              <div class="cast-list" id="cast_list">
                <div class="sub">No cast info yet.</div>
              </div>
            </details>
        """,
        tail = """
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
                return String(str || '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
              }
              function sendCmd(cmd, value) {
                var body = 'cmd=' + encodeURIComponent(cmd);
                if (value !== undefined && value !== null) body += '&value=' + encodeURIComponent(value);
                return fetch('/api/remote-cmd', {
                  method: 'POST',
                  headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
                  body: body
                })
                .then(function(r) { return r.json(); })
                .then(function(data) {
                  var toast = document.getElementById('cmd_toast');
                  if (toast) toast.textContent = data.message || (data.ok ? 'Sent' : 'That did not work. Try again.');
                  pollNowPlaying();
                  return data;
                })
                .catch(function() {
                  var toast = document.getElementById('cmd_toast');
                  if (toast) toast.textContent = 'Could not reach the TV. Try again.';
                });
              }
              function askAi(e) {
                e.preventDefault();
                var input = document.getElementById('ai_input');
                var reply = document.getElementById('ai_reply');
                var q = (input ? input.value : '').trim();
                if (!q) return;
                if (reply) { reply.style.display = 'block'; reply.textContent = 'Thinking...'; }
                sendCmd('ask_ai', q).then(function(data) {
                  if (reply && data) { reply.style.display = 'block'; reply.textContent = data.message || 'No answer. Try again.'; }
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
                      if (subEl) subEl.textContent = 'Start a movie or episode on your TV';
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
                  if (el) el.textContent = d.active ? ('Room code: ' + d.roomCode + ' — share with your friend') : (d.message || 'Not in a room');
                  if (d.active && document.getElementById('wp_code')) document.getElementById('wp_code').value = d.roomCode;
                });
              }
              fetch('/api/watch-party').then(function(r){ return r.json(); }).then(function(d){
                var el = document.getElementById('wp_status');
                if (el && d.active) {
                  el.textContent = 'Room code: ' + d.roomCode + ' — share with your friend';
                  if (document.getElementById('wp_code')) document.getElementById('wp_code').value = d.roomCode;
                }
              }).catch(function(){});
              pollNowPlaying();
              setInterval(pollNowPlaying, 2000);
            </script>
        """.trimIndent()
    )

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
              <a href="/order"$orderClass>Add link</a>
              <a href="/diagnostics"$diagClass>Logs</a>
            </div>
        """.trimIndent()
    }

    /** Page shown when /save is refused (stale form, unknown/duplicate entry, placeholder value). */
    fun renderSaveRejectedHtml(message: String): String {
        if (message == LanConfigServer.SPENT_LINK_MESSAGE) return LanConnectPages.renderSpentHtml()
        return LanConnectPages.shell(
            title = "Not saved",
            extraCss = LanConnectPages.NAV_BANNER_CSS,
            body = """
                <h1>Not saved</h1>
                <p class="sub">${escapeHtml(message)}</p>
                <p class="more"><a href="/more">Reload setup page</a></p>
            """
        )
    }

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
