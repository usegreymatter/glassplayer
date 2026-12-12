package com.glassplayer.tv.hub.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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
    private val onRemotePlayRequest: (suspend (query: String) -> Result<String>)? = null,
    private val nowPlayingProvider: (() -> NowPlayingSnapshot?)? = null,
    private val onRemoteCommand: (suspend (cmd: String, value: String?) -> Result<String>)? = null,
    private val pickCatalogProvider: (() -> List<MediaItemMeta>)? = null,
    private val onPickPlayOnTv: ((MediaItemMeta) -> Unit)? = null,
    private val watchPartyStatusProvider: (() -> WatchPartyState)? = null,
    private val onWatchPartyCommand: ((action: String, roomCode: String?) -> Result<String>)? = null,
    private val requireSessionToken: Boolean = true,
    private val familySkipListUrlProvider: (() -> String)? = null,
    private val onSaveFamilySkipListUrl: ((String) -> Unit)? = null
) {
    val sessionToken: String = run {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        bytes.joinToString("") { "%02x".format(it) }
    }
    private val pickVotes = ConcurrentHashMap<Int, MutableSet<String>>()
    @Volatile
    private var pickMatchedId: Int? = null
    private val running = AtomicBoolean(false)
    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var acceptThread: Thread? = null
    @Volatile
    private var clientExecutor: ExecutorService? = null
    @Volatile
    private var cachedLocalIps: Set<String> = emptySet()
    @Volatile
    private var cachedLocalIpsAtMs: Long = 0L
    @Volatile
    private var inMemoryFamilySkipListUrl: String = ""

    private fun currentFamilySkipListUrl(): String {
        val provider = familySkipListUrlProvider ?: sharedFamilySkipListUrlProvider
        return runCatching { provider?.invoke() }.getOrNull()?.trim() ?: inMemoryFamilySkipListUrl
    }

    private fun saveFamilySkipListUrl(url: String) {
        inMemoryFamilySkipListUrl = url
        val writer = onSaveFamilySkipListUrl ?: sharedOnSaveFamilySkipListUrl
        runCatching { writer?.invoke(url) }
        _familySkipListUpdateTick.value = _familySkipListUpdateTick.value + 1L
    }

    val isRunning: Boolean get() = running.get()
    val boundPort: Int get() = serverSocket?.localPort ?: port

    fun localUrl(): String {
        val ip = findLocalIpv4Address() ?: "127.0.0.1"
        return if (requireSessionToken) {
            "http://$ip:$boundPort/?token=$sessionToken"
        } else {
            "http://$ip:$boundPort"
        }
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
        cachedLocalIps = findAllLocalIpv4Addresses()
        cachedLocalIpsAtMs = System.currentTimeMillis()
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
            val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(REQUEST_DEADLINE_MS)
            client.soTimeout = REQUEST_DEADLINE_MS.toInt()
            val output = try {
                client.getOutputStream()
            } catch (_: Throwable) {
                return
            }
            try {
                val input = BufferedInputStream(client.getInputStream())

                val requestLine = readLine(input, deadlineNs) ?: return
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
                var headerCount = 0
                while (true) {
                    checkDeadline(deadlineNs)
                    val line = readLine(input, deadlineNs) ?: break
                    if (line.isEmpty()) break
                    headerCount++
                    if (headerCount > MAX_HEADERS) {
                        writeResponse(
                            output,
                            431,
                            "Request Header Fields Too Large",
                            "text/plain; charset=utf-8",
                            "Too many headers"
                        )
                        return
                    }
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        headers[line.substring(0, colon).trim().lowercase()] =
                            line.substring(colon + 1).trim()
                    }
                }

                // 0. Reject DNS-rebinding attacks via non-local Host headers
                if (!isAllowedHostHeader(headers)) {
                    writeResponse(output, 403, "Forbidden", "text/plain; charset=utf-8", "Invalid Host header.")
                    return
                }

                // 1. Always reject cross-origin browser CSRF on mutating POST requests
                if (method == "POST" && !isSameOriginAllowed(headers)) {
                    writeResponse(output, 403, "Forbidden", "text/plain; charset=utf-8", "Cross-origin request blocked.")
                    return
                }

                // 2. Capture ?token=... on GET requests to issue an HttpOnly SameSite=Strict session cookie
                val queryParamsForAuth = parseFormUrlEncoded(queryString)
                val suppliedQueryToken = queryParamsForAuth["token"]?.trim()
                val cookieHeader = headers["cookie"].orEmpty()
                val hasValidCookie = tokensMatch(extractCookie(cookieHeader, "gp_session"))
                val hasValidQueryToken = tokensMatch(suppliedQueryToken)
                val hasValidHeaderToken = tokensMatch(headers["x-glassplayer-token"]?.trim())
                val hasValidSession = hasValidCookie || hasValidHeaderToken || hasValidQueryToken
                val setSessionCookie = requireSessionToken && hasValidQueryToken && !hasValidCookie
                val sessionCookieHeader = if (setSessionCookie) {
                    "gp_session=$sessionToken; Path=/; HttpOnly; SameSite=Strict"
                } else null

                // 3. Enforce session token on mutating POSTs and sensitive GET /api/* routes when requireSessionToken is enabled
                if (requireSessionToken && (method == "POST" || (method == "GET" && path.startsWith("/api/"))) && !hasValidSession) {
                    writeResponse(
                        output,
                        403,
                        "Forbidden",
                        "text/plain; charset=utf-8",
                        "Unauthorized. Scan the QR code on your TV to open an authorized session."
                    )
                    return
                }

                // 4. Gate setup/companion HTML pages behind valid session when requireSessionToken is enabled
                if (requireSessionToken && method == "GET" && path in PROTECTED_HTML_PATHS && !hasValidSession) {
                    writeResponse(
                        output,
                        401,
                        "Unauthorized",
                        "text/html; charset=utf-8",
                        renderScanQrRequiredHtml(),
                        noStore = true
                    )
                    return
                }

                when {
                    method == "GET" && path == "/health" -> {
                        writeResponse(output, 200, "OK", "application/json; charset=utf-8", """{"status":"ok"}""")
                    }
                    method == "GET" && (path == "/" || path == "/index.html") -> {
                        writeResponse(
                            output,
                            200,
                            "OK",
                            "text/html; charset=utf-8",
                            renderFormHtml(saved = false),
                            setCookie = sessionCookieHeader
                        )
                    }
                    method == "POST" && path == "/save" -> {
                        val body = readBody(input, headers, deadlineNs)
                        val params = parseFormUrlEncoded(body)

                        var invalidAddonCount = 0
                        val scraperUrls = if (params.containsKey("scraper_urls")) {
                            val rawEntries = params["scraper_urls"]
                                .orEmpty()
                                .split('\n', '\r', ',')
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                            val validUrls = ArrayList<String>(rawEntries.size)
                            for (entry in rawEntries) {
                                val normalized = normalizeAddonInputUrl(entry)
                                if (normalized != null) {
                                    validUrls.add(normalized)
                                } else {
                                    invalidAddonCount++
                                }
                            }
                            validUrls.distinct()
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
                        params["preferred_audio_lang"]?.trim()?.takeIf { it.isNotEmpty() }?.let { audioLang ->
                            keyStore.setPreferredAudioLang(audioLang)
                        }
                        if (params.containsKey("home_cache_url")) {
                            keyStore.setHomeCacheServerUrl(params["home_cache_url"].orEmpty().trim())
                        }
                        if (params.containsKey("smart_lights_webhook")) {
                            keyStore.setSmartLightsWebhookUrl(params["smart_lights_webhook"].orEmpty().trim())
                        }
                        if (params.containsKey("watch_party_relay")) {
                            keyStore.setWatchPartyRelayUrl(params["watch_party_relay"].orEmpty().trim())
                        }
                        var invalidSkipListUrl = false
                        if (params.containsKey("family_skip_list_url")) {
                            val validatedSkipUrl = validateFamilySkipListUrl(params["family_skip_list_url"].orEmpty())
                            if (validatedSkipUrl != null) {
                                saveFamilySkipListUrl(validatedSkipUrl)
                            } else {
                                invalidSkipListUrl = true
                            }
                        }
                        val updated = keyStore.getCredentials()
                        onConfigSaved?.invoke(updated)
                        writeResponse(
                            output,
                            200,
                            "OK",
                            "text/html; charset=utf-8",
                            renderFormHtml(
                                saved = true,
                                invalidAddonCount = invalidAddonCount,
                                invalidSkipListUrl = invalidSkipListUrl
                            )
                        )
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
                            renderOrderHtml(prefillTitle = prefillTitle, prefillYear = prefillYear),
                            setCookie = sessionCookieHeader
                        )
                    }
                    method == "POST" && path == "/order" -> {
                        val body = readBody(input, headers, deadlineNs)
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
                            renderPlayHtml(prefillQuery = prefillQuery),
                            setCookie = sessionCookieHeader
                        )
                    }
                    method == "POST" && path == "/play" -> {
                        val body = readBody(input, headers, deadlineNs)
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
                    method == "GET" && path == "/remote" -> {
                        writeResponse(
                            output,
                            200,
                            "OK",
                            "text/html; charset=utf-8",
                            renderRemoteHtml(),
                            setCookie = sessionCookieHeader
                        )
                    }
                    method == "GET" && path == "/pick" -> {
                        writeResponse(
                            output,
                            200,
                            "OK",
                            "text/html; charset=utf-8",
                            renderMovieNightPickerHtml(),
                            setCookie = sessionCookieHeader
                        )
                    }
                    method == "GET" && path == "/api/pick-catalog" -> {
                        val items = runCatching { pickCatalogProvider?.invoke().orEmpty() }.getOrDefault(emptyList()).take(16)
                        val arr = JSONArray()
                        items.forEach { m ->
                            arr.put(
                                JSONObject()
                                    .put("tmdbId", m.tmdbId)
                                    .put("title", m.title)
                                    .put("year", m.year ?: 0)
                                    .put("rating", m.rating)
                                    .put("overview", m.overview.take(180))
                                    .put("posterUrl", m.posterUrl("w342").orEmpty())
                                    .put("votes", pickVotes[m.tmdbId]?.size ?: 0)
                            )
                        }
                        val matchedItem = pickMatchedId?.let { mid -> items.firstOrNull { it.tmdbId == mid } }
                        val resp = JSONObject()
                            .put("items", arr)
                            .put("matchedId", matchedItem?.tmdbId ?: JSONObject.NULL)
                            .put("matchedTitle", matchedItem?.title ?: "")
                        writeResponse(output, 200, "OK", "application/json; charset=utf-8", resp.toString())
                    }
                    method == "POST" && path == "/api/pick-vote" -> {
                        val body = readBody(input, headers, deadlineNs)
                        val json = runCatching { JSONObject(body) }.getOrNull()
                        val voter = json?.optString("voterId").orEmpty().trim().take(32)
                        val tmdbId = json?.optInt("tmdbId", 0) ?: 0
                        val liked = json?.optBoolean("liked", false) ?: false
                        val reset = json?.optBoolean("reset", false) ?: false
                        if (reset) {
                            pickVotes.clear()
                            pickMatchedId = null
                            writeResponse(output, 200, "OK", "application/json; charset=utf-8", """{"ok":true,"reset":true}""")
                        } else if (voter.isEmpty() || tmdbId <= 0) {
                            writeResponse(output, 400, "Bad Request", "application/json; charset=utf-8", """{"ok":false}""")
                        } else {
                            var votesCount = 0
                            if (liked) {
                                val existingVoters = pickVotes[tmdbId]
                                val voters = when {
                                    existingVoters != null -> existingVoters
                                    pickVotes.size < MAX_PICK_TITLES ->
                                        pickVotes.computeIfAbsent(tmdbId) { ConcurrentHashMap.newKeySet() }
                                    else -> null
                                }
                                if (voters != null) {
                                    if (voters.contains(voter) || voters.size < MAX_VOTERS_PER_TITLE) {
                                        voters.add(voter)
                                    }
                                    votesCount = voters.size
                                    if (votesCount >= 2 && pickMatchedId == null) {
                                        pickMatchedId = tmdbId
                                    }
                                }
                            }
                            val items = runCatching { pickCatalogProvider?.invoke().orEmpty() }.getOrDefault(emptyList())
                            val matchedItem = pickMatchedId?.let { mid -> items.firstOrNull { it.tmdbId == mid } }
                            val resp = JSONObject()
                                .put("ok", true)
                                .put("votes", votesCount)
                                .put("matched", matchedItem != null)
                                .put("matchedId", matchedItem?.tmdbId ?: JSONObject.NULL)
                                .put("matchedTitle", matchedItem?.title ?: "")
                            writeResponse(output, 200, "OK", "application/json; charset=utf-8", resp.toString())
                        }
                    }
                    method == "POST" && path == "/api/pick-play" -> {
                        val body = readBody(input, headers, deadlineNs)
                        val tmdbId = runCatching { JSONObject(body).optInt("tmdbId", 0) }.getOrDefault(0)
                        val items = runCatching { pickCatalogProvider?.invoke().orEmpty() }.getOrDefault(emptyList())
                        val target = items.firstOrNull { it.tmdbId == tmdbId }
                        if (target != null && onPickPlayOnTv != null) {
                            onPickPlayOnTv.invoke(target)
                            writeResponse(output, 200, "OK", "application/json; charset=utf-8", """{"ok":true}""")
                        } else {
                            writeResponse(output, 404, "Not Found", "application/json; charset=utf-8", """{"ok":false}""")
                        }
                    }
                    method == "GET" && path == "/api/watch-party" -> {
                        val wp = runCatching { watchPartyStatusProvider?.invoke() }.getOrNull() ?: WatchPartyState()
                        val resp = JSONObject()
                            .put("active", wp.isActive)
                            .put("roomCode", wp.roomCode ?: "")
                            .put("connected", wp.isConnected)
                        writeResponse(output, 200, "OK", "application/json; charset=utf-8", resp.toString())
                    }
                    method == "POST" && path == "/api/watch-party" -> {
                        val body = readBody(input, headers, deadlineNs)
                        val json = runCatching { JSONObject(body) }.getOrNull()
                        val action = json?.optString("action").orEmpty().trim().lowercase()
                        val code = json?.optString("roomCode")?.trim()
                        val handler = onWatchPartyCommand
                        if (handler == null) {
                            writeResponse(output, 503, "Service Unavailable", "application/json; charset=utf-8", """{"ok":false,"message":"Watch Party unavailable"}""")
                        } else {
                            val res = runCatching { handler.invoke(action, code) }.getOrElse { Result.failure(it) }
                            val wp = runCatching { watchPartyStatusProvider?.invoke() }.getOrNull() ?: WatchPartyState()
                            res.fold(
                                onSuccess = { msg ->
                                    val resp = JSONObject()
                                        .put("ok", true)
                                        .put("message", msg)
                                        .put("active", wp.isActive)
                                        .put("roomCode", wp.roomCode ?: "")
                                    writeResponse(output, 200, "OK", "application/json; charset=utf-8", resp.toString())
                                },
                                onFailure = { err ->
                                    val resp = JSONObject()
                                        .put("ok", false)
                                        .put("message", err.message ?: "Failed")
                                    writeResponse(output, 400, "Bad Request", "application/json; charset=utf-8", resp.toString())
                                }
                            )
                        }
                    }
                    method == "GET" && path == "/api/now-playing" -> {
                        val snapshot = runCatching { nowPlayingProvider?.invoke() }.getOrNull()
                        val json = buildNowPlayingJson(snapshot)
                        writeResponse(
                            output,
                            200,
                            "OK",
                            "application/json; charset=utf-8",
                            json.toString()
                        )
                    }
                    method == "GET" && path == "/api/sync" -> {
                        val creds = keyStore.getCredentials()
                        val scraperArray = JSONArray()
                        creds.scraperBaseUrls.forEach { scraperArray.put(it) }
                        val syncJson = JSONObject()
                            .put("scraperUrls", scraperArray)
                            .put("homeCacheUrl", creds.homeCacheServerUrl)
                        writeResponse(
                            output,
                            200,
                            "OK",
                            "application/json; charset=utf-8",
                            syncJson.toString()
                        )
                    }
                    method == "GET" && path == "/api/export-setup" -> {
                        val includeKeys = queryParamsForAuth["includeKeys"] == "1" ||
                            queryParamsForAuth["includeKeys"].equals("true", ignoreCase = true)
                        val creds = keyStore.getCredentials()
                        val scraperArray = JSONArray()
                        creds.scraperBaseUrls.forEach { scraperArray.put(it) }
                        val backupJson = JSONObject()
                            .put("schema", "glassplayer-setup-v1")
                            .put("scraperUrls", scraperArray)
                            .put("watchRegion", creds.watchRegion)
                            .put("preferredSubtitleLang", creds.preferredSubtitleLang)
                            .put("preferredAudioLang", creds.preferredAudioLang)
                            .put("tvSupportsDolbyVision", creds.tvSupportsDolbyVision)
                            .put("homeCacheUrl", creds.homeCacheServerUrl)
                            .put("smartLightsWebhook", creds.smartLightsWebhookUrl)
                            .put("watchPartyRelay", creds.watchPartyRelayUrl)
                        if (includeKeys) {
                            creds.rdAccessToken?.takeIf { it.isNotBlank() }?.let { backupJson.put("rdApiKey", it) }
                            creds.tmdbApiKey?.takeIf { it.isNotBlank() }?.let { backupJson.put("tmdbKey", it) }
                            creds.openAiApiKey?.takeIf { it.isNotBlank() }?.let { backupJson.put("openAiKey", it) }
                            creds.subdlApiKey?.takeIf { it.isNotBlank() }?.let { backupJson.put("subdlKey", it) }
                            creds.openSubtitlesApiKey?.takeIf { it.isNotBlank() }?.let { backupJson.put("openSubtitlesKey", it) }
                        }
                        writeResponse(
                            output,
                            200,
                            "OK",
                            "application/json; charset=utf-8",
                            backupJson.toString(2),
                            noStore = true
                        )
                    }
                    method == "POST" && path == "/api/import-setup" -> {
                        val body = readBody(input, headers, deadlineNs)
                        val json = runCatching { JSONObject(body) }.getOrNull()
                        if (json == null || json.optString("schema") != "glassplayer-setup-v1") {
                            writeResponse(
                                output,
                                400,
                                "Bad Request",
                                "application/json; charset=utf-8",
                                """{"ok":false,"message":"Invalid GlassPlayer backup file."}"""
                            )
                        } else {
                            val scraperUrls = if (json.has("scraperUrls")) {
                                val arr = json.optJSONArray("scraperUrls")
                                buildList {
                                    if (arr != null) {
                                        for (i in 0 until arr.length()) {
                                            val u = StreamScraperClient.normalizeBaseUrl(arr.optString(i))
                                            if (u.startsWith("http://") || u.startsWith("https://")) add(u)
                                        }
                                    }
                                }.distinct()
                            } else null

                            json.optString("rdApiKey").trim().takeIf { it.isNotEmpty() }?.let {
                                keyStore.setRdApiKey(it)
                            }
                            keyStore.updateFromLanConfig(
                                openAiKey = json.optString("openAiKey").trim().takeIf { it.isNotEmpty() },
                                tmdbKey = json.optString("tmdbKey").trim().takeIf { it.isNotEmpty() },
                                subdlKey = json.optString("subdlKey").trim().takeIf { it.isNotEmpty() },
                                openSubtitlesKey = json.optString("openSubtitlesKey").trim().takeIf { it.isNotEmpty() },
                                scraperUrls = scraperUrls,
                                watchRegion = json.optString("watchRegion").trim().takeIf { it.isNotEmpty() }
                            )
                            keyStore.updateExtendedLanConfig(
                                preferredSubtitleLang = json.optString("preferredSubtitleLang").trim().takeIf { it.isNotEmpty() },
                                tvSupportsDolbyVision = if (json.has("tvSupportsDolbyVision")) json.optBoolean("tvSupportsDolbyVision") else null
                            )
                            json.optString("preferredAudioLang").trim().takeIf { it.isNotEmpty() }?.let {
                                keyStore.setPreferredAudioLang(it)
                            }
                            if (json.has("homeCacheUrl")) {
                                keyStore.setHomeCacheServerUrl(json.optString("homeCacheUrl").trim())
                            }
                            if (json.has("smartLightsWebhook")) {
                                keyStore.setSmartLightsWebhookUrl(json.optString("smartLightsWebhook").trim())
                            }
                            if (json.has("watchPartyRelay")) {
                                keyStore.setWatchPartyRelayUrl(json.optString("watchPartyRelay").trim())
                            }
                            val updated = keyStore.getCredentials()
                            onConfigSaved?.invoke(updated)
                            writeResponse(
                                output,
                                200,
                                "OK",
                                "application/json; charset=utf-8",
                                """{"ok":true,"message":"Setup restored to this TV."}"""
                            )
                        }
                    }
                    method == "POST" && path == "/api/remote-cmd" -> {
                        val body = readBody(input, headers, deadlineNs)
                        val contentType = headers["content-type"].orEmpty().lowercase()
                        val (cmd, value) = parseRemoteCmdBody(body, contentType)
                        val callback = onRemoteCommand
                        when {
                            cmd.isEmpty() || cmd !in SUPPORTED_REMOTE_CMDS -> {
                                val respJson = JSONObject()
                                    .put("ok", false)
                                    .put("message", "Unsupported or missing remote command.")
                                writeResponse(output, 400, "Bad Request", "application/json; charset=utf-8", respJson.toString())
                            }
                            callback == null -> {
                                val respJson = JSONObject()
                                    .put("ok", false)
                                    .put("message", "Remote control is not active on this TV right now.")
                                writeResponse(output, 503, "Service Unavailable", "application/json; charset=utf-8", respJson.toString())
                            }
                            else -> {
                                val res = runCatching { runBlocking { callback.invoke(cmd, value) } }
                                    .getOrElse { Result.failure(it) }
                                res.fold(
                                    onSuccess = { msg ->
                                        val respJson = JSONObject()
                                            .put("ok", true)
                                            .put("message", msg.ifBlank { "OK" })
                                        writeResponse(output, 200, "OK", "application/json; charset=utf-8", respJson.toString())
                                    },
                                    onFailure = { err ->
                                        val respJson = JSONObject()
                                            .put("ok", false)
                                            .put("message", err.message ?: "Remote command failed.")
                                        writeResponse(output, 400, "Bad Request", "application/json; charset=utf-8", respJson.toString())
                                    }
                                )
                            }
                        }
                    }
                    else -> {
                        writeResponse(output, 404, "Not Found", "text/plain; charset=utf-8", "Not Found")
                    }
                }
            } catch (_: SocketTimeoutException) {
                runCatching {
                    writeResponse(output, 408, "Request Timeout", "text/plain; charset=utf-8", "Request Timeout")
                }
            } catch (_: Throwable) {
                runCatching {
                    writeResponse(output, 400, "Bad Request", "text/plain; charset=utf-8", "Bad Request")
                }
            }
        }
    }

    private fun checkDeadline(deadlineNs: Long) {
        if (System.nanoTime() > deadlineNs) {
            throw SocketTimeoutException("Request deadline exceeded")
        }
    }

    private fun readBody(input: BufferedInputStream, headers: Map<String, String>, deadlineNs: Long): String {
        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
        val bodyBytes = ByteArray(contentLength)
        var read = 0
        while (read < contentLength) {
            checkDeadline(deadlineNs)
            val n = input.read(bodyBytes, read, contentLength - read)
            if (n <= 0) break
            read += n
        }
        return String(bodyBytes, 0, read, StandardCharsets.UTF_8)
    }

    private fun renderScanQrRequiredHtml(): String = """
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

    private fun renderFormHtml(
        saved: Boolean,
        invalidAddonCount: Int = 0,
        invalidSkipListUrl: Boolean = false
    ): String {
        val creds = keyStore.getCredentials()
        val scraperValue = escapeHtml(creds.scraperBaseUrls.joinToString("\n"))
        val homeCacheValue = escapeHtml(creds.homeCacheServerUrl)
        val smartLightsValue = escapeHtml(creds.smartLightsWebhookUrl)
        val watchPartyRelayValue = escapeHtml(creds.watchPartyRelayUrl)
        val currentSkipListUrl = currentFamilySkipListUrl()
        val familySkipListValue = escapeHtml(currentSkipListUrl)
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
                !creds.hasRdAuth && creds.scraperBaseUrls.isEmpty() ->
                    """<div class="banner warn">Saved to GlassPlayer TV — Still needed: paste your Real-Debrid API key and an Addon Link to start watching.</div>"""
                !creds.hasRdAuth ->
                    """<div class="banner warn">Saved to GlassPlayer TV — Still needed: paste your Real-Debrid API key to start watching.</div>"""
                creds.scraperBaseUrls.isEmpty() ->
                    """<div class="banner warn">Saved to GlassPlayer TV — Still needed: add an Addon Link so GlassPlayer can find playable streams.</div>"""
                else ->
                    """<div class="banner">Saved to GlassPlayer TV. Ready to watch — you can return to your TV now.</div>"""
            }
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
                  <span style="padding:5px 10px;border-radius:999px;background:${if (creds.scraperBaseUrls.isNotEmpty()) "rgba(52,199,89,0.18);color:#86efac" else "rgba(255,255,255,0.08);color:#c7d0dd"};">${if (creds.scraperBaseUrls.isNotEmpty()) "✓" else "2."} Addon Link</span>
                </div>
                $banner
                <form method="POST" action="/save">
                  <div class="rd-box">
                    <label>1. Real-Debrid API Key (Direct Paste) <span class="status">${statusLabel(creds.rdAccessToken)}</span></label>
                    <input type="password" name="rd_api_key" placeholder="Paste key from real-debrid.com/apitoken" autocomplete="off">
                    <div class="field-hint">Streams 4K HDR movies with zero buffering. All profiles on your home Wi-Fi can share one key. Just don't stream from two different Wi-Fi/VPN networks at the same time.</div>

                    <label style="margin-top:16px;">2. Addon Link (Stream Source)</label>
                    <textarea name="scraper_urls" placeholder="https://your-addon.example.com">$scraperValue</textarea>
                    <div class="field-hint">Paste any Stremio-compatible addon URL (one per line) so GlassPlayer can find playable links.</div>
                  </div>

                  <button type="submit">Save to TV</button>

                  <details style="margin-top:16px;padding:12px;border-radius:12px;background:rgba(255,255,255,0.03);border:1px solid rgba(255,255,255,0.09);">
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
                    <input type="url" name="family_skip_list_url" value="$familySkipListValue" placeholder="https://example.com/movie.edl or .json (leave blank to clear)" autocomplete="off">
                    <div class="field-hint">Public https:// URL only. Used when Auto-Skip Marked Explicit Scenes is enabled on your TV.</div>

                    <label>Backup Real-Debrid API Key <span class="status">${statusLabel(keyStore.getBackupRdApiKey())}</span></label>
                    <input type="password" name="rd_backup_api_key" placeholder="Optional failover key" autocomplete="off">
                    <div class="field-hint">Used automatically if your main key ever expires or hits a 2-network conflict.</div>
                  </details>

                  <details style="margin-top:10px;padding:12px;border-radius:12px;background:rgba(255,255,255,0.03);border:1px solid rgba(255,255,255,0.09);">
                    <summary style="cursor:pointer;font-size:13px;font-weight:600;color:#c7d0dd;">Advanced (Smart Lights, Watch Party Relay, Home Cache)</summary>
                    <label>Smart Lights Webhook URL (Home Assistant / Hue / Govee)</label>
                    <input type="text" name="smart_lights_webhook" value="$smartLightsValue" placeholder="http://homeassistant.local:8123/api/webhook/movie_night" autocomplete="off">
                    <label>Custom Watch Party Relay URL (defaults to https://ntfy.sh)</label>
                    <input type="text" name="watch_party_relay" value="$watchPartyRelayValue" placeholder="https://ntfy.sh" autocomplete="off">
                    <label>Home Cache Server URL (Optional LAN / NAS)</label>
                    <input type="text" name="home_cache_url" value="$homeCacheValue" placeholder="http://192.168.4.50:8780" autocomplete="off">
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
                <script>
                  function downloadBackup() {
                    var inc = document.getElementById('backup_include_keys').checked ? '1' : '0';
                    var st = document.getElementById('backup_status');
                    fetch('/api/export-setup?includeKeys=' + inc)
                      .then(function(r) { if (!r.ok) throw new Error('Scan the TV QR code first.'); return r.text(); })
                      .then(function(txt) {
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
                      .then(function(j) { st.textContent = j.message || (j.ok ? 'Restored!' : 'Failed.'); })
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

    private fun buildNowPlayingJson(snapshot: NowPlayingSnapshot?): JSONObject {
        if (snapshot == null) {
            return JSONObject()
                .put("active", false)
                .put("title", "")
                .put("subtitle", "")
                .put("positionMs", 0L)
                .put("durationMs", 0L)
                .put("isPaused", false)
                .put("nightMode", false)
                .put("cast", JSONArray())
        }
        val castArray = JSONArray()
        for (member in snapshot.cast) {
            castArray.put(
                JSONObject()
                    .put("personId", member.personId)
                    .put("name", member.name)
                    .put("character", member.character.orEmpty())
                    .put("profileUrl", member.profileUrl().orEmpty())
            )
        }
        return JSONObject()
            .put("active", true)
            .put("title", snapshot.title)
            .put("subtitle", snapshot.subtitle)
            .put("positionMs", snapshot.positionMs)
            .put("durationMs", snapshot.durationMs)
            .put("isPaused", snapshot.isPaused)
            .put("nightMode", snapshot.nightMode)
            .put("cast", castArray)
    }

    private fun parseRemoteCmdBody(body: String, contentType: String): Pair<String, String?> {
        val trimmed = body.trim()
        if (contentType.contains("application/json") || trimmed.startsWith("{")) {
            val parsed = runCatching { JSONObject(trimmed) }.getOrNull()
            if (parsed != null) {
                val cmd = parsed.optString("cmd", "").trim().lowercase()
                val value = if (parsed.isNull("value")) null else parsed.optString("value", "").trim().takeIf { it.isNotEmpty() }
                return cmd to value
            }
        }
        val params = parseFormUrlEncoded(body)
        val cmd = params["cmd"]?.trim()?.lowercase().orEmpty()
        val value = params["value"]?.trim()?.takeIf { it.isNotEmpty() }
        return cmd to value
    }

    private fun renderRemoteHtml(): String {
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

    private fun renderMovieNightPickerHtml(): String {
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

    private fun renderNav(activePath: String): String {
        val setupClass = if (activePath == "/") """ class="active"""" else ""
        val playClass = if (activePath == "/play") """ class="active"""" else ""
        val remoteClass = if (activePath == "/remote") """ class="active"""" else ""
        val pickClass = if (activePath == "/pick") """ class="active"""" else ""
        val orderClass = if (activePath == "/order") """ class="active"""" else ""
        return """
            <div class="nav">
              <a href="/"$setupClass>Setup</a>
              <a href="/play"$playClass>Send to TV</a>
              <a href="/remote"$remoteClass>Remote</a>
              <a href="/pick"$pickClass>Movie Night</a>
              <a href="/order"$orderClass>Order</a>
            </div>
        """.trimIndent()
    }

    private fun statusLabel(secret: String?): String = when {
        secret.isNullOrBlank() -> "Not set"
        secret.length <= 4 -> "Saved (••••)"
        else -> "Saved (••••${secret.takeLast(4)})"
    }

    private fun tokensMatch(candidate: String?): Boolean {
        if (candidate.isNullOrEmpty()) return false
        return MessageDigest.isEqual(
            candidate.toByteArray(StandardCharsets.UTF_8),
            sessionToken.toByteArray(StandardCharsets.UTF_8)
        )
    }

    private fun isAllowedHostHeader(headers: Map<String, String>): Boolean {
        val rawHost = headers["host"]?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
        val hostPart: String
        val portPart: String?
        if (rawHost.startsWith("[")) {
            val closeIdx = rawHost.indexOf(']')
            if (closeIdx <= 1) return false
            hostPart = rawHost.substring(1, closeIdx)
            portPart = rawHost.substring(closeIdx + 1).takeIf { it.startsWith(":") }?.removePrefix(":")
        } else {
            val colonIdx = rawHost.lastIndexOf(':')
            if (colonIdx > 0) {
                hostPart = rawHost.substring(0, colonIdx)
                portPart = rawHost.substring(colonIdx + 1)
            } else {
                hostPart = rawHost
                portPart = null
            }
        }
        if (portPart != null && portPart != boundPort.toString()) return false
        if (hostPart == "127.0.0.1" || hostPart == "localhost" || hostPart == "::1") return true
        val now = System.currentTimeMillis()
        val localIps = if (cachedLocalIps.isEmpty() || now - cachedLocalIpsAtMs > 30_000L) {
            findAllLocalIpv4Addresses().also {
                cachedLocalIps = it
                cachedLocalIpsAtMs = now
            }
        } else {
            cachedLocalIps
        }
        return hostPart in localIps
    }

    private fun isSameOriginAllowed(headers: Map<String, String>): Boolean {
        val origin = headers["origin"]?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        if (origin.equals("null", ignoreCase = true)) return false
        val host = headers["host"]?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
        val originHost = origin
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore('/')
            .lowercase()
        return originHost == host
    }

    private fun extractCookie(cookieHeader: String, name: String): String? {
        if (cookieHeader.isBlank()) return null
        return cookieHeader.split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("$name=") }
            ?.substringAfter('=')
            ?.trim()
    }

    private fun writeResponse(
        output: OutputStream,
        statusCode: Int,
        statusText: String,
        contentType: String,
        body: String,
        setCookie: String? = null,
        noStore: Boolean = false
    ) {
        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(statusText).append("\r\n")
            if (!setCookie.isNullOrBlank()) {
                append("Set-Cookie: ").append(setCookie).append("\r\n")
            }
            if (noStore) {
                append("Cache-Control: no-store\r\n")
            }
            append("Referrer-Policy: no-referrer\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(header.toByteArray(StandardCharsets.US_ASCII))
        output.write(bodyBytes)
        output.flush()
    }

    private fun readLine(input: BufferedInputStream, deadlineNs: Long): String? {
        val buf = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            checkDeadline(deadlineNs)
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
        private const val MAX_HEADERS = 64
        private const val MAX_CLIENT_THREADS = 8
        private const val REQUEST_DEADLINE_MS = 5_000L
        private const val MAX_PICK_TITLES = 32
        private const val MAX_VOTERS_PER_TITLE = 16
        private const val MAX_SKIP_LIST_URL_LENGTH = 2048
        private val PROTECTED_HTML_PATHS = setOf("/", "/index.html", "/order", "/play", "/remote", "/pick")
        private const val TOKEN_STRIP_SCRIPT =
            "<script>(function(){try{var u=new URL(window.location.href);if(u.searchParams.has('token')){u.searchParams.delete('token');window.history.replaceState({},'',u.pathname+(u.search?u.search:'')+u.hash);}}catch(e){}})();</script>"

        @Volatile
        private var sharedFamilySkipListUrlProvider: (() -> String)? = null

        @Volatile
        private var sharedOnSaveFamilySkipListUrl: ((String) -> Unit)? = null

        private val _familySkipListUpdateTick = MutableStateFlow(0L)
        val familySkipListUpdateTick: StateFlow<Long> = _familySkipListUpdateTick.asStateFlow()

        fun bindFamilySkipListStorage(
            reader: () -> String,
            writer: (String) -> Unit
        ) {
            sharedFamilySkipListUrlProvider = reader
            sharedOnSaveFamilySkipListUrl = writer
        }

        /**
         * Validates a user-provided Family Safe Mode skip-list URL (.edl or .json).
         * - Blank input returns "" (clears the saved URL).
         * - Valid public `https://` URLs return the trimmed URL.
         * - Any non-HTTPS scheme (`http://`, `file://`, `javascript:`, etc.), userinfo,
         *   localhost, `.local`/`.internal`, or private/loopback/link-local/CGNAT/multicast IP
         *   returns `null` to prevent SSRF.
         */
        fun validateFamilySkipListUrl(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            if (trimmed.length > MAX_SKIP_LIST_URL_LENGTH) return null
            if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return null

            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", ignoreCase = true)) return null
            if (!uri.rawUserInfo.isNullOrEmpty()) return null
            val rawAuthority = uri.rawAuthority?.takeIf { it.isNotEmpty() } ?: return null
            if (rawAuthority.contains('@') || rawAuthority.contains('\\')) return null
            if (uri.port != -1 && uri.port !in 1..65535) return null

            val rawHost = uri.host?.trim()?.lowercase()?.trimEnd('.') ?: return null
            val host = rawHost.removePrefix("[").removeSuffix("]")
            if (isBlockedSkipListHost(host)) return null
            return trimmed
        }

        private fun isBlockedSkipListHost(host: String): Boolean {
            if (host.isEmpty()) return true
            if (host == "localhost" ||
                host == "ip6-localhost" ||
                host == "ip6-loopback" ||
                host == "metadata" ||
                host == "metadata.google.internal" ||
                host.endsWith(".localhost") ||
                host.endsWith(".local") ||
                host.endsWith(".internal") ||
                host.endsWith(".lan") ||
                host.endsWith(".home.arpa")
            ) {
                return true
            }

            // IPv6 literal (no DNS lookup when strictly hex/colon/dot characters)
            if (host.contains(':')) {
                if (host.contains('%')) return true
                if (!host.all { it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.' }) return true
                val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return true
                if (addr.isAnyLocalAddress ||
                    addr.isLoopbackAddress ||
                    addr.isLinkLocalAddress ||
                    addr.isSiteLocalAddress ||
                    addr.isMulticastAddress
                ) {
                    return true
                }
                if (addr is Inet4Address) {
                    return isPrivateOrReservedIpv4(addr.address)
                }
                if (addr is Inet6Address) {
                    val b = addr.address
                    if (b.size != 16) return true
                    val b0 = b[0].toInt() and 0xFF
                    val b1 = b[1].toInt() and 0xFF
                    // fc00::/7 Unique Local Address (ULA)
                    if ((b0 and 0xFE) == 0xFC) return true
                    // fe80::/10 Link-Local
                    if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true
                    // ::ffff:0:0/96 IPv4-mapped IPv6
                    val isIpv4Mapped = (0 until 10).all { b[it].toInt() == 0 } &&
                        (b[10].toInt() and 0xFF) == 0xFF &&
                        (b[11].toInt() and 0xFF) == 0xFF
                    if (isIpv4Mapped) {
                        return isPrivateOrReservedIpv4(byteArrayOf(b[12], b[13], b[14], b[15]))
                    }
                    // 64:ff9b::/96 NAT64 well-known prefix
                    val isNat64 = b0 == 0x00 && b1 == 0x64 &&
                        (b[2].toInt() and 0xFF) == 0xFF &&
                        (b[3].toInt() and 0xFF) == 0x9B &&
                        (4 until 12).all { b[it].toInt() == 0 }
                    if (isNat64) {
                        return isPrivateOrReservedIpv4(byteArrayOf(b[12], b[13], b[14], b[15]))
                    }
                }
                return false
            }

            val labels = host.split('.')
            if (labels.size < 2 || labels.any { it.isEmpty() }) return true

            // Numeric-like dotted host (canonical IPv4 or octal/hex/shortened IPv4 bypass attempts)
            val allNumericLabels = labels.all { label ->
                label.all { it in '0'..'9' } ||
                    (label.startsWith("0x") && label.length > 2 && label.substring(2).all { it in '0'..'9' || it in 'a'..'f' })
            }
            if (allNumericLabels) {
                if (labels.size != 4) return true
                val octets = ByteArray(4)
                for (i in 0 until 4) {
                    val lbl = labels[i]
                    // Reject hex or leading-zero octal notation (e.g. 0177.0.0.1, 0x7f.0.0.1)
                    if (lbl.startsWith("0x") || (lbl.length > 1 && lbl.startsWith("0"))) return true
                    val v = lbl.toIntOrNull() ?: return true
                    if (v !in 0..255) return true
                    octets[i] = v.toByte()
                }
                return isPrivateOrReservedIpv4(octets)
            }

            // Standard DNS hostname validation
            if (!host.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' }) return true
            if (labels.any { it.startsWith('-') || it.endsWith('-') }) return true
            val tld = labels.last()
            if (tld.length < 2 || tld.all { it in '0'..'9' }) return true
            return false
        }

        private fun isPrivateOrReservedIpv4(b: ByteArray): Boolean {
            if (b.size != 4) return true
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            val b2 = b[2].toInt() and 0xFF
            return when {
                b0 == 0 -> true // 0.0.0.0/8 unspecified
                b0 == 10 -> true // 10.0.0.0/8 RFC1918
                b0 == 100 && b1 in 64..127 -> true // 100.64.0.0/10 CGNAT / Tailscale
                b0 == 127 -> true // 127.0.0.0/8 loopback
                b0 == 169 && b1 == 254 -> true // 169.254.0.0/16 link-local / cloud metadata
                b0 == 172 && b1 in 16..31 -> true // 172.16.0.0/12 RFC1918
                b0 == 192 && b1 == 168 -> true // 192.168.0.0/16 RFC1918
                b0 == 192 && b1 == 0 && b2 == 0 -> true // 192.0.0.0/24 IETF protocol assignments
                b0 == 198 && b1 in 18..19 -> true // 198.18.0.0/15 benchmark
                b0 >= 224 -> true // 224.0.0.0/4 multicast + 240.0.0.0/4 reserved + broadcast
                else -> false
            }
        }

        fun normalizeAddonInputUrl(raw: String): String? {
            var trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            if (trimmed.startsWith("stremio://", ignoreCase = true)) {
                trimmed = "https://" + trimmed.substring("stremio://".length)
            } else if (!trimmed.contains("://")) {
                if (trimmed.any { it.isWhitespace() }) return null
                val hostPart = trimmed.substringBefore('/').substringBefore('?').substringBefore(':')
                if (hostPart.isEmpty() || (!hostPart.contains('.') && !hostPart.equals("localhost", ignoreCase = true))) {
                    return null
                }
                trimmed = "https://$trimmed"
            }
            val normalized = StreamScraperClient.normalizeBaseUrl(trimmed)
            if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) return null
            val withoutScheme = normalized.substringAfter("://")
            val host = withoutScheme.substringBefore('/').substringBefore('?').substringBefore(':')
            if (host.isEmpty() || withoutScheme.any { it.isWhitespace() }) return null
            return normalized
        }

        val SUPPORTED_REMOTE_CMDS: Set<String> = setOf(
            "play_pause",
            "seek_rel",
            "what_said",
            "night_mode",
            "ask_ai"
        )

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

        fun findAllLocalIpv4Addresses(): Set<String> {
            return runCatching {
                val result = LinkedHashSet<String>()
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptySet()
                while (interfaces.hasMoreElements()) {
                    val nif = interfaces.nextElement()
                    if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                    val addrs = nif.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            addr.hostAddress?.lowercase()?.let { result.add(it) }
                        }
                    }
                }
                result
            }.getOrDefault(emptySet())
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
                .replace("'", "&#39;")
    }
}
