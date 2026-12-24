package io.github.truongfelix.idenanode

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MyFlipsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val cid = "bafkreihdwdcefgh4dqkjv67uzcmw7ojee6xedzdetojuzjevtenxquvyku"

    @Test
    fun cidsDecodeToTheirBytes() {
        // Python's base64.b32decode of the same CID: CIDv1, raw, sha2-256 (of nothing).
        val expected = hexToBytes("0x01551220e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
        assertArrayEquals(expected, cidBytes(cid))
    }

    @Test
    fun theDeletePayloadIsTheProtobufAttachment() {
        // ProtoDeleteFlipAttachment { bytes cid = 1 }: field 1, length-delimited (0x0A), length 36, the bytes.
        val payload = deleteFlipPayload(cid)
        assertEquals(0x0A, payload[0].toInt())
        assertEquals(36, payload[1].toInt())
        assertArrayEquals(cidBytes(cid), payload.copyOfRange(2, payload.size))
    }

    @Test
    fun madeFlipsKeepTheirStoryAndShuffle() {
        val made = MadeFlip(cid, "0xtx", pairId = 2, words = listOf(5, 9), shuffled = listOf(2, 0, 3, 1), epoch = 230, sentAt = 1_000)
        assertEquals(made, MadeFlip.fromJson(made.toJson()))
        assertNull("a broken shuffle is not kept", MadeFlip.fromJson(made.toJson().put("shuffled", JSONArray(listOf(0, 0, 1, 2)))))
        val keywords = (0..9).map { Keyword("w$it", "") }
        val frames = (0 until 4).map { byteArrayOf(it.toByte()) }
        val flip = made.asFlip(frames, keywords)
        assertEquals(listOf(0, 1, 2, 3), flip.leftOrder)
        assertEquals(listOf(2, 0, 3, 1), flip.rightOrder)
        assertEquals(listOf("w5", "w9"), flip.keywords.map { it.name })
    }

    private val frames = (0 until 4).map { byteArrayOf(it.toByte()) }
    private val asked = MadeFlip("", "", pairId = 2, words = listOf(5, 9), shuffled = listOf(2, 0, 3, 1), epoch = 230, sentAt = 1_000, address = "0xa")
    private fun identity(vararg flips: Pair<Int, String>, address: String = "0xA") = JSONObject().put("address", address)
        .put("flipsWithPair", JSONArray(flips.map { (pair, hash) -> JSONObject().put("pair", pair).put("hash", hash) }))

    @Test
    fun aFlipWhoseAnswerWasLostKeepsItsPictures() {
        val flips = MadeFlips(folder.root)
        flips.ask(asked, frames)
        assertEquals("not known to be made", emptyList<MadeFlip>(), flips.list(230))
        flips.find(identity(1 to "bafkreix"), 230)
        flips.find(identity(2 to "bafkreix", address = "0xb"), 230)
        assertEquals("another pair's, another account's", emptyList<MadeFlip>(), flips.list(230))
        flips.find(identity(1 to "bafkreix", 2 to "bafkreia"), 230)
        assertEquals(listOf(asked.copy(cid = "bafkreia")), flips.list(230))
        assertEquals(listOf(0, 1, 2, 3), flips.frames("bafkreia")!!.map { it.single().toInt() })
    }

    @Test
    fun aFlipWhoseAnswerWasLostOutlivesTheNextTries() {
        val flips = MadeFlips(folder.root)
        flips.ask(asked, frames)
        val again = asked.copy(sentAt = 5_000)
        flips.ask(again, frames)
        flips.forgetAsked(again)
        val other = asked.copy(pairId = 3, sentAt = 6_000)
        flips.ask(other, frames)
        flips.sent(other, "bafkreib", "0x2", 6_000)
        flips.find(identity(2 to "bafkreia", 3 to "bafkreib"), 230)
        assertEquals("a refused second try and another flip", setOf("bafkreia" to 1_000L, "bafkreib" to 6_000L), flips.list(230).map { it.cid to it.sentAt }.toSet())
        assertEquals(4, flips.frames("bafkreia")!!.size)
    }

    @Test
    fun ofTwoTriesOfTheSameWordsTheLastIsTheFlip() {
        val flips = MadeFlips(folder.root)
        flips.ask(asked, frames)
        flips.ask(asked.copy(sentAt = 5_000, shuffled = listOf(3, 2, 1, 0)), frames)
        flips.find(identity(2 to "bafkreia"), 230)
        assertEquals(listOf(listOf(3, 2, 1, 0)), flips.list(230).map { it.shuffled })
        flips.find(identity(2 to "bafkreia"), 230)
        assertEquals(1, flips.list(230).size)
    }

    @Test
    fun aFlipAskedIsMadeWithTheNodesAnswerOnly() {
        val flips = MadeFlips(folder.root)
        flips.ask(asked, frames)
        flips.sent(asked, "bafkreia", "0x1", 2_000)
        assertEquals(listOf(asked.copy(cid = "bafkreia", txHash = "0x1", sentAt = 2_000)), flips.list(230))
        flips.ask(asked.copy(pairId = 3), frames)
        flips.forgetAsked(asked.copy(pairId = 3))
        flips.find(identity(3 to "bafkreib"), 230)
        assertEquals("refused", listOf("bafkreia"), flips.list(230).map { it.cid })
        flips.ask(asked.copy(pairId = 3), frames)
        flips.find(identity(3 to "bafkreib"), 231)
        assertEquals("from another epoch", emptyList<MadeFlip>(), flips.list(231))
    }

    @Test
    fun theListJoinsTheNodeAndThePhone() {
        val published = MadeFlip("bafkreia", "0x1", 0, listOf(1, 2), listOf(1, 0, 3, 2), 230, sentAt = 1_000)
        val waiting = MadeFlip("bafkreib", "0x2", 1, listOf(3, 4), listOf(1, 0, 3, 2), 230, sentAt = 50_000)
        val gone = MadeFlip("bafkreic", "0x3", 2, listOf(5, 6), listOf(1, 0, 3, 2), 230, sentAt = 2_000)
        val now = 2_000 + SENT_FLIP_TIMEOUT_MS + 1
        val rows = myFlipRows(listOf("bafkreia", "bafkreix"), listOf(published, waiting, gone), deleting = emptySet(), now = now)
        assertEquals(listOf("bafkreia", "bafkreix", "bafkreib"), rows.map { it.cid })
        assertEquals(published, rows[0].made)
        assertNull("made in another app", rows[1].made)
        assertEquals(listOf(MyFlipState.Published, MyFlipState.Published, MyFlipState.Waiting), rows.map { it.state })
        val deleting = myFlipRows(listOf("bafkreia"), listOf(published), deleting = setOf("bafkreia"), now = now)
        assertEquals(MyFlipState.Deleting, deleting.single().state)
        assertTrue(canDeleteFlip(rows[0], "None"))
        assertTrue("a flip of another app can be deleted too", canDeleteFlip(rows[1], "None"))
        assertFalse("not in a block yet", canDeleteFlip(rows[2], "None"))
        assertFalse("from the flip lottery on", canDeleteFlip(rows[0], "FlipLottery"))
        assertFalse(canDeleteFlip(deleting.single(), "None"))
    }

    @Test
    fun theIdentityListsItsFlips() {
        assertEquals(listOf("bafkreia", "bafkreib"), identityFlips(JSONObject().put("flips", JSONArray(listOf("bafkreia", "bafkreib")))))
        assertEquals(emptyList<String>(), identityFlips(JSONObject().put("flips", JSONObject.NULL)))
    }

    @Test
    fun aMadeFlipKeepsItsAccount() {
        val made = MadeFlip(cid, "0xtx", 2, listOf(5, 9), listOf(2, 0, 3, 1), 230, 1_000, address = "0xaa")
        assertEquals(made, MadeFlip.fromJson(made.toJson()))
    }
}
