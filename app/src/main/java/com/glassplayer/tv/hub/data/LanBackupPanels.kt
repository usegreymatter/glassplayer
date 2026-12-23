package com.glassplayer.tv.hub.data

/**
 * Backup/restore and flight-recorder controls of the "More options" page. They sit inside the /save
 * form, so none of their inputs has a `name` and every button is `type="button"`.
 */
internal object LanBackupPanels {

    val PANELS = """
        <p class="hint">Save your setup to use on a second TV.</p>
        <div class="check-row">
          <input type="checkbox" id="backup_include_keys">
          <label for="backup_include_keys">Include keys (only for your own second TV)</label>
        </div>
        <div class="panel-buttons">
          <button type="button" onclick="downloadBackup()">Download Backup</button>
          <button type="button" onclick="document.getElementById('backup_file').click()">Restore Backup</button>
        </div>
        <input type="file" id="backup_file" accept=".json,application/json" style="display:none" onchange="restoreBackup(this)">
        <div id="backup_status" class="hint"></div>
        <!--activity-log-->
        <p class="hint">See what happened recently on your TV. The log stays on the TV, with keys and private links hidden.</p>
        <div class="panel-buttons">
          <a href="/diagnostics">Open activity log</a>
          <button type="button" onclick="downloadDiagnostics()">Download log (.txt)</button>
        </div>
        <div id="diag_status" class="hint"></div>
        <!--/activity-log-->
    """.trimIndent()

    private val LOG_ENTRY_POINTS =
        Regex("(?s)<!--activity-log-->.*?<!--/activity-log-->|<a href=\"/diagnostics\"[^>]*>Logs</a>")

    /** The same page without the log section and the "Logs" navigation link. */
    fun withoutLogs(html: String): String = html.replace(LOG_ENTRY_POINTS, "")

    val SCRIPT = """
        <script>
          function downloadDiagnostics() {
            var st = document.getElementById('diag_status');
            fetch('/api/diagnostics.txt')
              .then(function(r) { if (!r.ok) throw new Error('Scan the code on your TV first.'); return r.text(); })
              .then(function(txt) {
                var a = document.createElement('a');
                a.href = 'data:text/plain;charset=utf-8,' + encodeURIComponent(txt);
                a.download = 'glassplayer-flight-log.txt';
                a.click();
                st.textContent = 'Log downloaded.';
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
              .then(function(r) { if (!r.ok) throw new Error('Scan the code on your TV first.'); return r.text(); })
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
                st.textContent = j.message || (j.ok ? 'Restored.' : 'Could not restore. Try again.');
              })
              .catch(function() { st.textContent = 'Could not restore. Scan the code on your TV again.'; });
          }
        </script>
    """.trimIndent()
}
