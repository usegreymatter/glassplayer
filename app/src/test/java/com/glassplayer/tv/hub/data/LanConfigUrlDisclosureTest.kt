package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M6b / S-d: the display label of a stored URL is structural (authority parsing), fail closed, and
 * never contains userinfo / path / query / fragment. It is display-only: /save never parses it.
 */
class LanConfigUrlDisclosureTest {

    private class Case(val name: String, val raw: String, val expected: String)

    private val markers = listOf("SECRET", "pw", "token", "TOKEN")

    private val cases = listOf(
        Case("userinfo with colon", "https://SECRET:pw@example.com/addon", "https://example.com"),
        Case("at sign inside password", "https://u:SECRET@ss@example.com/x", "https://example.com"),
        Case("apostrophe in password", "https://SECRET456:p'w@example.com/addon", "https://example.com"),
        Case("double quote in password", "https://SECRET:p\"w@example.com/x", "hidden"),
        Case("percent-encoded userinfo", "https://SECRET%40x:pw%3Aw@host/", "hidden"),
        Case("ipv6 host with port", "https://[::1]:8080/x", "https://[::1]:8080"),
        Case("ipv6 host with userinfo", "https://SECRET@[2001:db8::1]/a", "https://[2001:db8::1]"),
        Case("no scheme userinfo", "SECRET@example.com/x", "hidden"),
        Case("no scheme path token", "example.com/SECRET", "hidden"),
        Case("ftp scheme", "ftp://SECRET:pw@example.com/x", "hidden"),
        Case("query token", "https://host/p?token=SECRET", "https://host"),
        Case("fragment", "https://host/p#SECRET", "https://host"),
        Case("slash in password", "https://user:SECRET/pw@host.com/", "hidden"),
        Case("whitespace in host", "https://SECRET@exa mple.com/x", "hidden"),
        Case("control char in path", "https://example.com/\u0000SECRET", "hidden"),
        Case("newline in path", "https://example.com/a\nSECRET", "hidden"),
        Case("just scheme", "https://", "hidden"),
        Case("userinfo with port", "https://SECRET:pw@example.com:8443/x", "https://example.com:8443"),
        Case("uppercase scheme", "HTTPS://SECRET@Example.com/x", "https://Example.com"),
        Case("port out of range digits", "https://SECRET@host:123456/x", "hidden"),
        Case("non-numeric port", "https://SECRET@host:pw/x", "hidden"),
        Case("surrounding whitespace", "  https://SECRET:pw@example.com/x  ", "https://example.com"),
        Case("javascript scheme", "javascript:SECRET", "hidden"),
    )

    @Test
    fun label_isExactAndNeverContainsSecrets() {
        for (c in cases) {
            val p = LanConfigServer.safeUrlLabel(c.raw)
            assertEquals(c.name, c.expected, p)
            for (m in markers) assertFalse("${c.name} leaked $m in $p", p.contains(m))
        }
    }

    @Test
    fun emptyInput_failsClosed() {
        assertEquals("hidden", LanConfigServer.safeUrlLabel(""))
        assertEquals("hidden", LanConfigServer.safeUrlLabel("   "))
    }

    @Test
    fun credentialBearingUrls_areNeverDisclosedUnapproved() {
        assertTrue(cases.size >= 14)
        for (c in cases) {
            assertTrue(c.name, LanConfigServer.isCredentialBearingUrl(c.raw))
            assertEquals(c.name, null, LanConfigServer.disclosableUrlOrNull(c.raw, keysApproved = false))
            assertEquals(c.name, c.raw, LanConfigServer.disclosableUrlOrNull(c.raw, keysApproved = true))
        }
    }

    @Test
    fun ambiguousAuthorityRepros_neverLeak() {
        val repros = listOf(
            "https://alice:1234/rest@host/x",
            "https://u:SECRET@SECRET2?more@host",
            "https://alice:SECRET%40example.org/",
            "https://host\\SECRET",
            "https://alice:99/x?y@host",
            "https://alice:99#frag@host",
            "https://host/p@th",
            "https://alice:SECRET%40example.org",
            "https://host\tSECRET",
            "https://host/\\SECRET",
            "https://a.example/path@one",
            "https://b.example/path@two",
        )
        for (u in repros) {
            assertTrue(u, LanConfigServer.isCredentialBearingUrl(u))
            val shown = LanConfigServer.safeUrlLabel(u)
            assertEquals(u, "hidden", shown)
            for (s in listOf("alice", "SECRET", "1234", "path", "one", "two")) assertFalse("$u leaked $s in $shown", shown.contains(s))
        }
    }

    @Test
    fun strictlyPlainUrls_stayPlain() {
        for (u in listOf("http://192.168.1.5:7878", "https://example.com/", "http://[::1]:8080", "")) {
            assertFalse(u, LanConfigServer.isCredentialBearingUrl(u))
            assertEquals(u, u, LanConfigServer.disclosableUrlOrNull(u, keysApproved = false))
        }
    }

    @Test
    fun plainUrls_areDisclosedAsIs_andApprovalReturnsRaw() {
        assertEquals("https://plain.example.com", LanConfigServer.disclosableUrlOrNull("https://plain.example.com", false))
        val raw = "https://SECRET:pw@example.com/x"
        assertEquals(raw, LanConfigServer.disclosableUrlOrNull(raw, keysApproved = true))
    }
}
