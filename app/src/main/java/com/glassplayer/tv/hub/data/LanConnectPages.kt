package com.glassplayer.tv.hub.data

/**
 * The phone's first screen and its two outcomes, plus the style they share with "More options".
 * English templates only; Arabic wording is in [LanPageArabic]. No pasted value is ever rendered.
 */
internal object LanConnectPages {

    const val SPENT_HEADING = "Scan the code on your TV again"
    const val SPENT_BODY = "This link has already been used or has expired."
    const val GROWN_UP_HEADING = "A grown-up is needed"
    const val GROWN_UP_BODY = "Ask a grown-up to set up the TV."

    /** Logical properties so RTL mirrors; long tokens wrap and nothing has a fixed width (320px phones). */
    const val PAGE_CSS = """
        :root { color-scheme: dark; }
        * { box-sizing: border-box; }
        body {
          margin: 0; padding-block: 16px; padding-inline: 14px; overflow-wrap: anywhere;
          font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
          background: #0a0c10; color: #f2f5fa;
        }
        .card {
          max-width: 520px; margin-inline: auto; padding-block: 22px; padding-inline: 18px; border-radius: 18px;
          background: rgba(255,255,255,0.06); border: 1px solid rgba(255,255,255,0.12);
        }
        h1 { margin: 0 0 8px; font-size: 22px; font-weight: 600; }
        h2 { margin: 28px 0 0; font-size: 17px; font-weight: 600; color: #e2e8f0; }
        .sub { margin: 0 0 16px; font-size: 14px; color: #9aa4b2; line-height: 1.5; }
        input, textarea, select {
          width: 100%; max-width: 100%; min-height: 44px; padding: 12px; border-radius: 10px;
          border: 1px solid rgba(255,255,255,0.16); background: rgba(0,0,0,0.35); color: #fff; font-size: 16px;
        }
        input.big { min-height: 58px; font-size: 18px; }
        button {
          width: 100%; min-height: 48px; margin-top: 14px; padding: 14px; border: 0; border-radius: 12px;
          background: #3b82f6; color: #fff; font-size: 16px; font-weight: 600; cursor: pointer;
        }
        summary { min-height: 44px; padding-block: 12px; cursor: pointer; font-size: 14px; color: #c7d0dd; }
    """

    /** Shared navigation, status banners, labels and links for companion pages. */
    const val NAV_BANNER_CSS = """
        .nav { display: flex; flex-wrap: wrap; gap: 6px; margin-bottom: 18px; }
        .nav a {
          flex: 1 1 auto; white-space: nowrap; overflow-wrap: normal;
          text-align: center; padding: 9px 10px; border-radius: 10px;
          text-decoration: none; font-size: 13px; font-weight: 600;
          color: #c7d0dd; background: rgba(255,255,255,0.05); border: 1px solid rgba(255,255,255,0.10);
        }
        .nav a.active { background: rgba(59,130,246,0.22); border-color: rgba(59,130,246,0.55); color: #fff; }
        .banner {
          background: rgba(52,199,89,0.18); border: 1px solid rgba(52,199,89,0.45);
          color: #b7f5c6; padding: 12px 14px; border-radius: 12px; margin-bottom: 16px; font-size: 14px;
        }
        .banner.err { background: rgba(239,68,68,0.18); border-color: rgba(239,68,68,0.45); color: #fecaca; }
        label { display: block; font-size: 13px; color: #c7d0dd; margin: 14px 0 6px; }
        .hint { font-size: 13px; color: #8b95a5; margin: 14px 0 0; line-height: 1.5; }
        .more { margin: 18px 0 0; text-align: center; font-size: 13px; }
        .more a { display: inline-flex; min-height: 44px; min-width: 44px; align-items: center; color: #7dd3fc; }
    """

    fun shell(title: String, body: String, extraCss: String = "", tail: String = ""): String = """
        <!doctype html>
        <html lang="en">
        <head>
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width,initial-scale=1">
          <title>$title</title>
          <style>
            $PAGE_CSS
            $extraCss
          </style>
        </head>
        <body>
          <main class="card">
            $body
          </main>
          $tail
          ${LanConfigHtmlPages.TOKEN_STRIP_SCRIPT}
        </body>
        </html>
    """.trimIndent()

    private fun page(title: String, body: String): String = shell(
        title = title,
        extraCss = """
            details { margin-top: 14px; }
            ol { margin: 0; padding-inline-start: 22px; font-size: 14px; color: #c7d0dd; line-height: 1.6; }
            li { margin-bottom: 8px; }
            li a { color: #7dd3fc; }
            .error {
              margin: 0 0 12px; padding: 12px 14px; border-radius: 12px; font-size: 14px; color: #fecaca;
              background: rgba(239,68,68,0.18); border: 1px solid rgba(239,68,68,0.45);
            }
            .more { margin: 18px 0 0; text-align: center; font-size: 13px; }
            .more a { display: inline-flex; min-height: 44px; min-width: 44px; align-items: center; color: #8b95a5; }
        """,
        body = body
    )

    fun renderConnectHtml(error: String? = null): String {
        val errorHtml = error?.let { """<p class="error" role="alert">${LanConfigHtmlPages.escapeHtml(it)}</p>""" }.orEmpty()
        return page(
            "Connect your TV",
            """
            <h1>Connect your TV</h1>
            <p class="sub">Paste your Real-Debrid key or a film source link below.</p>
            <form method="POST" action="/connect">
              $errorHtml
              <input type="text" class="big" name="value" placeholder="Paste here" autocomplete="off" autocapitalize="off" autocorrect="off" spellcheck="false">
              <button type="submit">Connect</button>
            </form>
            <details>
              <summary>Where do I find this?</summary>
              <ol>
                <li>On this phone, open <a href="https://real-debrid.com/apitoken" target="_blank" rel="noopener noreferrer">real-debrid.com/apitoken</a> and sign in.</li>
                <li>Copy the long code shown on that page.</li>
                <li>Come back here, paste it in the box and tap Connect.</li>
              </ol>
            </details>
            <p class="more"><a href="/more">More options</a></p>
            """
        )
    }

    /** [hasSource] false: a restore without keys or links, so the TV cannot play anything yet. */
    fun renderConnectedHtml(hasSource: Boolean = true): String {
        val body = if (hasSource) {
            "<h1>Connected ✓, look at your TV</h1>"
        } else {
            """<p class="sub">Setup restored to this TV. To change more, scan the new code on your TV.</p>"""
        }
        return page("Connect your TV", body)
    }

    /** Stands in for every setup and connect page while the viewer is not an adult: no controls at all. */
    fun renderGrownUpHtml(): String = page(
        "Connect your TV",
        """
        <h1>$GROWN_UP_HEADING</h1>
        <p class="sub">$GROWN_UP_BODY</p>
        """
    )

    /** Used and expired links look the same on purpose. */
    fun renderSpentHtml(): String = page(
        "Connect your TV",
        """
        <h1>$SPENT_HEADING</h1>
        <p class="sub">$SPENT_BODY</p>
        """
    )
}
