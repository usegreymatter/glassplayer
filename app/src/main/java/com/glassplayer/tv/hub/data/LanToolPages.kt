package com.glassplayer.tv.hub.data

/** GET /pick and /diagnostics. Split out of LanConfigHtmlPages.kt to keep that file small. */

internal fun LanConfigHtmlPages.renderMovieNightPickerHtml(): String = LanConnectPages.shell(
    title = "Movie Night",
    extraCss = """
        ${LanConnectPages.NAV_BANNER_CSS}
        .poster { width: 100%; max-width: 100%; aspect-ratio: 2/3; object-fit: cover; border-radius: 14px; background: rgba(255,255,255,0.06); }
        .title { font-size: 20px; font-weight: 700; margin: 14px 0 4px; }
        .meta { font-size: 13px; color: #9aa4b2; margin-bottom: 10px; }
        .overview { font-size: 14px; color: #d0d0d6; line-height: 1.5; margin-bottom: 16px; }
        .actions { display: flex; flex-wrap: wrap; gap: 10px; }
        .actions button { flex: 1 1 120px; width: auto; margin-top: 0; border-radius: 12px; }
        .btn-no { background: rgba(255,255,255,0.08); border: 1px solid rgba(255,255,255,0.14); color: #fff; }
        .btn-yes { background: #3b82f6; color: #fff; }
        .match-box { text-align: center; padding: 16px 4px; }
        .match-title { font-size: 22px; font-weight: 700; margin: 10px 0 16px; color: #7ce8a8; }
    """,
    body = """
        ${renderNav("/pick")}
        <h1>Movie Night</h1>
        <div id="stage"><p class="sub">Loading movies...</p></div>
    """,
    tail = """
        <script>
          var voterId = localStorage.getItem('gp_voter') || ('v_' + Math.random().toString(36).slice(2, 10));
          localStorage.setItem('gp_voter', voterId);
          var deck = [], idx = 0, matchedId = null, matchedTitle = '';

          function esc(s) { return String(s || '').replace(/[&<>"']/g, function(c) { return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]; }); }

          function render() {
            var el = document.getElementById('stage');
            if (matchedId) {
              el.innerHTML = '<div class="match-box"><div>It\'s a match</div><div class="match-title">' + esc(matchedTitle) + '</div>' +
                '<div class="actions"><button type="button" class="btn-yes" onclick="playMatched()">Play on TV</button>' +
                '<button type="button" class="btn-no" onclick="resetDeck()">New round</button></div></div>';
              return;
            }
            if (!deck.length) { el.innerHTML = '<p class="meta">Open GlassPlayer on your TV first to load movies.</p>'; return; }
            if (idx >= deck.length) { el.innerHTML = '<div class="match-box"><p class="meta">No more movies — waiting for a match.</p><button type="button" class="btn-no" onclick="resetDeck()">Start over</button></div>'; return; }
            var m = deck[idx];
            el.innerHTML = (m.posterUrl ? '<img class="poster" src="' + esc(m.posterUrl) + '" alt="">' : '') +
              '<div class="title">' + esc(m.title) + '</div>' +
              '<div class="meta">' + (m.year || '') + (m.rating ? ' · ★ ' + Number(m.rating).toFixed(1) : '') + ' · ' + (idx + 1) + '/' + deck.length + '</div>' +
              '<div class="overview">' + esc(m.overview) + '</div>' +
              '<div class="actions"><button type="button" class="btn-no" onclick="vote(false)">Skip</button><button type="button" class="btn-yes" onclick="vote(true)">Watch</button></div>';
          }

          function loadCatalog() {
            fetch('/api/pick-catalog').then(function(r){ return r.json().then(function(d){
              if (!r.ok) { document.getElementById('stage').innerHTML = '<p class="meta">' + esc(d.message) + '</p>'; return; }
              deck = d.items || [];
              matchedId = d.matchedId || null;
              matchedTitle = d.matchedTitle || '';
              render();
            }); });
          }

          // Success only when both the status and the TV's own flag say it was accepted.
          function send(url, payload) {
            return fetch(url, { method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify(payload) })
              .then(function(r){ return r.json().then(function(d){
                if (!r.ok || !d.ok) { alert(d.message || 'That did not work. Try again.'); return null; }
                return d;
              }); })
              .catch(function(){ alert('Could not reach the TV. Try again.'); return null; });
          }

          function vote(liked) {
            var m = deck[idx]; if (!m) return;
            send('/api/pick-vote', { voterId: voterId, tmdbId: m.tmdbId, liked: liked }).then(function(d){
              if (!d) return;
              if (d.matched) { matchedId = d.matchedId; matchedTitle = d.matchedTitle; }
              else { idx++; }
              render();
            });
          }

          function playMatched() {
            send('/api/pick-play', { tmdbId: matchedId }).then(function(d){ if (d) alert('Starting on your TV.'); });
          }

          function resetDeck() {
            send('/api/pick-vote', { reset: true }).then(function(d){ if (!d) return; idx = 0; matchedId = null; matchedTitle = ''; loadCatalog(); });
          }

          loadCatalog();
          setInterval(function(){ if (!matchedId) fetch('/api/pick-catalog').then(function(r){ return r.json(); }).then(function(d){ if (d.matchedId) { matchedId = d.matchedId; matchedTitle = d.matchedTitle; render(); } }); }, 3000);
        </script>
    """.trimIndent()
)

internal fun LanConfigHtmlPages.renderDiagnosticsHtml(): String = LanConnectPages.shell(
    title = "TV Log",
    extraCss = """
        ${LanConnectPages.NAV_BANNER_CSS}
        .card { max-width: 680px; }
        .pills { display: flex; gap: 8px; flex-wrap: wrap; margin-bottom: 14px; font-size: 12px; }
        .pill { padding: 5px 10px; border-radius: 999px; background: rgba(255,255,255,0.08); color: #d6deeb; }
        .pill.ok { background: rgba(52,199,89,0.18); color: #86efac; }
        .pill.warn { background: rgba(245,158,11,0.18); color: #fde68a; }
        .pill.err { background: rgba(239,68,68,0.18); color: #fecaca; }
        .actions { display: flex; gap: 8px; flex-wrap: wrap; margin-bottom: 14px; }
        .btn {
          flex: 1 1 120px; width: auto; margin-top: 0; padding: 11px 12px;
          border: 1px solid rgba(255,255,255,0.14); border-radius: 11px;
          background: rgba(255,255,255,0.08); color: #fff; font-size: 14px; font-weight: 600;
        }
        .btn.primary { background: #3b82f6; border-color: rgba(59,130,246,0.7); }
        pre {
          margin: 0; padding: 14px; border-radius: 12px; max-width: 100%;
          background: rgba(0,0,0,0.45); border: 1px solid rgba(255,255,255,0.10);
          font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
          font-size: 12px; line-height: 1.5; color: #dce4f0;
          max-height: 55vh; overflow: auto; white-space: pre-wrap; overflow-wrap: anywhere; word-break: break-word;
        }
        .toast { min-height: 18px; margin-top: 8px; font-size: 13px; color: #7dd3fc; }
    """,
    body = """
        ${renderNav("/diagnostics")}
        <h1>TV Log</h1>
        <p class="sub">Recent TV activity. Private keys and links are hidden.</p>
        <div class="pills" id="diag_pills">
          <span class="pill">Loading...</span>
        </div>
        <div class="actions">
          <button type="button" class="btn primary" onclick="downloadLog()">Download .txt</button>
          <button type="button" class="btn" onclick="copyLog()">Copy</button>
          <button type="button" class="btn" onclick="refreshLog()">Refresh</button>
          <button type="button" class="btn" onclick="clearLog()">Clear</button>
        </div>
        <pre id="diag_log">Loading log...</pre>
        <div class="toast" id="diag_toast"></div>
    """,
    tail = """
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
              if (meta.lastEngine) pills.push('<span class="pill ok">Player: ' + meta.lastEngine + '</span>');
              if (meta.lastTtffMs !== null && meta.lastTtffMs !== undefined) pills.push('<span class="pill ok">Last start: ' + meta.lastTtffMs + ' ms</span>');
              if (meta.warnCount > 0) pills.push('<span class="pill warn">Warnings: ' + meta.warnCount + '</span>');
              if (meta.errorCount > 0) pills.push('<span class="pill err">Errors: ' + meta.errorCount + '</span>');
              if (meta.crashCount > 0) pills.push('<span class="pill err">Crashes: ' + meta.crashCount + '</span>');
              document.getElementById('diag_pills').innerHTML = pills.join('');
            }).catch(function() {
              toast('Could not load log. Scan the code on your TV again.');
            });
          }
          function downloadLog() {
            if (!latestText) return;
            var a = document.createElement('a');
            a.href = 'data:text/plain;charset=utf-8,' + encodeURIComponent(latestText);
            a.download = 'glassplayer-flight-log.txt';
            a.click();
            toast('Log downloaded.');
          }
          function copyLog() {
            if (!latestText) return;
            if (navigator.clipboard && navigator.clipboard.writeText) {
              navigator.clipboard.writeText(latestText).then(function(){ toast('Copied.'); });
            } else {
              toast('Use Download .txt on this browser.');
            }
          }
          function clearLog() {
            fetch('/api/diagnostics/clear', { method: 'POST' })
              .then(function(r){ return r.json(); })
              .then(function(){ toast('Log cleared.'); refreshLog(); })
              .catch(function(){ toast('Could not clear the log. Try again.'); });
          }
          refreshLog();
        </script>
    """.trimIndent()
)
