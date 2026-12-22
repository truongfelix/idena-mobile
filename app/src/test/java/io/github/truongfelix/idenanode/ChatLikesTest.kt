package io.github.truongfelix.idenanode

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Likes and answers in conversations: answers of contract v7 to a message's id, a like being a "❤️" alone. */
class ChatLikesTest {
    private val me = "0x" + "1".repeat(40)
    private val b = "0x" + "2".repeat(40)
    private val c = "0x" + "3".repeat(40)

    private fun msg(id: Long, from: String, text: String, replyTo: String = "", people: List<String> = listOf(me, b), kind: String = KIND_PRIVATE) =
        ChatMessage("0x$id$kind", id, id * 20, 0, from, listOf(from) + people.filter { it != from }, text, isReply = replyTo.isNotEmpty(), replyTo = replyTo, format = kind, messageId = id)

    private fun single(vararg messages: ChatMessage) = conversations(messages.toList(), me, emptyMap()).single()

    @Test
    fun aLikeCountsOnItsMessageAndIsNoMessage() {
        val people = listOf(me, b, c)
        val chat = single(
            msg(5, me, "hi", people = people), msg(6, b, LIKE, "5", people), msg(7, b, LIKE, "5", people), msg(8, c, LIKE, "5", people), msg(9, c, "yes", "5", people),
        )
        assertEquals(listOf("hi", "yes"), chat.messages.map { it.text })
        assertEquals("each account once", listOf(b, c), chat.likedBy(chat.messages[0]))
        assertEquals("hi", chat.answered(chat.messages[1])?.text)
        assertEquals(1, unreadCount(chat, me, null))
        assertEquals("the like is not the last message", "yes", chat.last.text)
    }

    @Test
    fun aLikeIsNeverUnreadNorNotified() {
        val chat = single(msg(5, me, "hi"), msg(6, b, LIKE, "5"))
        assertEquals(0, unreadCount(chat, me, null))
        assertEquals(0, unreadCount(single(msg(6, b, LIKE, "5")), me, null))
    }

    @Test
    fun whatIsNotALikeStaysAMessage() {
        assertFalse("a heart answering nothing", msg(6, b, LIKE).isLike)
        assertFalse("with a picture", msg(6, b, LIKE, "5").copy(hasMedia = true, media = "AAAA").isLike)
        assertFalse("another text", msg(6, b, "$LIKE!", "5").isLike)
        assertTrue(msg(6, b, LIKE, "5").isLike)
    }

    @Test
    fun aLikeOfAMessageNotKnownStaysALine() {
        // Its message is missing, comes later, is a like itself, or is in the older contracts' own numbering.
        assertEquals(1, single(msg(6, b, LIKE, "5")).messages.size)
        assertEquals(2, single(msg(6, b, LIKE, "7"), msg(7, me, "later")).messages.size)
        val ofALike = single(msg(5, me, "hi"), msg(6, b, LIKE, "5"), msg(7, me, LIKE, "6"))
        assertEquals(listOf(5L, 7L), ofALike.messages.map { it.messageId })
        val older = msg(5, b, LIKE, "3").copy(format = "", messageId = 0)
        val chat = single(msg(3, me, "v7"), older)
        assertEquals(2, chat.messages.size)
        assertNull(chat.answered(older))
        assertTrue(chat.likedBy(chat.messages[0]).isEmpty())
        assertFalse("no id: neither liked nor answered", older.canAnswer)
    }

    @Test
    fun aPrivateMessageIsNotQuotedInAPublicConversation() {
        val chats = conversations(listOf(msg(5, me, "secret"), msg(6, b, "answer", "5", kind = KIND_PUBLIC)), me, emptyMap())
        val public = chats.first { it.kind == KIND_PUBLIC }
        assertNull(public.answered(public.messages.single()))
    }

    @Test
    fun whatIsAnsweredIsKeptAndReadAgainWhenAnEarlierBuildDidNot() {
        val message = msg(6, b, "yes", "5")
        assertEquals(message, ChatMessage.fromJson(JSONObject(message.toJson().toString())))
        assertFalse(message.incomplete)
        val call = Message17Call("0xr", 100, 1000, 0, b, 6, true, bytesToHex(encodePublicMessage(listOf(b, me), MessageBody("yes", replyToMessageId = "5"))))
        val store = readV17Messages(ChatStore(), listOf(call), me) { error("public: no key needed") }
        assertEquals("5", store.messages.single().replyTo)
        val old = store.copy(messages = store.messages.map { it.copy(replyTo = "") })
        assertTrue(old.messages.single().incomplete)
        assertEquals(store, readV17Messages(old, listOf(call), me) { error("public: no key needed") })
    }

    @Test
    fun aLikeSentShowsUntilItsBlockIsReadApartFromThePosts() {
        val sent = SentList()
        sent.add("0xa", null, messageLikeOf = 5)
        assertEquals(setOf(5L), sent.messageLikes)
        assertTrue("post 5 is something else", sent.likes.isEmpty())
        sent.inBlock("0xa", 10)
        sent.scanned(9)
        assertEquals(setOf(5L), sent.messageLikes)
        sent.scanned(10)
        assertTrue(sent.messageLikes.isEmpty())
    }
}
