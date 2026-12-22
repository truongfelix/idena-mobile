package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The web addresses found in posts and messages, and those refused because they hide where they go. */
class LinksTest {
    /** The parts of [text] shown as links. */
    private fun shown(text: String) = webLinks(text).map { text.substring(it.start, it.end) }

    @Test
    fun addressesAreFoundWithoutTheSentencesPunctuation() {
        assertEquals(listOf("https://idena.io"), shown("See https://idena.io."))
        assertEquals(listOf("https://a.org/x?y=1&z=2#t", "http://b.com:8080/"), shown("https://a.org/x?y=1&z=2#t, http://b.com:8080/!"))
        assertEquals(listOf("https://a.org/x"), shown("(https://a.org/x)"))
        assertEquals("a bracket of the address", listOf("https://en.wikipedia.org/wiki/Flip_(form)"), shown("(https://en.wikipedia.org/wiki/Flip_(form))"))
        assertEquals(listOf("https://a.org/b"), shown("« https://a.org/b »\nend"))
    }

    @Test
    fun onlyWebAddressesAreLinks() {
        for (text in listOf("idena.io", "dna://send/v1", "javascript:alert(1)", "intent://x#Intent;end", "ftp://a.org", "https://", "https://localhost/x", "https://.")) {
            assertTrue(text, shown(text).isEmpty())
        }
    }

    @Test
    fun anAddressThatHidesItsSiteIsLeftAsText() {
        assertTrue(shown("https://idena.io@evil.com/login").isEmpty())
        assertTrue(shown("https://idena.io:443@evil.com").isEmpty())
        assertTrue(shown("https://a.org:port/").isEmpty())
        assertTrue(shown("https://a%2ecom/").isEmpty())
        // A browser reads "\" as "/": the address stops before it.
        assertEquals(listOf("https://evil.com"), shown("https://evil.com\\.idena.io"))
        // An invisible mark that writes the rest backwards.
        assertEquals(listOf("https://evil.com/"), shown("https://evil.com/\u202Emoc.anedi"))
    }

    @Test
    fun foreignLettersThatImitateAreShownAsBrowsersLookThemUp() {
        val link = webLinks("https://idena\u0430.io/Path").single()
        assertTrue(link.host, link.host.startsWith("xn--"))
        assertEquals("https://${link.host}/Path", link.address)
        assertEquals("https://idena.io/A", webLinks("HTTPS://Idena.IO/A").single().address)
        assertEquals("idena.io", webLinks("https://idena.io:443/").single().host)
    }
}
