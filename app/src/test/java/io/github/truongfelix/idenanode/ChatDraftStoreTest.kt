package io.github.truongfelix.idenanode

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatDraftStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val me = "0x" + "1".repeat(40)
    private val key = conversationKey(listOf(me, "0x" + "a".repeat(40)))
    private val answered = ChatMessage("0x7", 9, 90, 0, "0xa", listOf("0xa", me), "when?", format = KIND_PRIVATE, messageId = 7)
    private fun store(address: String = me) = ChatDraftStore(folder.root, address)
    private fun picture(byte: Byte) = ChatMedia(ImageDraft(linkedMapOf(512 to byteArrayOf(byte), 1024 to byteArrayOf(byte, byte)), 1024, "image/webp"))
    private fun mediaFiles() = File(folder.root, "message_media-$me").listFiles().orEmpty().map { it.name }.toSet()

    @Test
    fun aDraftComesBackWholeAfterTheAppWasClosed() {
        val media = picture(3)
        store().save(UnsentMessages(mapOf(key to ChatDraft("at ten ", answered, media), "other" to ChatDraft("words"))))
        val drafts = store().load().drafts
        assertEquals(setOf(key, "other"), drafts.keys)
        val back = drafts.getValue(key)
        assertEquals("at ten ", back.text)
        assertEquals(answered, back.reply)
        assertArrayEquals(media.image.bytes, back.media!!.image.bytes)
        assertEquals(1024, back.media!!.image.chosen)
        assertEquals("the same key: its file is not paid for twice", media.sealed.second, back.media!!.sealed.second)
        assertArrayEquals(media.sealed.first, back.media!!.sealed.first)
        assertTrue("another account has none", store("0x2").load().drafts.isEmpty())
    }

    @Test
    fun whatIsNoLongerWrittenLeavesNoFile() {
        val first = picture(1)
        val second = picture(2)
        store().save(UnsentMessages(mapOf(key to ChatDraft("", media = first))))
        store().save(UnsentMessages(mapOf(key to ChatDraft("", media = second))))
        assertEquals(setOf(second.id), mediaFiles())
        store().save(UnsentMessages())
        assertEquals("nothing left behind", emptyList<String>(), folder.root.list().orEmpty().toList())
        assertEquals(UnsentMessages(), store().load())
    }

    @Test
    fun aMessageOnItsWayIsFollowedAgainOrSaidUncertain() {
        fun out(text: String, step: SendStep, hash: String? = null) = OutgoingMessage(9, key, ChatDraft(text), 100, step, hash, setOf("0x1"))
        store().save(
            UnsentMessages(
                outgoing = listOf(
                    out("asked", SendStep.Started), out("taken", SendStep.Taken("0x5"), "0x5"), out("in a block", SendStep.InBlock, "0x6"), out("refused", SendStep.Failed("no coins", false)),
                ),
            ),
        )
        val back = store().load().outgoing
        assertEquals(listOf("asked", "taken", "in a block", "refused"), back.map { it.draft.text })
        assertEquals("the node may have taken it", true, back[0].failed?.unsure)
        assertEquals(SendStep.Taken("0x5"), back[1].step)
        assertEquals(SendStep.Taken("0x6"), back[2].step)
        assertEquals(SendStep.Failed("no coins", false), back[3].step)
        assertEquals(setOf("0x1"), back[0].before)
        assertEquals(100L, back[0].time)
        val outbox = ChatOutbox()
        val since = outbox.start(key, ChatDraft("since"), 200, emptySet())
        val restored = outbox.restore(back)
        assertEquals("before those sent since, each with its own id", listOf("asked", "taken", "in a block", "refused", "since"), outbox.items.map { it.draft.text })
        assertEquals(5, outbox.items.map { it.id }.toSet().size)
        assertFalse(since in restored.map { it.id })
    }

    @Test
    fun aFileThatCannotBeReadCountsAsNothing() {
        File(folder.root, "message_drafts-$me.json").writeText("{broken")
        assertEquals(UnsentMessages(), store().load())
        val media = picture(1)
        store().save(UnsentMessages(mapOf(key to ChatDraft("with a picture", media = media))))
        File(folder.root, "message_media-$me/${media.id}").writeBytes(byteArrayOf(1, 2))
        val back = store().load().drafts.getValue(key)
        assertEquals("its text stays", "with a picture", back.text)
        assertNull(back.media)
    }

    @Test
    fun onlyWhatWasNotReadIsKept() {
        fun sent(id: Long, step: SendStep, hash: String?) = OutgoingMessage(id, key, ChatDraft("hi"), 100, step, hash)
        fun read(hash: String) = ChatMessage(hash, 11, 110, 0, me, listOf(me), "hi")
        val taken = sent(1, SendStep.InBlock, "0x5")
        val refused = sent(2, SendStep.Failed("no", false), null)
        assertEquals(listOf(taken, refused), unsentToKeep(listOf(taken, refused), emptyList()))
        assertEquals(listOf(refused), unsentToKeep(listOf(taken, refused), listOf(read("0x5"))))
        val unsure = sent(3, SendStep.Failed("no answer", true), null)
        assertEquals("else its message would be taken for the uncertain one", listOf(taken, unsure), unsentToKeep(listOf(taken, unsure), listOf(read("0x5"))))
    }

    @Test
    fun whatWasWrittenSinceTheStartStays() {
        val drafts = ChatDrafts()
        drafts.texts[key] = "new"
        drafts.restore(mapOf(key to ChatDraft("old", answered), "other" to ChatDraft("kept")))
        assertEquals("new", drafts.texts[key])
        assertNull(drafts.replies[key])
        assertEquals("kept", drafts.texts["other"])
        drafts.texts["empty"] = "  "
        assertEquals(setOf(key, "other"), drafts.all().keys)
    }
}
