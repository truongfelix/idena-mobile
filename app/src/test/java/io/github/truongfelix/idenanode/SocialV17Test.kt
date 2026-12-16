package io.github.truongfelix.idenanode

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/**
 * Contract v7 (SocialV17.kt) on its 29 mainnet calls up to 2026-12-15 (social-v17-mainnet.json, the desktop app's
 * v17.test-vectors.json: bcn_contractCalls with events, from api.idena.io), and on built calls.
 */
class SocialV17Test {
    private val calls: JSONArray =
        JSONObject(javaClass.getResource("/social-v17-mainnet.json")!!.readText()).getJSONArray("calls")
    private val activity = v17Activity(calls)

    private val a = "0x733c19179c000312246e8cc267b81dd78289302b"
    private val b = "0x1177f1dc0627fb84a533d8e54cd387049a756b51"
    private val c = "0x2a157a761447b1ab8459f202df97717096ae3ccb"
    private val d = "0x0324100807d6a0057d6554db63b4dd0e0018def6"
    private val e = "0x8a7dc59baa49ebd348221e3e9a830536684ca9bc"
    private val f = "0xb12b1222d0ce70d03bd984a861c825a86ac67898"
    private val g = "0x0c74cd87e96c382177f667ab07d7660970539495"

    @Test
    fun theEventFieldsAreDecodedAsTheWebsiteDoes() {
        assertEquals(1L, v17Id("0x01000000000000000000000000000000"))
        assertEquals(258L, v17Id("0x02010000000000000000000000000000"))
        assertEquals((1L shl 53) - 1, v17Id("0xffffffffffff1f000000000000000000"))
        assertNull("2^53 is past the website's numbers", v17Id("0x00000000000020000000000000000000"))
        assertNull(v17Id("0x00000000000000000000000000000000"))
        assertNull("not 16 bytes", v17Id("0x0100"))
        assertEquals(a, v17Address("0x733C19179c000312246e8Cc267b81DD78289302b"))
        assertNull(v17Address("0x733c"))
        assertEquals("", v17Text("0x"))
        assertEquals("r/é", v17Text("0x722fc3a9"))
        assertNull("no UTF-8", v17Text("0xc3"))
        assertEquals("0.25", v17Idna("0x03782dace9d90000"))
        assertEquals("500", v17Idna("0x1b1ae4d6e2ef500000"))
        assertEquals("0", v17Idna("0x"))
    }

    @Test
    fun theMainnetCallsGiveEachPostItsIdChannelAndTarget() {
        assertEquals(29, calls.length())
        val posts = activity.posts
        assertEquals(listOf(1L to a, 2L to b, 3L to d, 4L to c, 5L to e, 6L to b, 7L to c, 8L to c, 9L to e, 10L to f), posts.map { it.id to it.author })
        assertTrue(posts.all { it.isV17 && it.version.isEmpty() && !it.isOlder })
        val byId = posts.associateBy { it.id }
        val first = byId.getValue(1)
        assertEquals(calls.getJSONObject(0).getString("hash"), first.hash)
        assertEquals(11_692_780L, first.height)
        assertEquals("v7 test 1: first post from account A. #hello", first.message)
        assertEquals("" to "", first.channel to first.replyTo)
        assertEquals("r/v7test" to 1, byId.getValue(4).channel to byId.getValue(4).index)
        assertEquals("1" to "", byId.getValue(6).replyTo to byId.getValue(6).channel)
        assertEquals("6" to "discuss:6", byId.getValue(8).replyTo to byId.getValue(8).channel)
        assertTrue(byId.getValue(9).hasMedia)
        assertTrue(byId.getValue(10).message.startsWith("MAJOR BREAKING RELEASE"))
    }

    @Test
    fun theMainnetCallsGiveLikesDeletionTipsAndMessages() {
        assertEquals(
            listOf(
                listOf(11_692_791L, 1, 0, c, 1L, true), listOf(11_692_792L, 0, 0, d, 1L, true), listOf(11_692_805L, 0, 0, d, 1L, false),
                listOf(11_692_875L, 1, 0, a, 7L, true), listOf(11_693_395L, 0, 0, f, 1L, true), listOf(11_693_399L, 0, 0, f, 1L, false),
                listOf(11_695_825L, 0, 0, g, 10L, true),
            ),
            activity.likes.map { listOf(it.height, it.index, it.eventIndex, it.from, it.postId, it.like) },
        )
        assertEquals(listOf(listOf(11_692_806L, d, 3L, 0)), activity.deletes.map { listOf(it.height, it.from, it.postId, it.eventIndex) })
        assertEquals(
            listOf(listOf(e, "1", "0.5", "0.5"), listOf(a, "6", "0.25", "0.25"), listOf(g, "10", "500", "500")),
            activity.tips.map { listOf(it.from, it.postId, it.tipAmount, it.amount) },
        )
        assertEquals(listOf(BigDecimal("0.5"), BigDecimal("0.25"), BigDecimal("500")), activity.tips.map { it.validAmount })
        assertEquals(
            listOf(
                listOf(11_692_818L, a, 1L, false), listOf(11_692_821L, c, 2L, false), listOf(11_692_822L, e, 3L, true),
                listOf(11_692_841L, b, 4L, false), listOf(11_693_217L, f, 5L, false), listOf(11_693_223L, f, 6L, false),
                listOf(11_693_227L, f, 7L, false), listOf(11_693_233L, f, 8L, true),
            ),
            activity.messages17.map { listOf(it.height, it.from, it.messageId, it.isPublic) },
        )
        val sent = calls.objects().filter { it.getString("method").startsWith("send") && it.getString("method") != "sendTip" }
        assertEquals(sent.map { it.getJSONArray("args").getString(1).lowercase() }, activity.messages17.map { it.content })
        // The identity events (promises' answers) are left out: each of the 29 calls gives one item.
        assertEquals(29, activity.posts.size + activity.likes.size + activity.deletes.size + activity.tips.size + activity.messages17.size)
    }

    @Test
    fun theMainnetFeedCountsTheDeletionAndEachAccountsLastLike() {
        assertEquals(setOf(3L), deletedIds(activity.deletes, activity.posts))
        assertEquals(mapOf(1L to listOf(c), 7L to listOf(a), 10L to listOf(g)), lastLikes(activity.likes).mapValues { (_, l) -> l.map { it.from } })
        val feed = socialFeed(activity.posts, emptyMap(), activity.tips, likeEvents = activity.likes, deletes = activity.deletes)
        // Post 3 is gone (nothing under it); 6 and 7 answer 1, 8 is a comment on 6 (discuss:6); 4 is in a topic.
        assertEquals(listOf(10L, 9L, 5L, 4L, 2L, 1L), feed.map { it.id })
        val one = feed.single { it.id == 1L }
        assertEquals(listOf(6L, 7L), one.replies.map { it.id })
        assertEquals(listOf(8L), one.replies.first().replies.map { it.id })
        assertEquals(listOf(c), one.likedBy)
        assertEquals(BigDecimal("0.5"), one.tipTotal)
        assertEquals(listOf(a), one.replies[1].likedBy)
        assertEquals(BigDecimal("500"), feed.first().tipTotal)
        assertEquals(listOf(g), feed.first().likedBy)
    }

    private fun call(vararg events: JSONObject, from: String = a, success: Boolean = true, args: List<String> = listOf(hexText("""{"message":"hi"}"""))) =
        JSONObject().put("hash", "0xh").put("height", 11_700_000L).put("timestamp", 1L).put("index", 0).put("from", from)
            .put("method", "makePost").put("args", JSONArray(args)).put("success", success)
            .put("events", JSONArray(events.toList()))

    private fun event(name: String, vararg args: String, contract: String = SOCIAL_CONTRACT) =
        JSONObject().put("contract", contract).put("event", name).put("args", JSONArray(args.toList()))

    private fun hexText(text: String) = bytesToHex(text.toByteArray())

    private val id5 = "0x05000000000000000000000000000000"

    @Test
    fun builtCallsNeedTheirEventsAndTheContractsAcceptance() {
        val noEvents = JSONArray().put(call().apply { remove("events") })
        assertTrue(runCatching { v17Activity(noEvents) }.exceptionOrNull() is NoCallEventsException)
        val refused = v17Activity(JSONArray().put(call(event("makePost", a, id5, "0x", "0x"), success = false)))
        assertTrue(refused.posts.isEmpty())
        val read = v17Activity(JSONArray().put(call(event("makePost", a, id5, "0x", "0x"))))
        assertEquals(listOf(5L), read.posts.map { it.id })
    }

    @Test
    fun onlyTheContractsOwnEventsOfTheCallsSenderCount() {
        val other = v17Activity(JSONArray().put(call(event("makePost", a, id5, "0x", "0x", contract = V12_CONTRACT))))
        assertTrue(other.posts.isEmpty())
        val notSender = v17Activity(JSONArray().put(call(event("makePost", b, id5, "0x", "0x"))))
        assertTrue(notSender.posts.isEmpty())
    }

    @Test
    fun thePostsPlaceComesFromItsEventNeverFromItsArgument() {
        val argument = hexText("""{"message":"hi","replyToPostId":"9","channelId":"r/x"}""")
        val post = v17Activity(JSONArray().put(call(event("makePost", a, id5, hexText("discuss:2"), hexText("2")), args = listOf(argument)))).posts.single()
        assertEquals("2" to "discuss:2", post.replyTo to post.channel)
        val malformed = v17Activity(JSONArray().put(call(event("makePost", a, id5, "0x", hexText("02"))))).posts
        assertTrue("a target that is no id", malformed.isEmpty())
    }

    @Test
    fun aMessagesContentStaysWithinItsBounds() {
        fun message(content: String) = v17Activity(
            JSONArray().put(call(event("sendMessage", a, id5), args = listOf(hexText("{}"), content)).put("method", "sendMessage")),
        ).messages17
        assertEquals(listOf("0x01ab"), message("0x01AB").map { it.content })
        assertTrue(message("0x").isEmpty())
        assertTrue(message("0x" + "00".repeat(MAX_MESSAGE_CONTENT + 1)).isEmpty())
        assertEquals(1, message("0x" + "00".repeat(MAX_MESSAGE_CONTENT)).size)
    }

    @Test
    fun theLikesThatCountAreEachAccountsLastActionInChainOrder() {
        fun like(height: Long, index: Int, eventIndex: Int, from: String, like: Boolean) = LikeCall("h", height, 0, index, eventIndex, from, 1, like)
        val list = listOf(like(10, 1, 0, a, false), like(10, 0, 1, a, true), like(10, 0, 0, a, false), like(9, 0, 0, b, true), like(11, 0, 0, b, true))
        assertEquals(listOf(b), lastLikes(list)[1L]!!.map { it.from })
        assertEquals("a's unlike at (10, 1) is its last action", null, lastLikes(list)[1L]!!.find { it.from == a })
        assertEquals(1, lastLikes(listOf(like(1, 0, 0, a, true), like(2, 0, 0, a, true)))[1L]!!.size)
    }

    @Test
    fun aPostDeletedByItsAuthorKeepsItsPlaceOnlyWhileSomethingIsUnderIt() {
        fun post(id: Long, author: String, replyTo: String = "") =
            PostCall("h$id", 100 + id, 100 + id, 0, author, "text $id", replyTo, "", false, id = id)
        val posts = listOf(post(1, a), post(2, b, "1"), post(3, a))
        val byOther = DeleteCall("x", 200, 200, 0, 0, b, 1)
        assertEquals(emptySet<Long>(), deletedIds(listOf(byOther), posts))
        val deletes = listOf(DeleteCall("d1", 200, 200, 0, 0, a, 1), DeleteCall("d3", 200, 200, 0, 1, a, 3))
        val feed = socialFeed(posts, emptyMap(), likeEvents = listOf(LikeCall("l", 150, 150, 0, 0, b, 1, true)), deletes = deletes)
        assertEquals("post 3 is gone, post 1 stays for its reply", listOf(1L), feed.map { it.id })
        val one = feed.single()
        assertTrue(one.deleted)
        assertTrue("its call says so too: PostContent and ⋯ read it", one.call.deleted)
        assertEquals("", one.call.message)
        assertFalse(one.replies.single().call.deleted)
        assertTrue(one.likeCalls.isEmpty())
        assertEquals(listOf(2L), one.replies.map { it.id })
    }

    @Test
    fun aHeartReplyIsAPlainReplyOnContractV7() {
        val posts = listOf(
            PostCall("h1", 1, 1, 0, a, "post", "", "", false, id = 1),
            PostCall("h2", 1, 1, 1, b, LIKE, "1", "", false, id = 2),
        )
        val feed = socialFeed(posts, emptyMap())
        assertEquals(listOf(2L), feed.single().replies.map { it.id })
        assertEquals(0, feed.single().likes)
    }
}
