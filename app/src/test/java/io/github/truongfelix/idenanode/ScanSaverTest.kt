package io.github.truongfelix.idenanode

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the scan is written to the phone, and how. */
class ScanSaverTest {
    private val start = SOCIAL_FIRST_BLOCK
    private var now = 0L
    private val written = ArrayList<SocialCache>()
    private var failure: Throwable? = null
    private val saver = ScanSaver({ now }) { cache ->
        failure?.let { throw it }
        written += cache
    }

    private fun scan(high: Long, posts: Int = 1) =
        SocialCache(start, high, (1..posts).map { PostCall("p$it", start + it, 0, 0, "0xa", "post $it", "", "", false, id = it.toLong()) }, emptyMap(), high)

    @Test
    fun aScanThatFoundNothingIsRarelyWritten() {
        saver.loaded(scan(start + 10))
        for (block in 1..20) {
            now += 20_000
            saver.offer(scan(start + 10 + block))
        }
        assertTrue("a block every 20 seconds, nothing found", written.isEmpty())
        saver.flush()
        assertEquals("the app leaves the screen", listOf(scan(start + 30)), written)
        saver.flush()
        assertEquals("nothing new to write", 1, written.size)
        now += 600_000
        saver.offer(scan(start + 60))
        assertEquals(2, written.size)
    }

    @Test
    fun whatWasFoundIsWrittenWithinAMinute() {
        saver.offer(scan(start + 10))
        assertEquals("a first scan at once", 1, written.size)
        now += 20_000
        saver.offer(scan(start + 11, posts = 2))
        assertEquals(1, written.size)
        now += 40_000
        saver.offer(scan(start + 13, posts = 2))
        assertEquals("the newest scan, once", scan(start + 13, posts = 2), written.last())
        assertEquals(2, written.size)
        now += 60_000
        saver.offer(scan(start + 10_013, posts = 2))
        assertEquals("a long way read", 3, written.size)
    }

    @Test
    fun aWriteThatFailsIsTriedAgain() {
        failure = OutOfMemoryError("no memory")
        saver.offer(scan(start + 10))
        saver.offer(scan(start + 11))
        assertTrue(written.isEmpty())
        failure = null
        now += 60_000
        saver.offer(scan(start + 12))
        assertEquals(listOf(scan(start + 12)), written)
    }

    @Test
    fun aLargeInlineMediaOfAnEarlierBuildIsNotKept() {
        val large = scan(start + 10).let { it.copy(posts = listOf(it.posts[0].copy(hasMedia = true, media = "A".repeat(PostCall.MAX_INLINE_MEDIA + 1), mediaType = "image/png"))) }
        val read = SocialCache.fromJson(JSONObject(StringBuilder().also(large::writeTo).toString()))!!
        assertTrue(read.posts[0].hasMedia)
        assertEquals("", read.posts[0].media)
        assertFalse("what the website puts in a post stays", "A".repeat(7_000).length > PostCall.MAX_INLINE_MEDIA)
    }
}
