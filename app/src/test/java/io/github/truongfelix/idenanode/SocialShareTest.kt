package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SocialShareTest {
    private fun post(id: Long, version: String = "") = SocialPost(
        id, PostCall("0x1", 1, 0, 0, "0xa", "text", "", "", hasMedia = false, version = version), emptyList(), emptyList(), emptyList(),
    )

    @Test
    fun linksAPostOfTheCurrentContractByItsId() {
        assertEquals("https://idena.social/post/5", postLink(post(5)))
    }

    /** The website numbers the older contracts from 1 and puts that before their ids (preV7/contracts.ts). */
    @Test
    fun linksAnOlderPostBehindItsContractsNumber() {
        val website = mapOf("v1" to "v1", "v5" to "v2", "v9" to "v3", "v10" to "v4", "v11" to "v5", "v12" to "v6")
        assertEquals(OLDER_VERSIONS.map { it.name }.toSet(), website.keys)
        for (version in OLDER_VERSIONS) {
            assertEquals("https://idena.social/post/${website[version.name]}:12", postLink(post(version.appId(12), version.name)))
        }
    }

    @Test
    fun sharesTheTextItsAuthorAndTheLink() {
        assertEquals("Hello\nthere\n\n— Alice\nhttps://x/1", shareText("Alice", " Hello\nthere\n", "https://x/1"))
    }

    @Test
    fun sharesAPictureAloneByItsAuthorAndLink() {
        assertEquals("Alice\nhttps://x/1", shareText("Alice", "", "https://x/1"))
    }

    /** The share sheet would show what the reader asked not to see; one's own text always goes in. */
    @Test
    fun leavesOutATextTheReaderHides() {
        val call = post(5).call
        val words = Hiding(words = WordFilter(listOf("free coins")))
        assertEquals("Hello", sharedText(call, "Hello", HiddenContent(words, "0xb")))
        assertEquals("a text read from IPFS too", "", sharedText(call.copy(message = "ipfs://x"), "Free coins here", HiddenContent(words, "0xb")))
        assertEquals("", sharedText(call, "text", HiddenContent(Hiding(posts = setOf(call.hash)), "0xb")))
        assertEquals("Free coins here", sharedText(call, "Free coins here", HiddenContent(words, call.author)))
    }

    @Test
    fun shortensAVeryLongText() {
        val shared = shareText("Alice", "a".repeat(MAX_SHARED_TEXT - 1) + "😀 and more", "https://x/1")
        assertEquals("a".repeat(MAX_SHARED_TEXT - 1) + "…", shared.substringBefore("\n"))
        assertTrue(shared.endsWith("— Alice\nhttps://x/1"))
        val whole = "a".repeat(MAX_SHARED_TEXT)
        assertEquals(whole, shareText("Alice", whole, "l").substringBefore("\n"))
    }
}
