package io.github.truongfelix.idenanode

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The posts saved ([savedEntries]) and the draft kept on the phone ([DraftStore]). */
class SocialSavedTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun post(id: Long, author: String = "0xa", deleted: Boolean = false, replies: List<SocialPost> = emptyList()) = SocialPost(
        id, PostCall("0xH$id", id, 0, 0, author, "text", "", "", hasMedia = false), emptyList(), emptyList(), replies,
    ).copy(deleted = deleted)

    @Test
    fun theLastSavedIsFirstAndWhatCannotShowSaysWhy() {
        val scanned = listOf(post(1, replies = listOf(post(2), post(3, "0xe"))), post(4, "0xe", replies = listOf(post(5))), post(6), post(7), post(8, deleted = true, replies = listOf(post(9))))
        val moderated = ModeratedFeed(scanned.filter { it.id != 6L }, mapOf("0xh7" to "spam"))
        val entries = savedEntries(listOf(1, 2, 3, 5, 6, 7, 8, 99).map { "0xh$it" }, moderated, scanned, setOf("0xe"), "0xme")
        assertEquals(
            listOf(
                "0xh99" to NotShown.NotRead, "0xh8" to NotShown.Deleted, "0xh7" to NotShown.Moderated, "0xh6" to NotShown.Moderated,
                "0xh5" to NotShown.Blocked, "0xh3" to NotShown.Blocked, "0xh2" to null, "0xh1" to null,
            ),
            entries.map { it.hash to it.why },
        )
        assertEquals(listOf(1L to 2L, 1L to 1L), entries.takeLast(2).map { it.threadId to it.post?.id })
        assertNull("one's own shows", savedEntries(listOf("0xh4"), moderated, scanned, setOf("0xe"), "0xe").single().why)
    }

    @Test
    fun aDraftIsReadBackWhole() {
        val store = DraftStore(folder.root)
        assertEquals(EditorContent("", null, false), store.load())
        val image = ImageDraft(mapOf(480 to byteArrayOf(1, 2), 960 to ByteArray(100_000) { it.toByte() }), 960)
        val content = EditorContent("Hello\n\"you\" 😀", image, true, "idena")
        store.saveText(content)
        store.saveMedia(image)
        val read = DraftStore(folder.root).load()
        assertEquals(content.copy(image = null), read.copy(image = null))
        assertEquals(listOf(480, 960), read.image!!.sizes.keys.toList())
        assertEquals(960 to image.type, read.image!!.chosen to read.image!!.type)
        assertArrayEquals(image.bytes, read.image!!.bytes)
        store.saveText(EditorContent("", null, false))
        store.saveMedia(null)
        assertEquals("nothing is left", 0, folder.root.list()!!.size)
    }

    @Test
    fun aDamagedDraftCountsAsNothing() {
        val store = DraftStore(folder.root)
        store.saveText(EditorContent("kept", null, false))
        store.saveMedia(ImageDraft.asIs(ByteArray(1_000), "video/mp4"))
        val media = File(folder.root, "draft_media")
        media.writeBytes(media.readBytes().copyOf(500))
        assertEquals(EditorContent("kept", null, false), store.load())
        File(folder.root, "draft.json").writeText("{")
        assertTrue(store.load().text.isEmpty())
    }

    @Test
    fun aReplyDoesNotFollowToAnotherThread() {
        val a = SocialPage.Thread(1)
        val profile = SocialPage.Profile("0xa")
        assertTrue(leavesThread(listOf(a), SocialPage.Thread(2)))
        assertTrue("through a profile too", leavesThread(listOf(a, profile), SocialPage.Thread(2)))
        assertEquals("a reply of the same thread", false, leavesThread(listOf(a), SocialPage.Thread(1, 5)))
        assertEquals(false, leavesThread(listOf(a), profile))
        assertEquals(false, leavesThread(listOf(profile), SocialPage.Thread(2)))
    }
}
