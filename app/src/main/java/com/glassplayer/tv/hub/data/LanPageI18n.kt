package com.glassplayer.tv.hub.data

import org.json.JSONObject

/** Languages the phone setup pages are served in. Anything else falls back to English. */
internal enum class PageLang(val code: String, val dir: String) {
    EN("en", "ltr"),
    AR("ar", "rtl");

    companion object {
        /** The phone's language when it names a supported one, else the TV UI language [tvTag], else English. */
        fun select(header: String?, tvTag: String): PageLang =
            supportedIn(header)
                ?: entries.firstOrNull { it.code == tvTag.substringBefore('-').lowercase() }
                ?: EN

        fun fromAcceptLanguage(header: String?): PageLang = supportedIn(header) ?: EN

        /** The preferred supported language from `Accept-Language` (highest q, first wins on a tie). */
        private fun supportedIn(header: String?): PageLang? {
            var best: PageLang? = null
            var bestQ = 0.0
            for (part in header.orEmpty().split(',')) {
                val pieces = part.split(';').map { it.trim() }
                val primary = pieces[0].substringBefore('-').lowercase()
                val lang = entries.firstOrNull { it.code == primary } ?: continue
                val weight = pieces.drop(1).firstOrNull { it.startsWith("q=", ignoreCase = true) }
                // No weight means 1. A weight that is unreadable or outside 0..1 (NaN included) drops the entry.
                val q = if (weight == null) 1.0 else weight.substring(2).toDoubleOrNull()?.takeIf { it in 0.0..1.0 } ?: continue
                if (q > bestQ) {
                    best = lang
                    bestQ = q
                }
            }
            return best
        }
    }
}

/**
 * Localises the finished companion-page response for the phone that asked, in one place, so the page
 * templates stay plain. Only whole text nodes, placeholder attributes and known script literals are
 * translated; stored values, form values and titles are never rewritten. Wording is in [LanPageArabic].
 */
internal object LanPageI18n {
    /** Phone-first sizing for every language: 16px inputs (no iOS focus zoom) and 44px tap targets. */
    private val MOBILE_CSS = """
        <style id="gp-mobile">
          input, textarea, select { font-size: 16px !important; min-height: 44px; box-sizing: border-box; }
          button, .btn, summary, .check-row { min-height: 44px; box-sizing: border-box; }
          summary { padding-top: 12px; padding-bottom: 12px; }
          .nav { flex-wrap: wrap; }
          a { min-height: 44px; box-sizing: border-box; display: inline-flex; align-items: center; justify-content: center; }
          .check-row label { display: flex; align-items: center; flex: 1; min-height: 44px; margin: 0; }
          .check-row input[type="checkbox"], input[type="checkbox"] { width: 24px; height: 24px; min-height: 24px; flex-shrink: 0; }
        </style>
    """.trimIndent()

    /** Seeking stays physical in every language (same contract as the TV player); user text picks its own side. */
    private val RTL_CSS = """
        <style id="gp-rtl">
          .status { float: left; }
          input, textarea, .np-title, .np-sub, .cast-name, .cast-role, .title, .overview, .match-title { unicode-bidi: plaintext; text-align: start; }
          .np-box + .btn-row { direction: ltr; }
          pre { direction: ltr; text-align: left; }
        </style>
    """.trimIndent()

    private val RAW_BLOCK = Regex("(?s)<script.*?</script>|<style.*?</style>")
    private val TEXT_NODE = Regex("(?<=>)[^<>]+(?=<)")
    private val TEXT_ATTRIBUTE = Regex("""\b(placeholder|title|alt|aria-label)="([^"]*)"""")
    /** A leading sign, or the dot of a file extension (one not ending a word, as ".txt"), stays with its run. */
    private val LATIN_RUN =
        Regex("""(?:[+\-−]|(?<![\p{L}\p{M}\p{N}.])\.)?[A-Za-z0-9](?:[A-Za-z0-9 +./:?=_-]*(?:[A-Za-z0-9+/=]|\.\.\.))?""")

    fun localizeBody(contentType: String, body: String, lang: PageLang): String = when {
        contentType.startsWith("text/html") -> localizeHtml(body, lang)
        lang == PageLang.EN -> body
        contentType.startsWith("application/json") -> localizeJsonMessage(body)
        contentType.startsWith("text/plain") -> translate(body) ?: body
        else -> body
    }

    fun localizeHtml(html: String, lang: PageLang): String {
        if (lang == PageLang.EN) return html.replaceFirst("</head>", "$MOBILE_CSS\n</head>")
        val out = StringBuilder(html.length + 4096)
        var at = 0
        for (block in RAW_BLOCK.findAll(html)) {
            out.append(markup(html.substring(at, block.range.first)))
            out.append(if (block.value.startsWith("<script")) script(block.value) else block.value)
            at = block.range.last + 1
        }
        out.append(markup(html.substring(at)))
        return out.toString()
            .replaceFirst("<html lang=\"en\">", "<html lang=\"${lang.code}\" dir=\"${lang.dir}\">")
            .replaceFirst("</head>", "$MOBILE_CSS\n$RTL_CSS\n</head>")
    }

    /** Arabic wording for one English UI string (HTML entities allowed), or null when it is not app wording. */
    fun translate(raw: String): String? {
        val english = unescape(raw).trim().replace(Regex("\\s+"), " ")
        if (english.isEmpty()) return null
        val arabic = LanPageArabic.TEXT[english]
            ?: LanPageArabic.PATTERNS.firstNotNullOfOrNull { (pattern, build) -> pattern.matchEntire(english)?.let(build) }
            ?: return null
        return isolateLatin(arabic)
    }

    /** Wraps Latin runs (brands, addresses, formats) in LRI..PDI so they keep their order in Arabic. */
    fun isolateLatin(text: String): String =
        if ('\u2066' in text || '\u2068' in text) text else LATIN_RUN.replace(text) { "\u2066${it.value}\u2069" }

    private fun markup(html: String): String {
        val withText = TEXT_NODE.replace(html) { m ->
            val arabic = translate(m.value) ?: return@replace m.value
            val lead = m.value.takeWhile { it.isWhitespace() }
            val tail = m.value.takeLastWhile { it.isWhitespace() }
            lead + escape(arabic) + tail
        }
        return TEXT_ATTRIBUTE.replace(withText) { m ->
            val arabic = translate(m.groupValues[2]) ?: return@replace m.value
            "${m.groupValues[1]}=\"${escape(arabic)}\""
        }
    }

    /** A script phrase is replaced only when delimited by a quote or a tag on both sides, never inside code. */
    private fun script(source: String): String {
        var out = source
        for ((english, arabic) in LanPageArabic.SCRIPT) {
            val wording = isolateLatin(arabic)
            for (open in listOf('\'', '>')) {
                for (close in listOf('\'', '<')) {
                    out = out.replace("$open$english$close", "$open$wording$close")
                }
            }
        }
        return out
    }

    /** Replies carry `message`; now-playing carries one app-worded `subtitle`. Media titles stay untouched. */
    private fun localizeJsonMessage(body: String): String {
        if (!body.contains("\"message\"") && !body.contains("\"subtitle\"")) return body
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return body
        val message = translate(json.optString("message"))
        val subtitle = json.optString("subtitle").takeIf { it == "External Stream" }?.let { translate(it) }
        if (message == null && subtitle == null) return body
        message?.let { json.put("message", it) }
        subtitle?.let { json.put("subtitle", it) }
        return json.toString()
    }

    private fun unescape(s: String): String =
        s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")

    private fun escape(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
