package com.glassplayer.tv.hub.data

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone pages follow the phone's language; an Arabic phone gets RTL Arabic with no English labels. */
class LanPageI18nTest {
    private class Store : CredentialStore {
        override fun getCredentials() = HubCredentials()
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun updateFromLanConfig(
            openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
            scraperUrls: List<String>?, watchRegion: String?
        ) {}
    }

    private val full = HubCredentials(
        rdAccessToken = "abcd1234",
        tmdbApiKey = "abc",
        scraperBaseUrls = listOf("https://a.example/x"),
        homeCacheServerUrl = "http://10.0.0.2:8780",
        preferredSubtitleLang = "ar"
    )

    private fun form(creds: HubCredentials, outcome: AutoSourceOutcome? = null, invalid: Int = 0, badList: Boolean = false, build: Boolean = false) =
        LanMoreOptionsPage.render(
            creds = creds, currentSkipListUrl = "https://example.com/a.edl",
            saved = true, invalidAddonCount = invalid, invalidSkipListUrl = badList,
            canBuildFilmSource = build, buildOutcome = outcome
        )

    private fun everyPage(): List<String> = buildList {
        add(LanConfigHtmlPages.renderScanQrRequiredHtml())
        add(LanConnectPages.renderConnectHtml())
        listOf(PHONE_EMPTY_MESSAGE, PHONE_UNKNOWN_MESSAGE, PHONE_BAD_LINK_MESSAGE, BAD_BACKUP_MESSAGE)
            .forEach { add(LanConnectPages.renderConnectHtml(it)) }
        add(LanConnectPages.renderConnectedHtml())
        add(LanConnectPages.renderConnectedHtml(hasSource = false))
        add(LanConnectPages.renderSpentHtml())
        add(form(full))
        add(form(full.copy(autoFilmSources = true)))
        add(form(HubCredentials()))
        add(form(HubCredentials(rdAccessToken = "abcd1234")))
        add(form(HubCredentials(rdAccessToken = "abcd1234"), build = true))
        add(form(full, invalid = 2))
        add(form(full, badList = true))
        AutoSourceOutcome.entries.forEach { add(form(full, outcome = it)) }
        add(LanConfigHtmlPages.renderOrderHtml())
        add(LanConfigHtmlPages.renderOrderHtml(prefillTitle = "مثال", prefillYear = "2001"))
        add(LanConfigHtmlPages.renderOrderHtml(successMessage = "Queued on Real-Debrid."))
        add(LanConfigHtmlPages.renderOrderHtml(errorMessage = "Please paste a magnet link or 40-char infoHash."))
        add(LanConfigHtmlPages.renderOrderHtml(errorMessage = "Failed to queue magnet on Real-Debrid."))
        add(LanConfigHtmlPages.renderPlayHtml())
        add(LanConfigHtmlPages.renderPlayHtml(successMessage = "Sent to GlassPlayer TV."))
        add(LanConfigHtmlPages.renderPlayHtml(successMessage = "Sent to TV: مثال"))
        add(LanConfigHtmlPages.renderPlayHtml(errorMessage = "Please enter a movie/show name or paste an IMDb / TMDB link."))
        add(LanConfigHtmlPages.renderPlayHtml(errorMessage = "Could not open on TV."))
        add(LanConfigHtmlPages.renderRemoteHtml())
        add(LanConfigHtmlPages.renderMovieNightPickerHtml())
        add(LanConfigHtmlPages.renderDiagnosticsHtml())
        add(LanConfigHtmlPages.renderSaveRejectedHtml(LanConfigServer.STALE_FORM_MESSAGE))
        add(LanConfigHtmlPages.renderSaveRejectedHtml(LanConfigServer.SPENT_LINK_MESSAGE))
        add(LanConfigHtmlPages.renderSaveRejectedHtml("Duplicate form field. Nothing was saved."))
        add(LanMoreOptionsPage.render(full, "", saved = true, linkSpent = true))
    }

    private val bidiControls = Regex("[\u2066\u2068\u2069]")
    private val allowedTokens = Regex(
        "https?://\\S+|&#?\\w+;|" +
            "real-debrid\\.com/apitoken|torbox\\.app/settings|alldebrid\\.com/apikeys|" +
            "premiumize\\.me/account|themoviedb\\.org|subdl\\.com|ntfy\\.sh|" +
            "GP-ABCD-1234|Home Assistant|Real-Debrid|GlassPlayer|OpenSubtitles|" +
            "AllDebrid|Premiumize|TorBox|Debrid|OpenAI|Stremio|Netflix|Apple|" +
            "SubDL|Trakt|Dolby|Vision|Govee|TMDB|IMDb|JSON|HTTPS|HTTP|HDR|URL|TXT|EDL|API|VPN|LAN|NAS|Hue",
        RegexOption.IGNORE_CASE
    )
    private val englishWord = Regex("[A-Za-z]{3,}")

    private fun stripAllowed(text: String): String =
        text.replace(bidiControls, "").replace(allowedTokens, " ")

    private fun extractVisibleTextAndAttrs(html: String): List<String> {
        val markup = html.replace(Regex("(?s)<script.*?</script>|<style.*?</style>"), "<x></x>")
        val visible = Regex("(?<=>)[^<>]+(?=<)").findAll(markup).map { it.value }
        val attrs = Regex("""\b(?:placeholder|title|alt|aria-label)="([^"]*)"""").findAll(markup).map { it.groupValues[1] }
        return (visible + attrs).toList()
    }

    private fun leftovers(html: String): List<String> {
        val visibleAndAttrs = extractVisibleTextAndAttrs(html)
        val scripts = Regex("(?s)<script.*?</script>").findAll(html).joinToString("\n") { it.value }
        val jsExpression = Regex("""^\s*\+|\+\s*$""") // code between two string literals, not a label
        val spoken = Regex("""(?:textContent = |innerHTML = |\? |: |\|\| |alert\(|prompt\(|Error\()'((?:\\.|[^'\\\n])*)'""")
            .findAll(scripts).map { it.groupValues[1].replace(Regex("<[^>]*>?"), " ") }
            .filter { !it.startsWith("&") && (' ' in it.trim() || it.firstOrNull()?.isUpperCase() == true) && it != "POST" }
            .filterNot { jsExpression.containsMatchIn(it) }
        return (visibleAndAttrs + spoken)
            .filter { englishWord.containsMatchIn(stripAllowed(it)) }
            .toList()
    }

    @Test
    fun acceptLanguagePicksArabicOrEnglish() {
        assertEquals(PageLang.AR, PageLang.fromAcceptLanguage("ar-KW,ar;q=0.9,en;q=0.8"))
        assertEquals(PageLang.EN, PageLang.fromAcceptLanguage("en-US,ar;q=0.5"))
        assertEquals(PageLang.AR, PageLang.fromAcceptLanguage("fr-FR, ar;q=0.8"))
        assertEquals(PageLang.EN, PageLang.fromAcceptLanguage("fr-FR"))
        assertEquals(PageLang.EN, PageLang.fromAcceptLanguage(null))
    }

    @Test
    fun arabicPagesAreRtlWithNoEnglishWordsOutsideAllowList() {
        val failures = everyPage().flatMapIndexed { i, page ->
            val html = LanPageI18n.localizeHtml(page, PageLang.AR)
            assertTrue("page $i", html.contains("<html lang=\"ar\" dir=\"rtl\">"))
            leftovers(html).map { "page $i: ${it.trim()}" }
        }
        assertTrue(failures.distinct().joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun everyTemplateTextAndAttributeHasArabicKey() {
        val urlLine = Regex("https?://\\S+")
        val missing = everyPage().flatMapIndexed { i, page ->
            extractVisibleTextAndAttrs(page)
                .map { it.trim() }
                .filter { it.isNotEmpty() && Regex("[A-Za-z]{2,}").containsMatchIn(it) }
                .filterNot { s -> s.lines().all { it.trim().matches(urlLine) } }
                .filter { LanPageI18n.translate(it) == null }
                .map { "page $i missing key: $it" }
        }
        assertTrue(missing.distinct().joinToString("\n"), missing.isEmpty())
    }

    @Test
    fun everyServerMessageHasCleanArabicTranslation() {
        val serverMessages = listOf(
            PHONE_EMPTY_MESSAGE,
            PHONE_UNKNOWN_MESSAGE,
            PHONE_BAD_LINK_MESSAGE,
            BAD_BACKUP_MESSAGE,
            LanConnectPages.SPENT_HEADING,
            LanConnectPages.SPENT_BODY,
            LanConfigServer.SPENT_LINK_MESSAGE,
            LanConfigServer.STALE_FORM_MESSAGE,
            "Duplicate form field. Nothing was saved.",
            "Malformed addon list. Nothing was saved.",
            "Unknown addon entry. Nothing was saved.",
            "Duplicate addon entry. Nothing was saved.",
            "Cannot replace a removed addon. Nothing was saved.",
            "Conflicting instructions for one setting. Nothing was saved.",
            "A submitted URL looks like a redacted placeholder. Credential URLs are write-only: paste the real URL or leave the field blank. Nothing was saved.",
            "Unauthorized. Scan the QR code on your TV to open an authorized session.",
            "Cross-origin request blocked.",
            "Invalid Host header.",
            "Not Found",
            "Bad Request",
            "Request Timeout",
            "Too many headers",
            "Header line too long",
            "Request body too large",
            "Please paste a magnet link or 40-char infoHash.",
            "Real-Debrid ordering is not active on this TV right now.",
            "Queued on Real-Debrid.",
            "Failed to queue magnet on Real-Debrid.",
            "Please enter a movie/show name or paste an IMDb / TMDB link.",
            "Send to TV is not active on this TV right now.",
            "Sent to GlassPlayer TV.",
            "Could not open on TV.",
            "Unsupported or missing remote command.",
            "Remote control is not active on this TV right now.",
            "Remote command failed.",
            "Watch Party unavailable",
            "Failed",
            "OK",
            "Setup restored to this TV. To change more, scan the new code on your TV.",
            "Flight log cleared."
        )
        val failures = serverMessages.mapNotNull { msg ->
            val ar = LanPageI18n.translate(msg) ?: return@mapNotNull "untranslated: $msg"
            if (englishWord.containsMatchIn(stripAllowed(ar))) "english leak in [$msg] -> $ar" else null
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun spentSaveRejectedReusesConnectSpentPageAndAriaLabelsTranslate() {
        assertEquals(
            LanConnectPages.renderSpentHtml(),
            LanConfigHtmlPages.renderSaveRejectedHtml(LanConfigServer.SPENT_LINK_MESSAGE)
        )
        assertTrue(LanConfigHtmlPages.renderScanQrRequiredHtml().contains(LanConnectPages.SPENT_HEADING))

        val arabicPlay = LanPageI18n.localizeHtml(LanConfigHtmlPages.renderPlayHtml(), PageLang.AR)
        assertTrue(arabicPlay.contains("aria-label=\"اسم الفيلم أو المسلسل\""))
        assertFalse(arabicPlay.contains("aria-label=\"Movie or show name\""))
        assertNotNull(LanPageI18n.translate("Magnet link"))
    }

    @Test
    fun englishIsTheDefaultAndEveryPageIsSizedForAPhone() {
        for (page in everyPage()) {
            for (lang in PageLang.entries) {
                val html = LanPageI18n.localizeHtml(page, lang)
                assertTrue(html.contains("width=device-width"))
                assertTrue(html.contains("font-size: 16px !important"))
                assertTrue(html.contains("min-height: 44px"))
            }
            val en = LanPageI18n.localizeHtml(page, PageLang.EN)
            assertTrue(en.contains("<html lang=\"en\">"))
            assertFalse(en.contains("dir=\"rtl\""))
        }
    }

    @Test
    fun userValuesAreNeverTranslated() {
        val html = LanPageI18n.localizeHtml(LanConfigHtmlPages.renderPlayHtml(prefillQuery = "Play"), PageLang.AR)
        assertTrue(html.contains("value=\"Play\""))
    }

    /** An English TV builds replies in English; an Arabic phone must still read every one of them in Arabic. */
    @Test
    fun everyEnglishTvReplyHasArabicWording() {
        val xml = listOf("src/main/res", "app/src/main/res")
            .map { java.io.File("$it/values/strings_d7_phone.xml") }.first { it.exists() }.readText()
        val replies = Regex("""<string name="(\w+)">(.*?)</string>""").findAll(xml)
            .map { it.groupValues[2].replace("\\\"", "\"").replace("%1\$s", "+10s").replace("%2\$s", "queued") }
            .toList()
        assertTrue(replies.size > 20)
        assertEquals(emptyList<String>(), replies.filter { LanPageI18n.translate(it) == null })

        val banner = LanConfigHtmlPages.renderPlayHtml(successMessage = "Sent to TV: Example Film")
        assertTrue(LanPageI18n.localizeHtml(banner, PageLang.AR).contains("أُرسل إلى التلفزيون: \u2068Example Film\u2069"))
        val nowPlaying = """{"active":true,"title":"Example Film","subtitle":"External Stream"}"""
        val arabic = LanPageI18n.localizeBody("application/json", nowPlaying, PageLang.AR)
        assertTrue(arabic.contains("Example Film") && arabic.contains("بث خارجي"))
    }

    /** Text built in the TV's language passed straight through to an English phone on an Arabic TV. */
    @Test
    fun repliesToAPhoneAreBuiltInEnglishNotInTheTvsLanguage() {
        val main = listOf("src/main", "app/src/main").map { java.io.File(it) }.first { it.isDirectory }
        val tvWorded = Regex("""(\bstr\(|applicationContext\.getString\(|(?<![.\w])errorText\(it, )R\.string\.phone_""")
        val leaks = listOf("MainActivity.kt", "hub/ui/HubViewModelSocialAndOps.kt").flatMap { path ->
            java.io.File(main, "java/com/glassplayer/tv/$path").readLines().filter { tvWorded.containsMatchIn(it) }
        }
        assertEquals(emptyList<String>(), leaks)

        val errors = java.io.File(main, "res/values").listFiles().orEmpty().flatMap { file ->
            Regex("""<string name="error_(?:network|debrid|rd)\w*">(.*?)</string>""")
                .findAll(file.readText()).map { it.groupValues[1].replace("%1\$d", "502") }.toList()
        }
        assertTrue(errors.size >= 11)
        assertEquals(emptyList<String>(), errors.filter { LanPageI18n.translate(it) == null })
    }

    @Test
    fun serverAnswersInThePhonesLanguage() {
        val server = LanConfigServer(keyStore = Store(), port = 0, requireSessionToken = false)
        val http = OkHttpClient()
        fun call(path: String, language: String?, post: String? = null): String {
            val request = Request.Builder().url("http://127.0.0.1:${server.boundPort}$path")
            if (language != null) request.header("Accept-Language", language)
            if (post != null) request.post(post.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            return http.newCall(request.build()).execute().use { it.body!!.string() }
        }
        try {
            server.start()
            val arabic = call("/more", "ar-KW")
            assertTrue(arabic.contains("dir=\"rtl\""))
            assertTrue(arabic.contains("حفظ على التلفزيون"))
            assertFalse(arabic.contains(">Save to TV<"))
            val english = call("/more", "en")
            assertTrue(english.contains("<html lang=\"en\">"))
            assertTrue(english.contains(">Save to TV<"))
            assertTrue(call("/api/remote-cmd", "ar", "cmd=nope").contains("أمر الريموت"))
            assertTrue(call("/api/remote-cmd", "en", "cmd=nope").contains("Unsupported or missing remote command."))
        } finally {
            server.stop()
        }
    }
}
