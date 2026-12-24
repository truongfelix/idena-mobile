package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.math.BigDecimal

class SocialSendingTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun aFileStoredIsNotPaidAgainAfterARestart() {
        val file = File(folder.root, "social/stored_files")
        val stored = StoredFiles(file)
        assertFalse("bafkreia" in stored)
        stored += "bafkreia"
        assertTrue("bafkreia" in StoredFiles(file))
        repeat(200) { stored += "cid$it" }
        val back = StoredFiles(file)
        assertFalse("the oldest leave", "bafkreia" in back)
        assertTrue("cid0" in back && "cid199" in back)
    }

    @Test
    fun anEmptyBalanceExplainsInsteadOfAnError() {
        // B-131: a newcomer's account has no iDNA; the app explains how to get some before anything is written.
        assertTrue(noIdna(BigDecimal.ZERO))
        assertTrue(noIdna(BigDecimal("0.000000000000000000")))
        assertFalse("a little is enough to try: the fee check says what is missing", noIdna(BigDecimal("0.01")))
        assertFalse("unknown: sending says what went wrong", noIdna(null))
    }

    @Test
    fun aLikeStaysPendingUntilTheScanReadsItsBlock() {
        val sent = SentList()
        sent.add("0xlike", likeOf = 42)
        sent.add("0xpost", likeOf = null)
        assertEquals(mapOf(42L to true), sent.likes)
        // A scan before its block is known keeps it.
        sent.scanned(11_399_990)
        assertEquals(mapOf(42L to true), sent.likes)
        sent.inBlock("0xlike", 11_400_000)
        assertEquals(mapOf(42L to true), sent.likes)
        sent.scanned(11_399_999)
        assertEquals(mapOf(42L to true), sent.likes)
        sent.scanned(11_400_000)
        assertTrue(sent.likes.isEmpty())
        assertEquals(listOf("0xpost"), sent.items.map { it.hash })
    }

    @Test
    fun theLastLikeOrUnlikeSentOfAPostCounts() {
        // An unlike sent after a like the scan has not read yet: the pill shows it unliked at once.
        val sent = SentList()
        sent.add("0xlike", likeOf = 42)
        sent.add("0xunlike", likeOf = 42, like = false)
        sent.add("0xother", likeOf = 7, like = false)
        assertEquals(mapOf(42L to false, 7L to false), sent.likes)
        sent.inBlock("0xlike", 11_400_000)
        sent.scanned(11_400_000)
        assertEquals("the unlike stays until its own block is read", mapOf(42L to false, 7L to false), sent.likes)
        sent.remove("0xunlike")
        assertFalse("a dropped unlike leaves the post as the scan reads it", 42L in sent.likes)
    }

    @Test
    fun aLikeInABlockTheScanReadAlreadyLeavesAtOnce() {
        val sent = SentList()
        sent.scanned(11_400_005)
        sent.add("0xlike", likeOf = 42)
        sent.inBlock("0xlike", 11_400_003)
        assertTrue(sent.items.isEmpty())
    }

    @Test
    fun aDroppedLikeCanBeSentAgain() {
        val sent = SentList()
        sent.add("0xlike", likeOf = 42)
        sent.remove("0xlike")
        assertFalse(42L in sent.likes)
    }

    @Test
    fun aFileStoredByAnEarlierTryCostsNoNewFee() {
        val fee = PostFee(BigDecimal("0.03"), BigDecimal("0.06"))
        val image = IpfsFile("image", ByteArray(120_000), "bafyimage", BigDecimal.ZERO, stored = true)
        val text = IpfsFile("text", ByteArray(3_000), "bafytext", BigDecimal("0.02"))
        val pending = PendingPost("Post", SocialPosting.post("{}"), "0xaaaa000000000000000000000000000000000001", fee, null, listOf(text, image))
        val shown = confirmText(pending)
        assertTrue(shown.contains("Storing the text on IPFS (3 KB): about 0.02 iDNA"))
        assertTrue(shown.contains("The picture is already stored on IPFS: no new fee."))
        assertFalse(shown.contains("Storing the picture"))
        assertEquals(BigDecimal("0.05"), pending.totalFee)
    }

    @Test
    fun onlyTheNodeAndTheContractRefuse() {
        assertEquals("Post: the node refused: insufficient funds", socialFailureText("Post", RpcError("insufficient funds")))
        assertEquals("Post: the node refused: not validated", socialFailureText("Post", ContractRefusal("not validated")))
        // The app's own reasons.
        assertEquals("Post: up to 3 iDNA needed, the balance is 2", socialFailureText("Post", IOException("up to 3 iDNA needed, the balance is 2")))
        assertEquals("Post: No answer from the node: not sent.", socialFailureText("Post", SendNotMade()))
    }
}
