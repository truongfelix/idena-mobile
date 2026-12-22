package io.github.truongfelix.idenanode

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SocialMessageFormatTest {
    /**
     * message-format-website.json: messages made by the website's own code (idena.social-ui v17.0.1 messageFormat.ts,
     * the desktop's message-format.vectors.json, its readers' keys turned into their addresses by script); each
     * reader's address, the message key the website used (`mk`) and the entries each opens. message-format-go.json:
     * messages made by the node library (go/mobile/message.go, TestWriteMessageFixture), opened there by idena-go's
     * socialmsg.OpenKey.
     */
    private fun vectors(name: String): List<JSONObject> {
        val array = JSONArray(javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().use { it.readText() })
        return (0 until array.length()).map { array.getJSONObject(it) }
    }

    private fun JSONObject.readers() = getJSONArray("readers").let { a -> (0 until a.length()).map { a.getString(it) } }

    private fun JSONObject.entries(i: Int) = getJSONArray("entries").getJSONArray(i).let { a -> (0 until a.length()).map { a.getInt(it) } }

    private fun open(v: JSONObject, reader: Int): DecodedMessage? {
        val readers = v.readers()
        return openPrivateMessage(hexToBytes(v.getString("content")), readers[0], readers[reader], hexToBytes(v.getString("mk")), v.entries(reader))
    }

    @Test
    fun opensTheWebsitesAndTheNodeLibrarysMessagesWithTheKeyTheNodeGives() {
        val all = vectors("message-format-website.json") + vectors("message-format-go.json")
        assertEquals(6, all.size)
        for (v in all) {
            for (i in v.readers().indices) {
                val message = open(v, i)
                assertEquals(v.getString("name"), v.getString("text"), message?.body?.text)
                assertEquals(v.getString("name").substringBefore(','), message!!.kind)
                assertEquals(v.readers().first(), message.participants.first())
            }
        }
    }

    @Test
    fun refusesWrongEntriesASenderNotFirstAWrongKeyOrAReaderNotInIt() {
        val v = vectors("message-format-website.json")[0]
        val content = hexToBytes(v.getString("content"))
        val (sender, reader) = v.readers()
        val key = hexToBytes(v.getString("mk"))
        assertNotNull(openPrivateMessage(content, sender, reader, key, listOf(1)))
        assertNull("not the reader's place", openPrivateMessage(content, sender, reader, key, listOf(0)))
        assertNull("sender not first", openPrivateMessage(content, reader, reader, key, listOf(1)))
        val wrong = key.copyOf().also { it[31] = (it[31] + 1).toByte() }
        assertNull("another key", openPrivateMessage(content, sender, reader, wrong, listOf(1)))
        assertNull("an outsider", openPrivateMessage(content, sender, v.getString("outsider"), key, emptyList()))
        val tampered = content.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertNull("a changed body", openPrivateMessage(tampered, sender, reader, key, listOf(1)))
    }

    @Test
    fun listsAClearMessagesParticipantsWithoutAKey() {
        val website = vectors("message-format-website.json")
        val clear = website.first { it.getString("name").startsWith("clear, three") }
        assertEquals(clear.readers(), clearParticipants(hexToBytes(clear.getString("content"))))
        assertNull(clearParticipants(hexToBytes(website[0].getString("content"))))
        assertEquals(KIND_CLEAR, messageKind(hexToBytes(clear.getString("content"))))
    }

    private val a = "0x" + "a".repeat(40)
    private val b = "0x" + "b".repeat(40)
    private val c = "0x" + "c".repeat(40)

    @Test
    fun readsAPublicMessageAndRefusesOneWhoseSenderIsNotFirst() {
        val content = encodePublicMessage(listOf(a, b), MessageBody("hello"))
        assertEquals("""{"participants":["$a","$b"],"text":"hello"}""", String(content, 2, content.size - 2, Charsets.UTF_8))
        assertArrayEquals(byteArrayOf(1, 0), content.copyOf(2))
        assertEquals(DecodedMessage(KIND_PUBLIC, listOf(a, b), MessageBody("hello")), decodePublicMessage(content, a))
        assertNull(decodePublicMessage(content, b))
        val withPassword = byteArrayOf(1, 0) + """{"participants":["$a","$b"],"text":"x","textPassword":"k"}""".toByteArray()
        assertNull("a public message is not encrypted", decodePublicMessage(withPassword, a))
        val twice = byteArrayOf(1, 0) + """{"participants":["$a","$b","$b"],"text":"x"}""".toByteArray()
        assertNull("a participant twice", decodePublicMessage(twice, a))
        val noText = byteArrayOf(1, 0) + """{"participants":["$a","$b"],"text":""}""".toByteArray()
        assertNull("no text and no media", decodePublicMessage(noText, a))
        assertNull("not UTF-8", decodePublicMessage(byteArrayOf(1, 0, 0xff.toByte()), a))
    }

    @Test
    fun writesTheBodysKeysInTheWebsitesOrder() {
        assertEquals("""{"text":"a\"b"}""", bodyJson(MessageBody("a\"b"), null))
        assertEquals(
            """{"participants":["$a","$b"],"text":"t","replyToMessageId":"7","media":"ipfs://x","mediaType":"image/png"}""",
            bodyJson(MessageBody("t", replyToMessageId = "7", media = "ipfs://x", mediaType = "image/png"), listOf(a, b)),
        )
    }

    @Test
    fun keepsTheConversationsBeforeV7ForPrivateMessages() {
        assertEquals("$a-$b", conversationKeyOf(KIND_PRIVATE, listOf(b, a, a)))
        assertEquals("clear:$a-$b", conversationKeyOf(KIND_CLEAR, listOf(b, a)))
        assertEquals(KIND_PUBLIC, kindOfConversation("public:$a-$b"))
        assertEquals(KIND_PRIVATE, kindOfConversation("$a-$b"))
        assertEquals("$a-$b", peopleOfConversation("clear:$a-$b"))
    }

    @Test
    fun hkdfGivesRfc5869sResultWithNoSalt() {
        // RFC 5869 test case 3: SHA-256, no salt, no info.
        val okm = hkdfSha256(ByteArray(22) { 0x0b }, ByteArray(0), 42)
        assertEquals("0x8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8", bytesToHex(okm))
    }

    // The node library's key of the owner, as the phone reads it: 65 bytes, hex. Its address is what the test checks.
    private val ownKey = "04" + "1".repeat(128)
    private val me = addressOfPublicKey(ownKey)

    @Test
    fun aPrivateMessageIsEncryptedForTheAccountFirstThenEachRecipient() {
        var asked: Triple<Int, String, String>? = null
        val content = messageContent(KIND_PRIVATE, me, listOf(b, c), listOf("kb", "kc"), MessageBody("hi"), { ownKey }) { kind, list, plain ->
            asked = Triple(kind, list, String(plain, Charsets.UTF_8))
            byteArrayOf(9)
        }
        assertArrayEquals(byteArrayOf(9), content)
        val (kind, list, plain) = asked!!
        assertEquals(1, kind)
        val participants = JSONArray(list)
        assertEquals(listOf(me to ownKey, b to "kb", c to "kc"), (0 until participants.length()).map { participants.getJSONObject(it).let { p -> p.getString("address") to p.getString("pubkey") } })
        assertEquals("""{"participants":["$me","$b","$c"],"text":"hi"}""", plain)
        // Clear: the addresses are in the header, not in the body.
        messageContent(KIND_CLEAR, me, listOf(b), listOf("kb"), MessageBody("hi"), { ownKey }) { k, _, p ->
            assertEquals(2, k)
            assertEquals("""{"text":"hi"}""", String(p, Charsets.UTF_8))
            byteArrayOf()
        }
    }

    @Test
    fun aPublicMessageNeedsNoKeyAndAPrivateOneEveryKeyAndTheAccountsOwn() {
        val public = messageContent(KIND_PUBLIC, me, listOf(b), emptyList(), MessageBody("hi"), { null }) { _, _, _ -> error("not encrypted") }
        assertEquals(DecodedMessage(KIND_PUBLIC, listOf(me, b), MessageBody("hi")), decodePublicMessage(public, me))
        val encrypt = { _: Int, _: String, _: ByteArray -> byteArrayOf() }
        assertThrows { messageContent(KIND_PRIVATE, me, listOf(b, c), listOf("kb"), MessageBody("hi"), { ownKey }, encrypt) }
        assertThrows { messageContent(KIND_PRIVATE, me, listOf(b), listOf("kb"), MessageBody("hi"), { null }, encrypt) }
        assertThrows("another account's key") { messageContent(KIND_PRIVATE, b, listOf(c), listOf("kc"), MessageBody("hi"), { ownKey }, encrypt) }
    }

    private fun assertThrows(message: String = "", block: () -> Unit) {
        val thrown = runCatching(block).exceptionOrNull()
        assertTrue("$message: $thrown", thrown is IOException)
    }

    private fun call17(hash: String, from: String, content: ByteArray, isPublic: Boolean = false, id: Long = 1) =
        Message17Call(hash, 100, 1000, 0, from, id, isPublic, bytesToHex(content))

    @Test
    fun readsV17MessagesOnceEachKeepingOnlyTheAccounts() {
        val v = vectors("message-format-website.json").first { it.getString("name").startsWith("clear, three") }
        val readers = v.readers()
        val reader = readers[1]
        val mine = call17("0xclear", readers[0], hexToBytes(v.getString("content")), id = 5)
        val publicMine = call17("0xpub", b, encodePublicMessage(listOf(b, reader), MessageBody("hey")), isPublic = true, id = 6)
        val publicOther = call17("0xpub2", b, encodePublicMessage(listOf(b, c), MessageBody("not for me")), isPublic = true)
        val privateOther = call17("0xpriv", b, hexToBytes(vectors("message-format-website.json")[0].getString("content")))
        val asked = mutableListOf<String>()
        val openKeys = { calls: List<Message17Call> ->
            asked += calls.map { it.hash }
            calls.map { if (it.hash == "0xclear") JSONObject().put("messageKey", "0x" + v.getString("mk")).put("entries", JSONArray(listOf(1))) else null }
        }
        val store = readV17Messages(ChatStore(), listOf(mine, publicMine, publicOther, privateOther), reader, openKeys)
        // The clear message lists the reader; the private one is the node's to open (null: not for it); the public ones need no node.
        assertEquals(listOf("0xclear", "0xpriv"), asked)
        assertEquals(listOf("0xpub", "0xclear"), store.messages.map { it.hash })
        assertEquals(setOf("0xclear", "0xpub", "0xpub2", "0xpriv"), store.tried)
        val clear = store.messages.first { it.hash == "0xclear" }
        assertEquals(KIND_CLEAR, clear.format)
        assertEquals(5L, clear.messageId)
        assertEquals(conversationKeyOf(KIND_CLEAR, readers), clear.conversation)
        assertEquals("public:" + conversationKey(listOf(b, reader)), store.messages.first().conversation)
        // Read once: nothing is asked again.
        asked.clear()
        assertEquals(store, readV17Messages(store, listOf(mine, publicMine, publicOther, privateOther), reader, openKeys))
        assertTrue(asked.isEmpty())
        // Kept and read back from the phone's file.
        assertEquals(store.messages, ChatStore.fromJson(store.toJson()).messages)
    }

    @Test
    fun aV17MessageKeepsItsPictureAndOneKeptWithoutItIsReadAgain() {
        val body = MessageBody("", media = "AAAA", mediaType = "image/png")
        val call = call17("0xpic", b, encodePublicMessage(listOf(b, a), body), isPublic = true)
        val store = readV17Messages(ChatStore(), listOf(call), a) { error("public: no key needed") }
        val message = store.messages.single()
        assertEquals("AAAA" to "image/png", message.media to message.mediaType)
        assertEquals(store.messages, ChatStore.fromJson(store.toJson()).messages)
        val old = store.copy(messages = listOf(message.copy(media = "", mediaType = "")))
        assertEquals(store, readV17Messages(old, listOf(call), a) { error("public: no key needed") })
    }

    @Test
    fun aNodeThatFailsLeavesTheMessagesToBeAskedAgain() {
        val v = vectors("message-format-website.json")[0]
        val call = call17("0xp", v.readers()[0], hexToBytes(v.getString("content")))
        val failed = runCatching { readV17Messages(ChatStore(), listOf(call), v.readers()[1]) { throw IOException("node down") } }
        assertTrue(failed.isFailure)
    }

    @Test
    fun communityModerationDropsOnlyPublicMessagesItHidesOrOfBannedAccounts() {
        val public = ChatMessage("0xAA", 1, 1, 0, b, listOf(b, a), "x", format = KIND_PUBLIC)
        val private = public.copy(format = KIND_PRIVATE)
        val hidden = ModerationState(hidden = mapOf(normalHex("0xaa") to HiddenPost("0xmod", 1, "spam", 0)))
        assertTrue(droppedByModeration(public, hidden, 1))
        assertTrue(!droppedByModeration(private, hidden, 1))
        assertTrue(!droppedByModeration(public, ModerationState.None, 1))
    }
}
