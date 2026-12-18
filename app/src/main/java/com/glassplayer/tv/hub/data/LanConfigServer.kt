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
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight ServerSocket HTTP server on port 8765 so the user can scan a QR code on their TV
 * and paste Real-Debrid API Key, OpenAI, TMDB, SubDL, OpenSubtitles, Trakt, and Addon URLs from a phone on the same Wi-Fi.
 */
class LanConfigServer(
    internal val keyStore: CredentialStore,
    private val port: Int = DEFAULT_PORT,
    private val onOrderMagnet: (suspend (magnet: String, titleHint: String?) -> Result<String>)? = null,
    internal val onConfigSaved: ((HubCredentials) -> Unit)? = null,
    /** Cached (already verified) source config; must not touch the network. */
    internal val sourceConfigProvider: (() -> SourceConfig?)? = null,
    /** Fired after a /save that stored a new RD key, outside the lock (e.g. to refresh the config once). */
    private val onRdKeySaved: (() -> Unit)? = null,
    private val onRemotePlayRequest: (suspend (query: String) -> Result<String>)? = null,
    private val nowPlayingProvider: (() -> NowPlayingSnapshot?)? = null,
    private val onRemoteCommand: (suspend (cmd: String, value: String?) -> Result<String>)? = null,
    private val pickCatalogProvider: (() -> List<MediaItemMeta>)? = null,
    private val onPickPlayOnTv: ((MediaItemMeta) -> Unit)? = null,
    private val watchPartyStatusProvider: (() -> WatchPartyState)? = null,
    private val onWatchPartyCommand: ((action: String, roomCode: String?) -> Result<String>)? = null,
    private val requireSessionToken: Boolean = true,
    private val familySkipListUrlProvider: (() -> String)? = null,
    private val onSaveFamilySkipListUrl: ((String) -> Unit)? = null,
    /** On-TV approval gate for `includeKeys=1`; the TV UI observes [LanKeyExportConfirmation.state]. */
    val keyExportConfirmation: LanKeyExportConfirmation = LanKeyExportConfirmation(),
    private val clock: () -> Long = MonotonicClock::nowMs,
    private val sessionTtlMs: Long = SESSION_TTL_MS
) {
    @Volatile
    var sessionToken: String = newSessionToken()
        private set

    /** Sliding idle expiry of [sessionToken]; every successful auth extends it. */
    @Volatile
    private var sessionExpiresAtMs: Long = clock() + sessionTtlMs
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

    /** Rotates the session token if the idle TTL has lapsed so a freshly shown QR is always valid. */
    @Synchronized
    private fun ensureFreshSession() {
        val now = clock()
        if (now > sessionExpiresAtMs) {
            sessionToken = newSessionToken()
            sessionExpiresAtMs = now + sessionTtlMs
        }
    }

    fun localUrl(): String {
        ensureFreshSession()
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
        val executor = ThreadPoolExecutor(
            MAX_CLIENT_THREADS,
            MAX_CLIENT_THREADS,
            30L,
            TimeUnit.SECONDS,
            ArrayBlockingQueue(MAX_CLIENT_QUEUE_SIZE)
        ) { runnable ->
            Thread(runnable, "GlassPlayer-LanClient").apply { isDaemon = true }
        }.apply {
            allowCoreThreadTimeOut(true)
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
                } catch (_: RejectedExecutionException) {
                    runCatching { client.close() }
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

                // 1. Always reject cross-origin browser CSRF on mutating POST requests.
                // Note: Safari / iOS QR viewer / privacy browsers may send `Origin: null` on
                // same-origin HTTP LAN form POSTs; allow `Origin: null` ONLY when backed by a
                // valid HttpOnly SameSite=Strict session cookie (which cross-site attackers cannot send).
                val hasValidCookieEarly = tokensMatch(extractCookie(headers["cookie"].orEmpty(), "gp_session"))
                if (method == "POST" && !isSameOriginAllowed(headers, hasValidCookieEarly)) {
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
                // Renew the browser cookie together with the server's sliding expiry so /save still
                // works after the first Max-Age window of active use.
                val setSessionCookie = requireSessionToken && (hasValidQueryToken || hasValidCookie)
                val sessionCookieHeader = if (setSessionCookie) {
                    "gp_session=$sessionToken; Path=/; Max-Age=${sessionTtlMs / 1000L}; HttpOnly; SameSite=Strict"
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
                        LanConfigHtmlPages.renderScanQrRequiredHtml(),
                        noStore = true
                    )
                    return
                }

                when {
                    method == "GET" && path == "/health" -> {
                        writeResponse(output, 200, "OK", "application/json; charset=utf-8", """{"status":"ok"}""")
                    }
                    method == "GET" && (path == "/" || path == "/index.html") -> {
                        // Credentials + revision are read together under the writers' lock, rendered outside it.
                        val snap = synchronized(saveLock) { snapshotForForm() }
                        writeResponse(
                            output, 200, "OK", "text/html; charset=utf-8", formHtml(snap),
                            setCookie = sessionCookieHeader
                        )
                    }
                    method == "POST" && path == "/save" -> {
                        val body = readBody(input, headers, deadlineNs)
                        val pairs = parseFormPairs(body)
                        // One lock: validate EVERYTHING before writing anything, and two saves cannot interleave.
                        // The revision check, the plan (which reads the stored list) and the writes share this one
                        // lock with GET snapshots and /api/import-setup; the post-save snapshot is taken inside it too.
                        var snap: FormSnapshot? = null
                        var rdKeySaved = false
                        val result = synchronized(saveLock) {
                            when (val plan = planSave(pairs)) {
                                is SavePlan.Rejected -> plan
                                is SavePlan.Accepted -> plan.also {
                                    rdKeySaved = applySave(it, parseFormUrlEncoded(body))
                                    snap = snapshotForForm()
                                }
                            }
                        }
                        if (rdKeySaved) runCatching { onRdKeySaved?.invoke() }
                        when (result) {
                            is SavePlan.Rejected -> writeResponse(
                                output,
                                result.status,
                                result.statusText,
                                "text/html; charset=utf-8",
                                LanConfigHtmlPages.renderSaveRejectedHtml(result.message),
                                noStore = true
                            )
                            is SavePlan.Accepted -> {
                                val saved = snap!!
                                onConfigSaved?.invoke(saved.creds)
                                writeResponse(
                                    output, 200, "OK", "text/html; charset=utf-8",
                                    formHtml(saved, true, result.invalidAddonCount, result.invalidSkipListUrl),
                                    setCookie = sessionCookieHeader
                                )
                            }
                        }
                    }
                    method == "POST" && path == "/build-sources" -> {
                        // One tap: build film sources from the cached, verified config. CSRF/Host/session
                        // checks above already ran. Never renders or logs a URL; user links are never touched.
                        readBody(input, headers, deadlineNs)
                        writeResponse(
                            output, 200, "OK", "text/html; charset=utf-8", buildSourcesHtml(),
                            setCookie = sessionCookieHeader, noStore = true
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
                            LanConfigHtmlPages.renderOrderHtml(prefillTitle = prefillTitle, prefillYear = prefillYear),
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
                            LanConfigHtmlPages.renderOrderHtml(successMessage = okMsg, errorMessage = errMsg)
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
                            LanConfigHtmlPages.renderPlayHtml(prefillQuery = prefillQuery),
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
                            LanConfigHtmlPages.renderPlayHtml(successMessage = okMsg, errorMessage = errMsg)
                        )
                    }
                    method == "GET" && path == "/remote" -> {
                        writeResponse(
                            output,
                            200,
                            "OK",
                            "text/html; charset=utf-8",
                            LanConfigHtmlPages.renderRemoteHtml(),
                            setCookie = sessionCookieHeader
                        )
                    }
                    method == "GET" && path == "/pick" -> {
                        writeResponse(
                            output,
                            200,
                            "OK",
                            "text/html; charset=utf-8",
                            LanConfigHtmlPages.renderMovieNightPickerHtml(),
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
                        // Same TV-approval policy as /api/export-setup: no approval, no credential-bearing URLs.
                        val (syncApproved, _) = evaluateKeyApproval(queryParamsForAuth, headers)
                        val creds = keyStore.getCredentials()
                        val scraperArray = JSONArray()
                        creds.scraperBaseUrls.forEach { u ->
                            disclosableUrlOrNull(u, syncApproved)?.let { scraperArray.put(it) }
                        }
                        val syncJson = JSONObject().put("scraperUrls", scraperArray)
                        disclosableUrlOrNull(creds.homeCacheServerUrl, syncApproved)?.let {
                            syncJson.put("homeCacheUrl", it)
                        }
                        writeResponse(
                            output,
                            200,
                            "OK",
                            "application/json; charset=utf-8",
                            syncJson.toString()
                        )
                    }
                    method == "GET" && path == "/diagnostics" -> {
                        writeResponse(
                            output,
                            200,
                            "OK",
                            "text/html; charset=utf-8",
                            LanConfigHtmlPages.renderDiagnosticsHtml(),
                            setCookie = sessionCookieHeader,
                            noStore = true
                        )
                    }
                    method == "GET" && path == "/api/diagnostics" -> {
                        writeResponse(
                            output,
                            200,
                            "OK",
                            "application/json; charset=utf-8",
                            FlightRecorder.exportJson().toString(2),
                            noStore = true
                        )
                    }
                    method == "GET" && path == "/api/diagnostics.txt" -> {
                        writeResponse(
                            output,
                            200,
                            "OK",
                            "text/plain; charset=utf-8",
                            FlightRecorder.exportText(),
                            noStore = true
                        )
                    }
                    method == "POST" && path == "/api/diagnostics/clear" -> {
                        FlightRecorder.clear()
                        writeResponse(
                            output,
                            200,
                            "OK",
                            "application/json; charset=utf-8",
                            """{"ok":true,"message":"Flight log cleared."}""",
                            noStore = true
                        )
                    }
                    method == "GET" && path == "/api/export-setup" -> {
                        val (keysApproved, keyExportStatus) = evaluateKeyApproval(queryParamsForAuth, headers)
                        val creds = keyStore.getCredentials()
                        val scraperArray = JSONArray()
                        // URLs can embed credentials (addon tokens, webhook secrets): without approval
                        // they are omitted entirely (field absent, never ""), same as the API keys,
                        // so importing the backup elsewhere cannot be mistaken for "clear this value".
                        var omittedUrlFields = 0
                        creds.scraperBaseUrls.forEach {
                            val u = disclosableUrlOrNull(it, keysApproved)
                            if (u == null) omittedUrlFields++ else scraperArray.put(u)
                        }
                        val backupJson = JSONObject()
                            .put("schema", "glassplayer-setup-v1")
                            .put("keysIncluded", keysApproved)
                            .put("scraperUrls", scraperArray)
                            .put("watchRegion", creds.watchRegion)
                            .put("preferredSubtitleLang", creds.preferredSubtitleLang)
                            .put("preferredAudioLang", creds.preferredAudioLang)
                            .put("tvSupportsDolbyVision", creds.tvSupportsDolbyVision)
                        listOf(
                            "homeCacheUrl" to creds.homeCacheServerUrl,
                            "smartLightsWebhook" to creds.smartLightsWebhookUrl,
                            "watchPartyRelay" to creds.watchPartyRelayUrl
                        ).forEach { (field, value) ->
                            val u = disclosableUrlOrNull(value, keysApproved)
                            if (u != null) backupJson.put(field, u) else omittedUrlFields++
                        }
                        if (omittedUrlFields > 0) backupJson.put("credentialUrlsOmitted", omittedUrlFields)
                        keyExportStatus?.let { backupJson.put("keyExport", it) }
                        if (keysApproved) {
                            creds.rdAccessToken?.takeIf { it.isNotBlank() }?.let { backupJson.put("rdApiKey", it) }
                            creds.torBoxApiKey.takeIf { it.isNotBlank() }?.let { backupJson.put("torBoxApiKey", it) }
                            creds.allDebridApiKey.takeIf { it.isNotBlank() }?.let { backupJson.put("allDebridApiKey", it) }
                            creds.premiumizeApiKey.takeIf { it.isNotBlank() }?.let { backupJson.put("premiumizeApiKey", it) }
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
                            // A backup without keys (keysIncluded != true) never carried secret-bearing
                            // values: absent OR empty ("" / [] from older builds) must not wipe stored ones.
                            val backupHasKeys = json.optBoolean("keysIncluded", false)
                            // Same lock as /save: the stored-list merge and every write below are one critical section.
                            val (updated, newRevision) = synchronized(saveLock) {
                            val storedForImport = keyStore.getCredentials()
                            val importedScraper = if (json.has("scraperUrls")) {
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
                            val scraperUrls = when {
                                importedScraper == null -> null
                                backupHasKeys -> importedScraper
                                importedScraper.isEmpty() -> null
                                // Key-less: take the plain URLs, keep stored credential-bearing addons.
                                else -> (storedForImport.scraperBaseUrls.filter { isCredentialBearingUrl(it) } + importedScraper).distinct()
                            }
                            /** Value to write for a URL field, or null to leave the stored one untouched. */
                            fun importedUrl(field: String): String? {
                                if (!json.has(field) || json.isNull(field)) return null
                                val v = json.optString(field).trim()
                                return if (v.isEmpty() && !backupHasKeys) null else v
                            }

                            json.optString("rdApiKey").trim().takeIf { it.isNotEmpty() }?.let {
                                keyStore.setRdApiKey(it)
                            }
                            json.optString("torBoxApiKey").trim().takeIf { it.isNotEmpty() }?.let {
                                keyStore.saveTorBoxApiKey(it)
                            }
                            json.optString("allDebridApiKey").trim().takeIf { it.isNotEmpty() }?.let {
                                keyStore.saveAllDebridApiKey(it)
                            }
                            json.optString("premiumizeApiKey").trim().takeIf { it.isNotEmpty() }?.let {
                                keyStore.savePremiumizeApiKey(it)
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
                            importedUrl("homeCacheUrl")?.let { keyStore.setHomeCacheServerUrl(it) }
                            importedUrl("smartLightsWebhook")?.let { keyStore.setSmartLightsWebhookUrl(it) }
                            importedUrl("watchPartyRelay")?.let { keyStore.setWatchPartyRelayUrl(it) }
                            // A restore always invalidates every open form, even if only key fields changed.
                            keyStore.bumpConfigRevision()
                            keyStore.getCredentials() to keyStore.getConfigRevision()
                            }
                            onConfigSaved?.invoke(updated)
                            writeResponse(
                                output,
                                200,
                                "OK",
                                "application/json; charset=utf-8",
                                """{"ok":true,"revision":$newRevision,"message":"Setup restored to this TV. Reload the companion page before entering more keys."}""",
                                noStore = true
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

    // ---- /save: write-only credential URLs ------------------------------------------------------
    //
    // Root cause this replaces: the form used to show REDACTED values and /save accepted them back
    // as values (placeholder round-trip). Redaction + round-trip can never be both leak-free and
    // loss-free. Now credential-bearing URLs are write-only: the page lists stored entries as
    // (ID, safe label) rows and /save only ever receives operations on IDs, never a stored value.
    //
    // ID choice: an entry ID is its decimal index in the stored addon list. That is only valid
    // together with the config revision embedded in the same form: every write of these settings
    // bumps the revision, and /save rejects any other revision, so an index can never point at a
    // different entry than the one the user saw (delete-one-keep-other, reorder, concurrent edit).
    // Single-valued URL settings use their field name as the ID.
    //   scraper_keep=<id> (repeated)   keep entry; omitted while scraper_list_present=1 = delete
    //   scraper_replace_<id>=<url>     replace a kept entry in place (order preserved)
    //   scraper_urls=<urls>            add new entries (appended)
    //   <field>=<url> / <field>_clear=1  replace / clear a single-valued URL; blank = keep

    /**
     * The ONE lock for the revision and the settings it protects: /save (validate+plan+apply),
     * /api/import-setup (apply) and form snapshots all hold it, so a revision can never be checked
     * against data another writer is changing.
     */
    internal val saveLock = Any()

    /** Credentials and the revision they were read at; always taken under [saveLock]. */
    internal class FormSnapshot(
        val creds: HubCredentials,
        val backupRdApiKey: String?,
        val skipListUrl: String,
        val revision: Long
    )

    internal fun snapshotForForm() = FormSnapshot(
        creds = keyStore.getCredentials(),
        backupRdApiKey = keyStore.getBackupRdApiKey(),
        skipListUrl = currentFamilySkipListUrl(),
        revision = keyStore.getConfigRevision()
    )

    private sealed class SavePlan {
        class Rejected(val status: Int, val statusText: String, val message: String) : SavePlan()

        /** Fully validated; null URL values mean "leave the stored value alone", "" means clear. */
        class Accepted(
            val scraperUrls: List<String>?,
            val invalidAddonCount: Int,
            val singleUrls: Map<String, String>,
            val invalidSkipListUrl: Boolean
        ) : SavePlan()
    }

    private fun planSave(pairs: List<Pair<String, String>>): SavePlan {
        fun bad(message: String) = SavePlan.Rejected(400, "Bad Request", message)

        val once = SINGLE_URL_FIELDS.flatMap { listOf(it, it + "_clear") } + listOf("revision", "scraper_list_present")
        if (once.any { name -> pairs.count { it.first == name } > 1 }) return bad("Duplicate form field. Nothing was saved.")

        val submittedRevision = pairs.firstOrNull { it.first == "revision" }?.second?.trim()?.toLongOrNull()
        if (submittedRevision == null || submittedRevision != keyStore.getConfigRevision()) {
            return SavePlan.Rejected(409, "Conflict", STALE_FORM_MESSAGE)
        }

        // Addon list: resolve IDs against the stored list; unknown/duplicate IDs reject everything.
        val stored = keyStore.getCredentials().scraperBaseUrls
        val listPresent = pairs.any { it.first == "scraper_list_present" && it.second.trim() == "1" }
        val keepRaw = pairs.filter { it.first == "scraper_keep" }.map { it.second.trim() }
        val replacePairs = pairs.filter { it.first.startsWith(REPLACE_PREFIX) }
        if (!listPresent && (keepRaw.isNotEmpty() || replacePairs.isNotEmpty())) return bad("Malformed addon list. Nothing was saved.")
        fun parseId(raw: String): Int? = raw.toIntOrNull()?.takeIf { it in stored.indices && it.toString() == raw }
        val keep = HashSet<Int>()
        for (raw in keepRaw) {
            val id = parseId(raw) ?: return bad("Unknown addon entry. Nothing was saved.")
            if (!keep.add(id)) return bad("Duplicate addon entry. Nothing was saved.")
        }
        val replacements = HashMap<Int, String>()
        val seenReplace = HashSet<Int>()
        for ((name, value) in replacePairs) {
            val id = parseId(name.removePrefix(REPLACE_PREFIX)) ?: return bad("Unknown addon entry. Nothing was saved.")
            if (!seenReplace.add(id)) return bad("Duplicate addon entry. Nothing was saved.")
            val newValue = value.trim()
            if (newValue.isEmpty()) continue // blank = keep as is
            if (looksLikePlaceholder(newValue)) return bad(PLACEHOLDER_MESSAGE)
            if (listPresent && id !in keep) return bad("Cannot replace a removed addon. Nothing was saved.")
            replacements[id] = newValue
        }
        val additions = pairs.filter { it.first == "scraper_urls" }
            .flatMap { it.second.split('\n', '\r', ',') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (additions.any { looksLikePlaceholder(it) }) return bad(PLACEHOLDER_MESSAGE)

        var invalidAddonCount = 0
        val resolved = ArrayList<String>()
        for ((i, url) in stored.withIndex()) {
            if (listPresent && i !in keep) continue
            val replacement = replacements[i]
            if (replacement == null) {
                resolved.add(url)
            } else {
                val normalized = normalizeAddonInputUrl(replacement)
                if (normalized != null) resolved.add(normalized) else { invalidAddonCount++; resolved.add(url) }
            }
        }
        for (entry in additions) {
            val normalized = normalizeAddonInputUrl(entry)
            if (normalized != null) resolved.add(normalized) else invalidAddonCount++
        }
        val newList = resolved.distinct()

        // Single-valued URLs: blank = keep, value = replace, <field>_clear=1 = delete.
        val singles = LinkedHashMap<String, String>()
        var invalidSkipListUrl = false
        for (field in SINGLE_URL_FIELDS) {
            val newValue = pairs.firstOrNull { it.first == field }?.second?.trim().orEmpty()
            val clear = pairs.firstOrNull { it.first == field + "_clear" }?.second?.trim() == "1"
            if (newValue.isNotEmpty() && looksLikePlaceholder(newValue)) return bad(PLACEHOLDER_MESSAGE)
            if (clear && newValue.isNotEmpty()) return bad("Conflicting instructions for one setting. Nothing was saved.")
            if (!clear && newValue.isEmpty()) continue // blank = keep the stored value
            val value = if (clear) "" else newValue
            if (field == "family_skip_list_url") {
                val validated = validateFamilySkipListUrl(value)
                if (validated == null) invalidSkipListUrl = true else singles[field] = validated
            } else {
                singles[field] = value
            }
        }
        return SavePlan.Accepted(
            scraperUrls = if (newList == stored) null else newList,
            invalidAddonCount = invalidAddonCount,
            singleUrls = singles,
            invalidSkipListUrl = invalidSkipListUrl
        )
    }

    /** Writes a plan that [planSave] already validated; nothing here can reject. */
    private fun applySave(plan: SavePlan.Accepted, params: Map<String, String>): Boolean {
        val rdKeySaved = params["rd_api_key"]?.trim()?.takeIf { it.isNotEmpty() }?.let { keyStore.setRdApiKey(it) } != null
        params["rd_backup_api_key"]?.trim()?.takeIf { it.isNotEmpty() }?.let { keyStore.setBackupRdApiKey(it) }
        params["torbox_api_key"]?.trim()?.takeIf { it.isNotEmpty() }?.let { keyStore.saveTorBoxApiKey(it) }
        params["alldebrid_api_key"]?.trim()?.takeIf { it.isNotEmpty() }?.let { keyStore.saveAllDebridApiKey(it) }
        params["premiumize_api_key"]?.trim()?.takeIf { it.isNotEmpty() }?.let { keyStore.savePremiumizeApiKey(it) }

        keyStore.updateFromLanConfig(
            openAiKey = params["openai_key"],
            tmdbKey = params["tmdb_key"],
            subdlKey = params["subdl_key"],
            openSubtitlesKey = params["opensubtitles_key"],
            scraperUrls = plan.scraperUrls,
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
        params["preferred_audio_lang"]?.trim()?.takeIf { it.isNotEmpty() }?.let { keyStore.setPreferredAudioLang(it) }
        plan.singleUrls["home_cache_url"]?.let { keyStore.setHomeCacheServerUrl(it) }
        plan.singleUrls["smart_lights_webhook"]?.let { keyStore.setSmartLightsWebhookUrl(it) }
        plan.singleUrls["watch_party_relay"]?.let { keyStore.setWatchPartyRelayUrl(it) }
        plan.singleUrls["family_skip_list_url"]?.let { saveFamilySkipListUrl(it) }
        // A freshly saved RD key + no addon links of the user's own: build film sources from the cached config.
        // User links (including ones added in this same save) are never touched; no network here.
        if (rdKeySaved) AutoSourceLinks.ensure(keyStore, sourceConfigProvider?.invoke())
        // Every successful /save invalidates all other open forms (the skip list lives outside the store).
        keyStore.bumpConfigRevision()
        return rdKeySaved
    }

    /**
     * Single TV-approval decision for every companion response that can carry credentials.
     * Keys/credential-bearing URLs leave the TV only with `includeKeys=1` plus a one-time, on-TV
     * approved code; otherwise the response is built WITHOUT them. Returns (approved, status).
     */
    private fun evaluateKeyApproval(params: Map<String, String>, headers: Map<String, String>): Pair<Boolean, String?> {
        val includeKeys = params["includeKeys"] == "1" || params["includeKeys"].equals("true", ignoreCase = true)
        if (!includeKeys) return false to null
        val confirmCode = params["confirm"]?.trim() ?: headers[EXPORT_CONFIRM_HEADER]?.trim()
        if (!confirmCode.isNullOrEmpty()) {
            return if (keyExportConfirmation.consume(confirmCode)) true to null else false to "invalid_confirmation"
        }
        keyExportConfirmation.requestApproval()
        return false to "approval_required"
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

    private fun tokensMatch(candidate: String?): Boolean {
        if (candidate.isNullOrEmpty()) return false
        val now = clock()
        if (now > sessionExpiresAtMs) return false
        val ok = MessageDigest.isEqual(
            candidate.toByteArray(StandardCharsets.UTF_8),
            sessionToken.toByteArray(StandardCharsets.UTF_8)
        )
        if (ok) sessionExpiresAtMs = now + sessionTtlMs
        return ok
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

    private fun isSameOriginAllowed(
        headers: Map<String, String>,
        hasValidSessionCookie: Boolean = false
    ): Boolean {
        val origin = headers["origin"]?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        if (origin.equals("null", ignoreCase = true)) {
            return hasValidSessionCookie
        }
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
            append("Referrer-Policy: same-origin\r\n")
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
        /** Idle TTL of the phone setup session (sliding; refreshed by each authorized request). */
        const val SESSION_TTL_MS = 30L * 60L * 1000L
        const val EXPORT_CONFIRM_HEADER = "x-glassplayer-export-confirm"

        /**
         * True when the URL carries something [FlightRecorder.redact] would strip (userinfo, query,
         * path tokens). Such URLs may embed credentials, so they never leave the TV unapproved.
         */
        internal fun isCredentialBearingUrl(raw: String): Boolean {
            val t = raw.trim()
            if (t.isEmpty()) return false
            // WHITELIST: only an exact http(s)://host[:port][/] is plain; everything else is credential-bearing.
            return !PLAIN_URL_REGEX.matches(t)
        }

        private const val HOSTPORT_PATTERN = """(\[[0-9A-Fa-f:.]+\]|[A-Za-z0-9._-]+)(:[0-9]{1,5})?"""
        private val PLAIN_URL_REGEX = Regex("(?i)https?://$HOSTPORT_PATTERN/?")
        private val LABEL_HOSTPORT_REGEX = Regex(HOSTPORT_PATTERN)

        /**
         * Display-only label for the setup page's entry rows: scheme + host[:port], with the path,
         * query, fragment and userinfo (anything before the LAST '@') dropped. Anything that does
         * not parse as a strict http(s) URI -> "hidden". It is NEVER accepted back as a value.
         */
        internal fun safeUrlLabel(raw: String): String {
            val t = raw.trim()
            val uri = try {
                java.net.URI(t)
            } catch (_: java.net.URISyntaxException) {
                return HIDDEN_LABEL
            }
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return HIDDEN_LABEL
            val authority = uri.rawAuthority ?: return HIDDEN_LABEL
            // Any '@' outside the parsed authority makes the authority boundary ambiguous.
            if (t.count { it == '@' } != authority.count { it == '@' }) return HIDDEN_LABEL
            if (authority.any { it == '\\' || it == '%' }) return HIDDEN_LABEL
            val hostPort = authority.substringAfterLast('@')
            if (!LABEL_HOSTPORT_REGEX.matches(hostPort)) return HIDDEN_LABEL
            return "$scheme://$hostPort"
        }

        private const val HIDDEN_LABEL = "hidden"
        private const val REPLACE_PREFIX = "scraper_replace_"
        private val SINGLE_URL_FIELDS = listOf("home_cache_url", "smart_lights_webhook", "watch_party_relay", "family_skip_list_url")
        private const val PLACEHOLDER_MESSAGE =
            "A submitted URL looks like a redacted placeholder. Credential URLs are write-only: paste the real URL or leave the field blank. Nothing was saved."
        internal const val STALE_FORM_MESSAGE =
            "This setup page is out of date (the TV settings changed after it was opened). Reload the page and try again. Nothing was saved."

        /** True for anything shaped like a redaction marker, so it can never be stored as a URL. */
        private fun looksLikePlaceholder(value: String): Boolean = value.contains("[redacted]", ignoreCase = true)

        /**
         * Disclosure policy for a URL leaving the TV in a JSON response: the URL itself when approved
         * (or not credential-bearing), otherwise null (the field is omitted, never blanked).
         */
        internal fun disclosableUrlOrNull(url: String, keysApproved: Boolean): String? =
            if (keysApproved || !isCredentialBearingUrl(url)) url else null

        private fun newSessionToken(): String {
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
        private const val MAX_BODY_BYTES = 64 * 1024
        private const val MAX_LINE_BYTES = 8 * 1024
        private const val MAX_HEADERS = 64
        private const val MAX_CLIENT_THREADS = 8
        private const val MAX_CLIENT_QUEUE_SIZE = 32
        private const val REQUEST_DEADLINE_MS = 5_000L
        private const val MAX_PICK_TITLES = 32
        private const val MAX_VOTERS_PER_TITLE = 16
        private const val MAX_SKIP_LIST_URL_LENGTH = 2048
        private val PROTECTED_HTML_PATHS = setOf("/", "/index.html", "/order", "/play", "/remote", "/pick", "/diagnostics")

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
                return isPrivateOrReservedAddress(addr)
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

        /**
         * Returns `true` if [addr] is a loopback, link-local, site-local, multicast, unspecified,
         * RFC1918, CGNAT, ULA, NAT64-to-private, or IPv4-mapped-private address.
         * Shared by URL validation and DNS-resolution anti-SSRF guards.
         */
        fun isPrivateOrReservedAddress(addr: InetAddress): Boolean {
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
                return false
            }
            return true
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

        /** Every decoded key/value pair in order, duplicates preserved (the map form keeps only the last). */
        internal fun parseFormPairs(body: String): List<Pair<String, String>> {
            if (body.isBlank()) return emptyList()
            val result = ArrayList<Pair<String, String>>()
            for (pair in body.split('&')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val rawKey = pair.substring(0, eq)
                val rawValue = pair.substring(eq + 1)
                val key = runCatching { URLDecoder.decode(rawKey, "UTF-8") }.getOrElse { rawKey }
                val value = runCatching { URLDecoder.decode(rawValue, "UTF-8") }.getOrElse { rawValue }
                result.add(key to value)
            }
            return result
        }

        fun parseFormUrlEncoded(body: String): Map<String, String> {
            val result = LinkedHashMap<String, String>()
            for ((k, v) in parseFormPairs(body)) result[k] = v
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
    }
}
