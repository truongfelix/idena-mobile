package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SocialDraftTest {
    private val image = ImageDraft(mapOf(512 to byteArrayOf(1)), 512)
    private val sent = EditorContent("hello", image, textOnIpfs = true)

    @Test
    fun aFailedPostGoesBackToAnEditorThatHoldsNothing() {
        assertEquals(sent, contentToPutBack(sent, "", null))
        assertEquals(sent, contentToPutBack(sent, "  \n", null))
        assertEquals("The draft is back in the editor.", putBackNote(sent, putBack = true))
    }

    @Test
    fun anEditorThatHoldsATextOrAnImageStaysAsItIs() {
        assertNull(contentToPutBack(sent, "new text", null))
        assertNull(contentToPutBack(sent, "", ImageDraft(mapOf(512 to byteArrayOf(2)), 512)))
        assertEquals("The editor holds another draft, so this one was not put back.", putBackNote(sent, putBack = false))
    }

    @Test
    fun aLikeOrATipHasNoDraft() {
        assertNull(contentToPutBack(null, "", null))
        assertNull(putBackNote(null, putBack = false))
    }

    @Test
    fun whatWasWrittenSinceStaysInTheEditor() {
        val image = ImageDraft(mapOf(512 to byteArrayOf(2)), 512)
        val whole = EditorContent("a post", image, textOnIpfs = true, topic = "news")
        assertEquals("nothing since: an empty editor", EditorContent("", null, false, ""), contentAfterSending(whole, whole))
        assertEquals("the text went on, the picture was sent", EditorContent("a post and more", null, true, "news"), contentAfterSending(whole, whole.copy(text = "a post and more")))
        val other = ImageDraft(mapOf(512 to byteArrayOf(2)), 512)
        assertEquals("another picture", EditorContent("", other, true, "news"), contentAfterSending(whole, whole.copy(image = other)))
        assertEquals("another topic", EditorContent("", null, false, "sport"), contentAfterSending(whole, whole.copy(topic = "sport")))
    }

    private val message = ChatMessage("0x1", 11, 220, 0, "0xa", listOf("0xa", "0xb"), "hello")
    private val picture = ChatMedia(ImageDraft(mapOf(512 to byteArrayOf(2)), 512))

    private fun ChatDrafts.write(key: String, text: String) = apply { texts[key] = text; replies[key] = message; media[key] = picture }

    @Test
    fun aMessageLeavesItsFieldOnceSentAndComesBackWhenItFails() {
        val drafts = ChatDrafts().write("k", " hello ")
        val sent = drafts.of("k", "hello")
        drafts.sent("k", sent)
        assertTrue(drafts.texts.isEmpty() && drafts.replies.isEmpty() && drafts.media.isEmpty())
        assertTrue(drafts.putBack("k", sent))
        assertEquals("hello", drafts.texts["k"])
        assertEquals(message, drafts.replies["k"])
        assertTrue(drafts.media["k"] === picture)
    }

    @Test
    fun whatWasWrittenSinceStaysInAConversation() {
        val drafts = ChatDrafts().write("k", "hello")
        val sent = drafts.of("k", "hello")
        drafts.texts["k"] = "hello, and more"
        drafts.sent("k", sent)
        assertEquals("hello, and more", drafts.texts["k"])
        assertTrue("sent", drafts.media.isEmpty() && drafts.replies.isEmpty())
        assertFalse(drafts.putBack("k", sent))
        assertEquals("hello, and more", drafts.texts["k"])
        assertTrue(drafts.media.isEmpty())
    }

    @Test
    fun aDraftGoesAlongToAnotherPrivacy() {
        val drafts = ChatDrafts().write("a-b", "hello")
        drafts.move("a-b", "a-b")
        assertEquals("the same kind", "hello", drafts.texts["a-b"])
        drafts.move("a-b", "public:a-b")
        assertEquals(mapOf("public:a-b" to "hello"), drafts.texts.toMap())
        assertTrue(drafts.media["public:a-b"] === picture)
        drafts.write("a-b", "another")
        drafts.move("public:a-b", "a-b")
        assertEquals("nothing is written over", "another", drafts.texts["a-b"])
        assertEquals("hello", drafts.texts["public:a-b"])
    }
}
