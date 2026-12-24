package io.github.truongfelix.idenanode

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatSearchTest {
    private val me = "0x" + "1".repeat(40)
    private val alice = "0x" + "a".repeat(40)
    private val bob = "0x" + "b".repeat(40)

    private fun message(hash: String, height: Long, from: String, text: String, with: String = from) =
        ChatMessage(hash, height, height * 20, 0, from, listOf(from, if (from == me) with else me), text, format = KIND_PRIVATE, messageId = height)

    private fun chats(vararg messages: ChatMessage) = conversations(messages.toList(), me, emptyMap(), emptyList())

    @Test
    fun aMessageIsFoundByItsWordsWhateverTheirCapitalsAndAccents() {
        val all = chats(message("0x1", 1, alice, "Le Café de la gare"), message("0x2", 2, me, "ok, au cafe", alice), message("0x3", 3, bob, "nothing"), message("0x4", 4, bob, "ipfs://cafe"))
        assertEquals("the newest first; not a text that is on IPFS", listOf("0x2", "0x1"), findMessages(all, " CAFÉ ").map { it.message.hash })
        assertEquals(listOf(alice), findMessages(all, "gare").single().conversation.others)
        assertTrue("one letter is in every message", findMessages(all, "a").isEmpty())
    }

    @Test
    fun theLineShowsTheWordsFound() {
        assertEquals("a short one", lineAround("a short one", "short"))
        val long = "First there were many words nobody looked for\nand then the station came"
        val line = lineAround(long, "Station")
        assertTrue(line, line.startsWith("…") && "station" in line && line.length < 45)
        assertEquals("not found as typed (accents): from its start", "Le café", lineAround("Le café", "cafe"))
    }

    @Test
    fun aPinnedConversationStaysFirst() {
        val all = chats(message("0x1", 1, alice, "one"), message("0x2", 2, bob, "two"))
        assertEquals(listOf(bob, alice), pinnedFirst(all, emptySet()).map { it.others.single() })
        assertEquals(listOf(alice, bob), pinnedFirst(all, setOf(conversationKey(listOf(me, alice)))).map { it.others.single() })
    }

    @Test
    fun aMutedConversationDoesNotNotifyAndTheChoiceIsKept() {
        val known = mapOf(alice to Person(alice, "Alice", message = true))
        val key = conversationKey(listOf(me, alice))
        val store = ChatStore(messages = listOf(message("0x1", 1, alice, "hello")))
        assertEquals(alice, chatNotices(store, me, known).single().face)
        assertTrue(chatNotices(store.copy(mutedChats = setOf(key)), me, known).isEmpty())
        val kept = store.copy(mutedChats = setOf(key), pinnedChats = setOf("other"))
        assertEquals(kept, ChatStore.fromJson(JSONObject(kept.toJson().toString())))
    }

    @Test
    fun theDetailsHoldThePicturesOnly() {
        fun media(hash: String, type: String, media: String = "ipfs://$hash") = message(hash, 1, alice, "").copy(hasMedia = true, media = media, mediaType = type)
        val all = listOf(media("0x1", "image/webp"), media("0x2", "video/mp4"), media("0x3", "image/svg+xml"), media("0x4", "image/png"), media("0x5", "image/png", ""), message("0x6", 2, alice, "text"))
        assertEquals("the newest first", listOf("0x4", "0x1"), sharedPictures(all).map { it.hash })
        assertNull("one person: their status instead", peopleCount(listOf(alice), null))
        assertEquals(3, peopleCount(listOf(alice, bob), null))
    }

    @Test
    fun aShortcutNamesNobody() {
        val id = ChatBubbles.shortcutId(conversationKey(listOf(me, alice)))
        assertTrue(alice.drop(2) !in id)
        assertEquals(id, ChatBubbles.shortcutId(conversationKey(listOf(alice, me))))
    }
}
