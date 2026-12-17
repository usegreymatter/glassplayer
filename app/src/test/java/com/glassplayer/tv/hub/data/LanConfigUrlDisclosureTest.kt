package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** M6b: structural, authority-parsing placeholder never leaks userinfo / path / query / fragment. */
class LanConfigUrlDisclosureTest {

    private class Case(val name: String, val raw: String, val expected: String)

    private val markers = listOf("SECRET", "pw", "token", "TOKEN")

    private val cases = listOf(
        Case("userinfo with colon", "https://SECRET:pw@example.com/addon", "https://example.com/[redacted]"),
        Case("at sign inside password", "https://u:SECRET@ss@example.com/x", "https://example.com/[redacted]"),
        Case("apostrophe in password", "https://SECRET456:p'w@example.com/addon", "https://example.com/[redacted]"),
        Case("double quote in password", "https://SECRET:p\"w@example.com/x", "[redacted]"),
        Case("percent-encoded userinfo", "https://SECRET%40x:pw%3Aw@host/", "[redacted]"),
        Case("ipv6 host with port", "https://[::1]:8080/x", "https://[::1]:8080/[redacted]"),
        Case("ipv6 host with userinfo", "https://SECRET@[2001:db8::1]/a", "https://[2001:db8::1]/[redacted]"),
        Case("no scheme userinfo", "SECRET@example.com/x", "[redacted]"),
        Case("no scheme path token", "example.com/SECRET", "[redacted]"),
        Case("ftp scheme", "ftp://SECRET:pw@example.com/x", "[redacted]"),
        Case("query token", "https://host/p?token=SECRET", "https://host/[redacted]"),
        Case("fragment", "https://host/p#SECRET", "https://host/[redacted]"),
        Case("slash in password", "https://user:SECRET/pw@host.com/", "[redacted]"),
        Case("whitespace in host", "https://SECRET@exa mple.com/x", "[redacted]"),
        Case("control char in path", "https://example.com/\u0000SECRET", "[redacted]"),
        Case("newline in path", "https://example.com/a\nSECRET", "[redacted]"),
        Case("just scheme", "https://", "[redacted]"),
        Case("userinfo with port", "https://SECRET:pw@example.com:8443/x", "https://example.com:8443/[redacted]"),
        Case("uppercase scheme", "HTTPS://SECRET@Example.com/x", "https://Example.com/[redacted]"),
        Case("port out of range digits", "https://SECRET@host:123456/x", "[redacted]"),
        Case("non-numeric port", "https://SECRET@host:pw/x", "[redacted]"),
        Case("surrounding whitespace", "  https://SECRET:pw@example.com/x  ", "https://example.com/[redacted]"),
        Case("javascript scheme", "javascript:SECRET", "[redacted]"),
    )

    @Test
    fun placeholder_isExactAndNeverContainsSecrets() {
        for (c in cases) {
            val p = LanConfigServer.redactedPlaceholder(c.raw)
            assertEquals(c.name, c.expected, p)
            for (m in markers) assertFalse("${c.name} leaked $m in $p", p.contains(m))
        }
    }

    @Test
    fun emptyInput_failsClosed() {
        assertEquals("[redacted]", LanConfigServer.redactedPlaceholder(""))
        assertEquals("[redacted]", LanConfigServer.redactedPlaceholder("   "))
    }

    @Test
    fun credentialBearingUrls_areNeverDisclosedUnapproved() {
        assertTrue(cases.size >= 14)
        for (c in cases) {
            assertTrue(c.name, LanConfigServer.isCredentialBearingUrl(c.raw))
            val shown = LanConfigServer.disclosableUrl(c.raw, keysApproved = false)
            assertNotEquals(c.name, c.raw, shown)
            for (m in markers) assertFalse("${c.name} leaked $m in $shown", shown.contains(m))
            assertTrue(c.name, LanConfigServer.isRedactedPlaceholderOf(shown, c.raw))
            assertEquals(c.name, null, LanConfigServer.disclosableUrlOrNull(c.raw, keysApproved = false))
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
        )
        for (u in repros) {
            assertTrue(u, LanConfigServer.isCredentialBearingUrl(u))
            val shown = LanConfigServer.disclosableUrl(u, keysApproved = false)
            assertEquals(u, "[redacted]", shown)
            for (s in listOf("alice", "SECRET", "1234")) assertFalse("$u leaked $s in $shown", shown.contains(s))
        }
    }

    @Test
    fun strictlyPlainUrls_stayPlain() {
        for (u in listOf("http://192.168.1.5:7878", "https://example.com/", "http://[::1]:8080", "")) {
            assertFalse(u, LanConfigServer.isCredentialBearingUrl(u))
            assertEquals(u, u, LanConfigServer.disclosableUrl(u, keysApproved = false))
        }
    }

    @Test
    fun plainUrls_areDisclosedAsIs_andApprovalReturnsRaw() {
        assertEquals("https://plain.example.com", LanConfigServer.disclosableUrl("https://plain.example.com", false))
        val raw = "https://SECRET:pw@example.com/x"
        assertEquals(raw, LanConfigServer.disclosableUrl(raw, keysApproved = true))
    }
}
