package com.glassplayer.tv.hub.data

/**
 * Backup/restore and flight-recorder controls of the "More options" page. They sit inside the /save
 * form, so none of their inputs has a `name` and every button is `type="button"`.
 */
internal object LanBackupPanels {

    val PANELS = """
        <p class="hint">Export your addons &amp; preferences to set up a 2nd TV in 10 seconds.</p>
        <div class="check-row">
          <input type="checkbox" id="backup_include_keys">
          <label for="backup_include_keys">Include API keys (only for your own 2nd TV)</label>
        </div>
        <div class="panel-buttons">
          <button type="button" onclick="downloadBackup()">Download Backup</button>
          <button type="button" onclick="document.getElementById('backup_file').click()">Restore Backup</button>
        </div>
        <input type="file" id="backup_file" accept=".json,application/json" style="display:none" onchange="restoreBackup(this)">
        <div id="backup_status" class="hint"></div>
        <p class="hint">View or download the last 250 playback, add-on &amp; subtitle events. 100% local on your TV — all API keys and private URLs are automatically redacted.</p>
        <div class="panel-buttons">
          <a href="/diagnostics">Open Live Log</a>
          <button type="button" onclick="downloadDiagnostics()">Download Log (.txt)</button>
        </div>
        <div id="diag_status" class="hint"></div>
    """.trimIndent()

    val SCRIPT = """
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
            var request = wantKeys
              ? fetch('/api/export-setup/request', { method: 'POST', headers: code ? { 'X-GlassPlayer-Export-Confirm': code } : {} })
              : fetch('/api/export-setup');
            request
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
                // No reload: the restore used up this setup link, and the form here is stale.
                st.textContent = j.message || (j.ok ? 'Restored!' : 'Failed.');
              })
              .catch(function() { st.textContent = 'Restore failed. Scan the TV QR code first.'; });
          }
        </script>
    """.trimIndent()
}
