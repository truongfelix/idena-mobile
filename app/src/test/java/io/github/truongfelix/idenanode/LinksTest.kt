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

    @Test
    fun aLongTextIsReadInOnePass() {
        val start = System.nanoTime()
        assertEquals(listOf("https://a.org/" + "x".repeat(900)), shown("https://a.org/" + "x".repeat(900) + ")".repeat(1_000)))
        assertTrue("longer than an address made a link", shown("https://a.org/" + ")".repeat(400_000)).isEmpty())
        assertTrue(shown("https://" + "a.".repeat(1_000)).isEmpty())
        assertEquals("a text of links only", MAX_LINKS, webLinks("https://a.org/x ".repeat(20_000)).size)
        assertTrue("${(System.nanoTime() - start) / 1_000_000} ms", System.nanoTime() - start < 2_000_000_000)
    }

    /** [text] cut in its parts. */
    private fun parts(text: String): List<String> {
        val parts = ArrayList<String>()
        var at = 0
        while (at < text.length) {
            val end = textPart(text, at)
            assertTrue("a part is never empty", end > at)
            parts += text.substring(at, end)
            at = end
        }
        return parts
    }

    @Test
    fun aVeryLongTextShowsByParts() {
        assertEquals(listOf("short"), parts("short"))
        val words = "word ".repeat(5_000)
        assertEquals(words, parts(words).joinToString(""))
        assertTrue(parts(words).all { it.length <= TEXT_PART && it.endsWith("word ") })
        val link = "a".repeat(TEXT_PART - 1_510) + " https://a.org/" + "x".repeat(1_900) + " end"
        assertEquals("a link is never cut", 1, parts(link).flatMap(::webLinks).size)
        val lines = "\n".repeat(5_000)
        assertTrue("many short lines", parts(lines).size > 10)
        val faces = "a" + "\uD83D\uDE00".repeat(TEXT_PART)
        assertTrue("no character cut in two", parts(faces).none { it.last().isHighSurrogate() })
        assertEquals(faces, parts(faces).joinToString(""))
    }

    @Test
    fun aPreviewIsOneShortLine() {
        assertEquals("a b c", previewLine("  a \n\n b\tc "))
        assertEquals(300, previewLine("x".repeat(100_000)).length)
        assertEquals("", previewLine(" \n "))
    }

    @Test
    fun aPartNeverEndsInsideALink() {
        val link = "https://example.community/web/https://other.site/page"
        for (before in TEXT_PART - 70..TEXT_PART + 1) {
            // No space: the cut can only go before the link.
            val text = "x".repeat(before - 1) + "(" + link + ")" + "é".repeat(50)
            val shown = parts(text)
            assertEquals(text, shown.joinToString(""))
            assertEquals("a link at $before", webLinks(text).map { it.address }, shown.flatMap(::webLinks).map { it.address })
        }
        val long = "https://a.example/" + "b".repeat(30_000)
        assertTrue("longer than a link: text in every part", parts(long).flatMap(::webLinks).isEmpty())
    }
}
