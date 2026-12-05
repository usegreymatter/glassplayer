package com.glassplayer.tv.hub.data

import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight ServerSocket HTTP server on port 8765 so the user can scan a QR code on their TV
 * and paste Real-Debrid API Key, OpenAI, TMDB, SubDL, OpenSubtitles, Trakt, and Addon URLs from a phone on the same Wi-Fi.
 */
class LanConfigServer(
    private val keyStore: CredentialStore,
    private val port: Int = DEFAULT_PORT,
    private val onOrderMagnet: (suspend (magnet: String, titleHint: String?) -> Result<String>)? = null,
    private val onConfigSaved: ((HubCredentials) -> Unit)? = null,
    private val onRemotePlayRequest: (suspend (query: String) -> Result<String>)? = null
) {
    private val running = AtomicBoolean(false)
    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var acceptThread: Thread? = null
    @Volatile
    private var clientExecutor: ExecutorService? = null

    val isRunning: Boolean get() = running.get()
    val boundPort: Int get() = serverSocket?.localPort ?: port

    fun localUrl(): String {
        val ip = findLocalIpv4Address() ?: "127.0.0.1"
        return "http://$ip:$boundPort"
    }

    @Synchronized
    fun start(): String {
        if (running.get()) return localUrl()
        val candidatePorts = if (port > 0) {
            listOf(port, port + 1, port + 2, port + 3, 0)
        } else {
            listOf(0)
        }
        var boundSocket: ServerSocket? = null
        var lastBindError: Throwable? = null
        for (candidate in candidatePorts) {
            val s = ServerSocket()
            try {
                s.reuseAddress = true
                s.bind(InetSocketAddress(candidate))
                boundSocket = s
                break
            } catch (e: java.net.BindException) {
                lastBindError = e
                runCatching { s.close() }
            } catch (t: Throwable) {
                runCatching { s.close() }
                throw t
            }
        }
        val socket = boundSocket ?: throw (lastBindError ?: java.net.BindException("Unable to bind LAN server"))
        val executor = Executors.newFixedThreadPool(MAX_CLIENT_THREADS) { runnable ->
            Thread(runnable, "GlassPlayer-LanClient").apply { isDaemon = true }
        }
        serverSocket = socket
        clientExecutor = executor
        running.set(true)
        acceptThread = Thread({
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (_: Throwable) {
                    break
                }
                try {
                    executor.execute { handleClient(client) }
                } catch (_: Throwable) {
                    runCatching { client.close() }
                }
            }
        }, "GlassPlayer-LanConfigServer").apply {
            isDaemon = true
            start()
        }
        return localUrl()
    }

    @Synchronized
    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        runCatching { clientExecutor?.shutdownNow() }
        serverSocket = null
        clientExecutor = null
        acceptThread = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 10_000
            val output = try {
                client.getOutputStream()
            } catch (_: Throwable) {
                return
            }
            try {
                val input = BufferedInputStream(client.getInputStream())

                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) {
                    writeResponse(output, 400, "Bad Request", "text/plain; charset=utf-8", "Bad Request")
                    return
                }
                val method = parts[0].uppercase()
                val rawTarget = parts[1]
                val path = rawTarget.substringBefore('?')
                val queryString = rawTarget.substringAfter('?', "")

                val headers = LinkedHashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        headers[line.substring(0, colon).trim().lowercase()] =
                            line.substring(colon + 1).trim()
                    }
                }

                when {
                    method == "GET" && path == "/health" -> {
                        writeResponse(output, 200, "OK", "application/json; charset=utf-8", """{"status":"ok"}""")
                    }
                    method == "GET" && (path == "/" || path == "/index.html") -> {
                        writeResponse(output, 200, "OK", "text/html; charset=utf-8", renderFormHtml(saved = false))
                    }
                    method == "POST" && path == "/save" -> {
                        val body = readBody(input, headers)
                        val params = parseFormUrlEncoded(body)

                        val scraperUrls = if (params.containsKey("scraper_urls")) {
                            params["scraper_urls"]
                                .orEmpty()
                                .split('\n', '\r', ',')
                                .map { StreamScraperClient.normalizeBaseUrl(it) }
                                .filter { it.startsWith("http://") || it.startsWith("https://") }
                                .distinct()
                        } else {
                            null
                        }

                        params["rd_api_key"]?.trim()?.takeIf { it.isNotEmpty() }?.let { rdKey ->
                            keyStore.setRdApiKey(rdKey)
                        }
                        params["rd_backup_api_key"]?.trim()?.takeIf { it.isNotEmpty() }?.let { backupKey ->
                            keyStore.setBackupRdApiKey(backupKey)
                        }

                        keyStore.updateFromLanConfig(
                            openAiKey = params["openai_key"],
                            tmdbKey = params["tmdb_key"],
                            subdlKey = params["subdl_key"],
                            openSubtitlesKey = params["opensubtitles_key"],
                            scraperUrls = scraperUrls,
                            watchRegion = params["watch_region"]
                        )
                        val dvPresent = params.containsKey("tv_supports_dv_present") || params.containsKey("tv_supports_dv")
                        val tvSupportsDv = if (dvPresent) {
                            val raw = params["tv_supports_dv"]?.lowercase()
                            raw == "1" || raw == "true" || raw == "on"
                        } else null

                        keyStore.updateExtendedLanConfig(
                            traktClientId = params["trakt_client_id"],
                            traktClientSecret = params["trakt_client_secret"],
                            preferredSubtitleLang = params["preferred_sub_lang"],
                            tvSupportsDolbyVision = tvSupportsDv
                        )
                        val updated = keyStore.getCredentials()
                        onConfigSaved?.invoke(updated)
                        writeResponse(output, 200, "OK", "text/html; charset=utf-8", renderFormHtml(saved = true))
                    }
                    method == "GET" && path == "/order" -> {
                        val queryParams = parseFormUrlEncoded(queryString)
                        val prefillTitle = queryParams["title"]?.trim()?.takeIf { it.isNotEmpty() }
                        val prefillYear = queryParams["year"]?.trim()?.takeIf { it.isNotEmpty() }
                        writeResponse(
                            output,
                            200,
                            "OK",
                            "text/html; charset=utf-8",
                            renderOrderHtml(prefillTitle = prefillTitle, prefillYear = prefillYear)
                        )
                    }
                    method == "POST" && path == "/order" -> {
                        val body = readBody(input, headers)
                        val params = parseFormUrlEncoded(body)
                        val magnet = params["magnet"]?.trim().orEmpty()
                        val titleHint = params["title_hint"]?.trim()?.takeIf { it.isNotEmpty() }

                        val orderCallback = onOrderMagnet
                        val (okMsg, errMsg) = when {
                            magnet.isEmpty() -> null to "Please paste a magnet link or 40-char infoHash."
                            orderCallback == null -> null to "Real-Debrid ordering is not active on this TV right now."
                            else -> {
                                val res = runCatching { runBlocking { orderCallback.invoke(magnet, titleHint) } }
                                    .getOrElse { Result.failure(it) }
                                res.fold(
                                    onSuccess = { msg -> msg.ifBlank { "Queued on Real-Debrid." } to null },
                                    onFailure = { err -> null to (err.message ?: "Failed to queue magnet on Real-Debrid.") }
                                )
                            }
                        }
                        val statusCode = if (errMsg == null) 200 else 400
                        val statusText = if (errMsg == null) "OK" else "Bad Request"
                        writeResponse(
                            output,
                            statusCode,
                            statusText,
                            "text/html; charset=utf-8",
                            renderOrderHtml(successMessage = okMsg, errorMessage = errMsg)
                        )
                    }
                    method == "GET" && path == "/play" -> {
                        val queryParams = parseFormUrlEncoded(queryString)
                        val prefillQuery = queryParams["q"]?.trim()?.takeIf { it.isNotEmpty() }
                            ?: queryParams["query"]?.trim()?.takeIf { it.isNotEmpty() }
                        writeResponse(
                            output,
                            200,
                            "OK",
                            "text/html; charset=utf-8",
                            renderPlayHtml(prefillQuery = prefillQuery)
                        )
                    }
                    method == "POST" && path == "/play" -> {
                        val body = readBody(input, headers)
                        val params = parseFormUrlEncoded(body)
                        val query = params["query"]?.trim().orEmpty()

                        val playCallback = onRemotePlayRequest
                        val (okMsg, errMsg) = when {
                            query.isEmpty() -> null to "Please enter a movie/show name or paste an IMDb / TMDB link."
                            playCallback == null -> null to "Send to TV is not active on this TV right now."
                            else -> {
                                val res = runCatching { runBlocking { playCallback.invoke(query) } }
                                    .getOrElse { Result.failure(it) }
                                res.fold(
                                    onSuccess = { msg -> msg.ifBlank { "Sent to GlassPlayer TV." } to null },
                                    onFailure = { err -> null to (err.message ?: "Could not open on TV.") }
                                )
                            }
                        }
                        val statusCode = if (errMsg == null) 200 else 400
                        val statusText = if (errMsg == null) "OK" else "Bad Request"
                        writeResponse(
                            output,
                            statusCode,
                            statusText,
                            "text/html; charset=utf-8",
                            renderPlayHtml(successMessage = okMsg, errorMessage = errMsg)
                        )
                    }
                    else -> {
                        writeResponse(output, 404, "Not Found", "text/plain; charset=utf-8", "Not Found")
                    }
                }
            } catch (_: Throwable) {
                runCatching {
                    writeResponse(output, 400, "Bad Request", "text/plain; charset=utf-8", "Bad Request")
                }
            }
        }
    }

    private fun readBody(input: BufferedInputStream, headers: Map<String, String>): String {
        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
        val bodyBytes = ByteArray(contentLength)
        var read = 0
        while (read < contentLength) {
            val n = input.read(bodyBytes, read, contentLength - read)
            if (n <= 0) break
            read += n
        }
        return String(bodyBytes, 0, read, StandardCharsets.UTF_8)
    }

    private fun renderFormHtml(saved: Boolean): String {
        val creds = keyStore.getCredentials()
        val scraperValue = escapeHtml(creds.scraperBaseUrls.joinToString("\n"))
        val regionValue = escapeHtml(creds.watchRegion)
        val currentSubLang = creds.preferredSubtitleLang.lowercase()
        val dvChecked = if (creds.tvSupportsDolbyVision) " checked" else ""
        val banner = if (saved) {
            """<div class="banner">Saved to GlassPlayer TV. You can return to your TV now.</div>"""
        } else ""
        val subOptions = SUPPORTED_SUB_LANGS.joinToString("\n") { (code, label) ->
            val sel = if (code == currentSubLang) " selected" else ""
            """<option value="$code"$sel>${escapeHtml(label)} ($code)</option>"""
        }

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
                <p class="sub">Paste your keys below. Blank fields keep their existing saved values.</p>
                $banner
                <form method="POST" action="/save">
                  <div class="rd-box">
                    <label>Real-Debrid API Key (Direct Paste) <span class="status">${statusLabel(creds.rdAccessToken)}</span></label>
                    <input type="password" name="rd_api_key" placeholder="Paste private API token from real-debrid.com/apitoken" autocomplete="off">
                    <div class="field-hint">All profiles on your home Wi-Fi can share one key. Just don't stream from two different networks (like home Wi-Fi + cellular/VPN) at the same time.</div>

                    <label style="margin-top:14px;">Backup Real-Debrid API Key (Optional Failover) <span class="status">${statusLabel(keyStore.getBackupRdApiKey())}</span></label>
                    <input type="password" name="rd_backup_api_key" placeholder="Optional backup API token for automatic failover" autocomplete="off">
                    <div class="field-hint">Used automatically if the main key hits a 2-network conflict or expires.</div>
                  </div>

                  <label>OpenAI API Key <span class="status">${statusLabel(creds.openAiApiKey)}</span></label>
                  <input type="password" name="openai_key" placeholder="sk-..." autocomplete="off">

                  <label>TMDB API Key or Read Token <span class="status">${statusLabel(creds.tmdbApiKey)}</span></label>
                  <input type="password" name="tmdb_key" placeholder="TMDB v3 key or v4 Bearer token" autocomplete="off">

                  <label>SubDL API Key <span class="status">${statusLabel(creds.subdlApiKey)}</span></label>
                  <input type="password" name="subdl_key" placeholder="SubDL API key" autocomplete="off">

                  <label>OpenSubtitles API Key (Optional Fallback) <span class="status">${statusLabel(creds.openSubtitlesApiKey)}</span></label>
                  <input type="password" name="opensubtitles_key" placeholder="OpenSubtitles API key" autocomplete="off">

                  <label>Trakt Client ID (Optional Sync) <span class="status">${statusLabel(creds.traktClientId)}</span></label>
                  <input type="password" name="trakt_client_id" placeholder="Trakt OAuth Client ID" autocomplete="off">

                  <label>Trakt Client Secret (Optional Sync) <span class="status">${statusLabel(creds.traktClientSecret)}</span></label>
                  <input type="password" name="trakt_client_secret" placeholder="Trakt OAuth Client Secret" autocomplete="off">

                  <label>Addon Base URLs (one per line — leave blank to clear)</label>
                  <textarea name="scraper_urls" placeholder="https://your-addon.example.com">$scraperValue</textarea>

                  <label>Watch Region (2-letter ISO code)</label>
                  <input type="text" name="watch_region" value="$regionValue" maxlength="2" placeholder="US">

                  <label>Preferred Subtitle Language</label>
                  <select name="preferred_sub_lang">
                    $subOptions
                  </select>

                  <input type="hidden" name="tv_supports_dv_present" value="1">
                  <div class="check-row">
                    <input type="checkbox" id="tv_supports_dv" name="tv_supports_dv" value="1"$dvChecked>
                    <label for="tv_supports_dv">TV supports Dolby Vision (uncheck for Samsung HDR10+ TVs)</label>
                  </div>

                  <button type="submit">Save to TV</button>
                </form>
                <p class="hint">Keys are encrypted locally on your TV using Android Keystore AES-GCM.</p>
              </div>
            </body>
            </html>
        """.trimIndent()
    }

    private fun renderOrderHtml(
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
            </body>
            </html>
        """.trimIndent()
    }

    private fun renderPlayHtml(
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
            </body>
            </html>
        """.trimIndent()
    }

    private fun renderNav(activePath: String): String {
        val setupClass = if (activePath == "/") """ class="active"""" else ""
        val playClass = if (activePath == "/play") """ class="active"""" else ""
        val orderClass = if (activePath == "/order") """ class="active"""" else ""
        return """
            <div class="nav">
              <a href="/"$setupClass>Setup</a>
              <a href="/play"$playClass>Send to TV</a>
              <a href="/order"$orderClass>Order Magnet</a>
            </div>
        """.trimIndent()
    }

    private fun statusLabel(secret: String?): String =
        if (secret.isNullOrBlank()) "Not set" else "Saved (••••${secret.takeLast(4)})"

    private fun writeResponse(
        output: OutputStream,
        statusCode: Int,
        statusText: String,
        contentType: String,
        body: String
    ) {
        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(statusText).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(header.toByteArray(StandardCharsets.US_ASCII))
        output.write(bodyBytes)
        output.flush()
    }

    private fun readLine(input: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (buf.size() == 0) null else buf.toString(StandardCharsets.UTF_8.name())
            }
            if (b == '\n'.code) {
                val bytes = buf.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, StandardCharsets.UTF_8)
            }
            if (buf.size() >= MAX_LINE_BYTES) {
                return null
            }
            buf.write(b)
            prev = b
        }
    }

    companion object {
        const val DEFAULT_PORT = 8765
        private const val MAX_BODY_BYTES = 64 * 1024
        private const val MAX_LINE_BYTES = 8 * 1024
        private const val MAX_CLIENT_THREADS = 8

        val SUPPORTED_SUB_LANGS: List<Pair<String, String>> = listOf(
            "en" to "English",
            "ar" to "Arabic",
            "es" to "Spanish",
            "fr" to "French",
            "de" to "German",
            "pt" to "Portuguese",
            "it" to "Italian",
            "ja" to "Japanese",
            "ko" to "Korean"
        )

        fun parseFormUrlEncoded(body: String): Map<String, String> {
            if (body.isBlank()) return emptyMap()
            val result = LinkedHashMap<String, String>()
            for (pair in body.split('&')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val rawKey = pair.substring(0, eq)
                val rawValue = pair.substring(eq + 1)
                val key = runCatching { URLDecoder.decode(rawKey, "UTF-8") }.getOrElse { rawKey }
                val value = runCatching { URLDecoder.decode(rawValue, "UTF-8") }.getOrElse { rawValue }
                result[key] = value
            }
            return result
        }

        fun findLocalIpv4Address(): String? {
            return runCatching {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
                var fallback: String? = null
                while (interfaces.hasMoreElements()) {
                    val nif = interfaces.nextElement()
                    if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                    val addrs = nif.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val host = addr.hostAddress ?: continue
                            if (host.startsWith("192.168.") || host.startsWith("10.")) {
                                return host
                            }
                            if (fallback == null) fallback = host
                        }
                    }
                }
                fallback
            }.getOrNull()
        }

        private fun escapeHtml(raw: String): String =
            raw.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
    }
}
