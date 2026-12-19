package com.glassplayer.tv.hub.data

/** GET /pick and /diagnostics. Split out of LanConfigHtmlPages.kt to keep that file small. */

internal fun LanConfigHtmlPages.renderMovieNightPickerHtml(): String {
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

internal fun LanConfigHtmlPages.renderDiagnosticsHtml(): String {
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
