package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun readsTheLinkBackAndNoOtherAddress() {
        for (version in OLDER_VERSIONS) assertEquals(version.appId(12), linkedPost(postLink(post(version.appId(12), version.name))))
        assertEquals(5L, linkedPost("https://idena.social/post/5"))
        assertEquals(5L, linkedPost("http://www.idena.social/post/5/"))
        assertEquals(5L, linkedPost("https://idena.social/post/5?a=b"))
        assertEquals(V12_VERSION.appId(12), linkedPost("https://idena.social/post/v6%3A12"))
        assertEquals("written without https", 5L, linkedPost(webLinks("see idena.social/post/5.").single().address))
        assertEquals(V12_VERSION.appId(12), linkedPost(webLinks("idena.social/post/v6%3A12").single().address))
        for (other in listOf(
            "https://idena.social/", "https://idena.social/post/abc", "https://idena.social/post/v9:1", "https://idena.social/post/v0:1", "https://idena.social/post/v7:1",
            "https://idena.social.evil.com/post/5", "https://evil.com/idena.social/post/5", "https://idena.social/post/5/more", "https://idena.social/post/v6:1000000000",
        )) assertNull(other, linkedPost(other))
    }

    @Test
    fun findsThePostOfALinkInItsThreadUnlessItsAuthorIsBlocked() {
        val comment = post(3)
        val reply = post(2).let { it.copy(call = it.call.copy(author = "0xe"), replies = listOf(comment)) }
        val feed = listOf(post(9), post(1).copy(replies = listOf(reply)))
        assertEquals(1L, threadOf(feed, 1, Hiding.None, null)?.id)
        assertEquals(1L, threadOf(feed, 3, Hiding.None, null)?.id)
        assertNull(threadOf(feed, 7, Hiding.None, null))
        assertNull(threadOf(feed, 2, Hiding(blocked = setOf("0xe")), null))
        assertNull(threadOf(feed, 9, Hiding(blocked = setOf("0xa")), null))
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
