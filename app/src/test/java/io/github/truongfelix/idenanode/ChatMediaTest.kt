package io.github.truongfelix.idenanode

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The pictures of messages: encrypted for the people of the conversation, as the website does. */
class ChatMediaTest {
    private val picture = ByteArray(5000) { (it * 7).toByte() }

    @Test
    fun anEncryptedFileOpensWithItsKeyOnly() {
        val (file, key) = encryptIpfsFile(picture)
        assertEquals("its 12-byte start and 16-byte seal", picture.size + 28, file.size)
        assertArrayEquals(picture, decryptIpfsFile(file, key))
        assertNull(decryptIpfsFile(file, encryptIpfsFile(picture).second))
        val changed = file.clone().also { it[100] = (it[100] + 1).toByte() }
        assertNull("changed on the way", decryptIpfsFile(changed, key))
        assertFalse("a new key each time", key == encryptIpfsFile(picture).second)
    }

    @Test
    fun onlyAPublicConversationStoresItOpen() {
        val media = ChatMedia(ImageDraft(mapOf(800 to picture), 800))
        assertEquals("", media.stored(KIND_PUBLIC).second)
        assertSame(picture, media.stored(KIND_PUBLIC).first)
        val (file, key) = media.stored(KIND_PRIVATE)
        assertArrayEquals(picture, decryptIpfsFile(file, key))
        assertSame("tried again: the same file, not paid twice", file, media.stored(KIND_PRIVATE).first)
        assertArrayEquals(picture, media.stored(KIND_CLEAR).let { decryptIpfsFile(it.first, it.second) })
    }
}
