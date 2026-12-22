package io.github.truongfelix.idenanode

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SocialMessagesTest {
    private val a = "0xaaaa000000000000000000000000000000000001"
    private val b = "0xbbbb000000000000000000000000000000000002"
    private val c = "0xcccc000000000000000000000000000000000003"

    /** social-messages-website.json: what idena.social's code writes (JSON.stringify, keccak_256, WebCrypto AES-GCM). */
    private val website: JSONObject by lazy {
        JSONObject(javaClass.classLoader!!.getResourceAsStream("social-messages-website.json").bufferedReader().use { it.readText() })
    }

    private fun hex(text: String) = "0x" + text.toByteArray().joinToString("") { "%02x".format(it) }

    private fun call(from: String, parts: Int, plain: String, height: Long = 10, index: Int = 0) =
        MessageCall("0x$height$index", height, height * 20, index, from, List(parts) { "part$it" }, keccak256Hex(plain))

    @Test
    fun weWriteWhatTheWebsiteWrites() {
        val m = website.getJSONObject("message")
        val recipients = m.getJSONArray("recipients").let { r -> (0 until r.length()).map { r.getString(it) } }
        val plain = plainMessage(m.getString("sender"), recipients, m.getString("text"))
        assertEquals(m.getString("plain"), plain)
        assertEquals(m.getString("messageHash"), keccak256Hex(plain))
        val parts = m.getJSONArray("parts").let { p -> (0 until p.length()).map { p.getString(it) } }
        assertEquals(m.getString("argument"), sendMessageArgument(parts, m.getString("messageHash")))
    }

    @Test
    fun aCallIsReadFromItsArgument() {
        val m = website.getJSONObject("message")
        val call = MessageCall.parse("0x1", 7, 140, 2, a.uppercase().replace("0X", "0x"), hex(m.getString("argument")))!!
        assertEquals(listOf("BAAA+/=", "BBBB/+=="), call.parts)
        assertEquals(m.getString("messageHash"), call.messageHash)
        assertEquals(a, call.from)
        assertEquals(call, MessageCall.fromJson(JSONObject(call.toJson().toString())))
        assertNull("not encrypted", MessageCall.parse("0x1", 7, 140, 2, a, hex("""{"message":["x","y"],"messageHash":"${m.getString("messageHash")}","encrypted":false}""")))
        // One part is a group's message (SocialGroupsTest); none is nothing.
        assertNull("no part", MessageCall.parse("0x1", 7, 140, 2, a, hex("""{"message":[],"messageHash":"${m.getString("messageHash")}","encrypted":true}""")))
        assertNull("no hash", MessageCall.parse("0x1", 7, 140, 2, a, hex("""{"message":["x","y"],"encrypted":true}""")))
    }

    @Test
    fun theReaderKeepsTheWebsitesRules() {
        val plain = plainMessage(a, listOf(b), "hi")
        val message = acceptMessage(call(a, 2, plain), plain, listOf(1), b)
        assertNotNull(message)
        assertEquals("hi", message!!.text)
        assertEquals(listOf(a, b), message.participants)
        assertEquals("$a-$b", message.conversation)
        assertNotNull("the sender's own copy", acceptMessage(call(a, 2, plain), plain, listOf(0), a))

        assertNull("hash does not match", acceptMessage(call(a, 2, plain + " "), plain, listOf(1), b))
        assertNull("parts and participants differ", acceptMessage(call(a, 3, plain), plain, listOf(1), b))
        assertNull("the sender is not first", acceptMessage(call(c, 2, plain), plain, listOf(1), b))
        assertNull("not my part", acceptMessage(call(a, 2, plain), plain, listOf(0), b))
        assertNull("not in the participants", acceptMessage(call(a, 2, plain), plain, listOf(1), c))
        val twice = plainMessage(a, listOf(b, b), "x")
        assertNull("a group with a duplicate", acceptMessage(call(a, 3, twice), twice, listOf(1, 2), b))
        val upper = plainMessage(a, listOf(b), "x").replace(b, b.uppercase().replace("0X", "0x"))
        assertNull("an address not lowercase", acceptMessage(call(a, 2, upper), upper, listOf(1), b))
        val toSelf = plainMessage(a, listOf(a), "note")
        assertNotNull("a message to oneself opens both parts", acceptMessage(call(a, 2, toSelf), toSelf, listOf(0, 1), a))
    }

    @Test
    fun aWebsiteMessageWithMoreFieldsShowsItsText() {
        val plain = JSONArray(listOf(JSONArray(listOf(a, b, c)), "", "ipfs://bafkreiabc", "a2V5", "12", JSONArray(listOf("AAAA")), JSONArray(listOf("image/png")), "", JSONArray())).toString()
        val message = acceptMessage(call(a, 3, plain), plain, listOf(2), c)!!
        assertEquals("ipfs://bafkreiabc", message.text)
        assertEquals("a2V5", message.textPassword)
        assertTrue(message.hasMedia)
        assertEquals(listOf("AAAA", "image/png", ""), listOf(message.media, message.mediaType, message.mediaPassword))
        assertTrue(message.isReply)
        assertEquals(message, ChatMessage.fromJson(JSONObject(message.toJson().toString())))
    }

    @Test
    fun anIpfsTextOpensWithItsKey() {
        val v = website.getJSONObject("ipfsText")
        val blob = java.util.Base64.getDecoder().decode(v.getString("blob"))
        assertEquals(v.getString("text"), decryptIpfsText(blob, v.getString("key")))
        val other = java.util.Base64.getEncoder().encodeToString(ByteArray(32))
        assertNull("another key", decryptIpfsText(blob, other))
        assertArrayEquals("a picture is a file as another", v.getString("text").toByteArray(), decryptIpfsFile(blob, v.getString("key")))
        assertNull("not a key", decryptIpfsFile(blob, "a2V5"))
        assertNull("too short", decryptIpfsFile(ByteArray(10), v.getString("key")))
    }

    @Test
    fun aMessageKeptWithoutItsPictureIsReadAgainOnce() {
        val plain = JSONArray(listOf(JSONArray(listOf(a, b)), "", "look", "", "", JSONArray(listOf("ipfs://bafkreiabc")), JSONArray(listOf("image/png")), "a2V5", JSONArray())).toString()
        val call = call(a, 2, plain)
        var asked = 0
        val decrypt = { calls: List<MessageCall> ->
            asked += calls.size
            calls.map { JSONObject().put("message", plain).put("indexes", JSONArray(listOf(1))) as JSONObject? }
        }
        // As a build before pictures in chats kept it: no media, only that there is one.
        val before = acceptMessage(call, plain, listOf(1), b)!!.copy(media = "", mediaType = "", mediaPassword = "")
        assertTrue(before.lacksMedia)
        val old = ChatStore.fromJson(ChatStore(tried = setOf(call.hash), messages = listOf(before)).toJson())
        assertEquals("its call is not in the scan any more", old, readNewMessages(old, emptyList(), b, decrypt))

        val store = readNewMessages(old, listOf(call), b, decrypt)
        assertEquals(1, asked)
        val message = store.messages.single()
        assertEquals(listOf("look", "ipfs://bafkreiabc", "image/png", "a2V5"), listOf(message.text, message.media, message.mediaType, message.mediaPassword))
        assertEquals(store, readNewMessages(store, listOf(call), b, decrypt))
        assertEquals("not asked again", 1, asked)
        assertEquals("the app's own read replaces what was saved", store.messages, withOpened(old, store).messages)
        assertEquals("and never the reverse", store.messages, withOpened(store, old).messages)
    }

    private fun msg(from: String, participants: List<String>, height: Long, text: String = "x") =
        ChatMessage("0x$height", height, height * 20, 0, from, participants, text)

    @Test
    fun conversationsAndRequests() {
        val messages = listOf(
            msg(b, listOf(b, a), 10),
            msg(a, listOf(a, b), 12),
            msg(c, listOf(c, a), 11),
            msg(b, listOf(b, a, c), 13),
        )
        val list = conversations(messages, a, emptyMap())
        assertEquals("the latest first", listOf(listOf(b, c), listOf(b), listOf(c)), list.map { it.others })
        assertTrue("a group I never wrote in", list[0].isRequest)
        assertTrue(list[0].isGroup)
        assertFalse("I answered", list[1].isRequest)
        assertTrue("a stranger", list[2].isRequest)
        assertEquals(listOf(10L, 12L), list[1].messages.map { it.height })

        val followed = conversations(messages, a, mapOf(c to Person(c, following = true)))
        assertFalse("someone I follow", followed.first { it.others == listOf(c) }.isRequest)
        val accepted = conversations(messages, a, mapOf(c to Person(c, message = true)))
        assertFalse("accepted", accepted.first { it.others == listOf(c) }.isRequest)

        val withB = list[1]
        assertEquals("answered after it: read", 0, unreadCount(withB, a, null))
        val answered = conversations(messages + msg(b, listOf(b, a), 14), a, emptyMap()).first { it.others == listOf(b) }
        assertEquals("after my answer: unread", 1, unreadCount(answered, a, null))
        assertEquals(0, unreadCount(answered, a, 14L to 0))
    }

    @Test
    fun theNodeIsAskedByGroupsThatFitOneRequest() {
        val sizes = listOf(900_000L, 500_000L, 200_000L, 2_000_000L, 1_400_000L, 10L)
        assertEquals(listOf(listOf(900_000L, 500_000L), listOf(200_000L), listOf(1_400_000L, 10L)), requestGroups(sizes, { it }))
        assertEquals("small ones", listOf(40, 40, 20), requestGroups((1..100).toList(), { 100 }).map { it.size })
        assertEquals("the parts to try", listOf(7, 3), requestGroups((1..10).toList(), { 100 }, parts = { 256 }).map { it.size })
        assertEquals(emptyList<List<Int>>(), requestGroups(emptyList<Int>(), { 1 }))
        for (text in listOf("abc", "a/b\"c\\", "\n\u0001", "é€", "\uD83D\uDE00")) {
            // Android writes "/" as "\/", which this org.json does not.
            assertTrue(text, requestBytes(text) >= JSONObject.quote(text).toByteArray().size - 2)
        }
        assertEquals(2, requestBytes("/"))
    }

    /** A message of [a] to [b] for each of [texts]. */
    private fun messagesOf(texts: List<String>): Map<MessageCall, String> =
        texts.withIndex().associate { (i, text) -> plainMessage(a, listOf(b), text).let { call(a, 2, it, height = 10L + i) to it } }

    private fun openedAs(plain: String): JSONObject = JSONObject().put("message", plain).put("indexes", JSONArray(listOf(1)))

    @Test
    fun oneMessageTheNodeRefusesOrCannotTakeDoesNotKeepTheOthers() {
        val plains = messagesOf(List(100) { "m$it" })
        val calls = plains.keys.toList()
        val large = calls[3].copy(parts = List(200) { "x".repeat(16_000) })
        val all = calls.map { if (it.hash == large.hash) large else it }
        val refused = calls[50].hash
        val asked = ArrayList<String>()
        val decrypt = { group: List<MessageCall> ->
            asked += group.map { it.hash }
            group.map { if (it.hash == refused) NODE_REFUSED else openedAs(plains.getValue(it)) }
        }
        val store = readNewMessages(ChatStore(), all, b, decrypt)
        assertEquals(98, store.messages.size)
        assertFalse("too large for the node: never asked", large.hash in asked)
        assertTrue(large.hash in store.tried)
        assertFalse("asked again later", refused in store.tried)
        asked.clear()
        assertEquals(99, readNewMessages(store, all, b, { group -> group.map { asked += it.hash; openedAs(plains.getValue(it)) } }).messages.size)
        assertEquals(listOf(refused), asked)
    }

    @Test
    fun whatWasReadBeforeAFailureIsKept() {
        val plains = messagesOf(List(200) { "m$it" })
        val calls = plains.keys.toList()
        var kept = ChatStore()
        var requests = 0
        val failing = { failed: Set<Int> ->
            requests = 0
            { group: List<MessageCall> -> if (requests++ in failed) throw java.io.IOException("timeout") else group.map { openedAs(plains.getValue(it)) } }
        }
        // The second group fails alone: the others are read, and the failure is told.
        assertTrue(runCatching { readNewMessages(kept, calls, b, failing(setOf(1)), onProgress = { kept = it }) }.isFailure)
        assertEquals(160, kept.messages.size)
        assertEquals(5, requests)
        val all = readNewMessages(kept, calls, b, failing(emptySet()))
        assertEquals("only what failed is asked again", 1, requests)
        assertEquals(200, all.messages.size)
        // A node that does not answer is not asked forty times.
        kept = ChatStore()
        assertTrue(runCatching { readNewMessages(kept, calls, b, failing((1..9).toSet()), onProgress = { kept = it }) }.isFailure)
        assertEquals(3, requests)
        assertEquals(40, kept.messages.size)
    }
}
