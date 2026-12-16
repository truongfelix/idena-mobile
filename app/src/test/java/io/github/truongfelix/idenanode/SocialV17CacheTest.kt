package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The scan across contract v7's arrival (SocialScan.kt): a saved v12 scan converted, never scanned again. */
class SocialV17CacheTest {
    private val a = "0x" + "a".repeat(40)
    private val b = "0x" + "b".repeat(40)
    private val cut = SOCIAL_FIRST_BLOCK

    private fun post(hash: String, author: String, height: Long, version: String = "", id: Long = 0) =
        PostCall(hash, height, height, 0, author, "text $hash", "", "", false, version = version, id = id)

    private class Source(
        private val head: Long,
        private val v12Authors: Map<Long, String> = emptyMap(),
        private val chain: List<PostCall> = emptyList(),
    ) : SocialSource {
        val ranges = ArrayList<Triple<Long, Long, String>>()
        val authorReads = ArrayList<String>()

        override fun batchSize() = 1_000_000L

        override fun head() = head

        override fun calls(from: Long, to: Long, version: SocialVersion): BlockCalls {
            ranges += Triple(from, to, version.name)
            val found = chain.filter { it.height in from..to && (it.version.ifEmpty { CURRENT_VERSION.name }) == version.name }
            return BlockCalls(found, emptyList())
        }

        override fun authors(version: SocialVersion): Map<Long, String> {
            authorReads += version.name
            return if (version.name == "v12") v12Authors else emptyMap()
        }
    }

    /** A scan as builds before v7 saved it: v12 current, its author map read at [authorsHeight]. */
    private fun v12Scan(high: Long, authorsHeight: Long = high) = SocialCache(
        low = HISTORY_START, high = high,
        posts = listOf(post("old1", a, V12_FIRST_BLOCK + 5), post("old2", b, cut - 10), post("after", a, cut + 3)),
        authors = mapOf(1L to a, 2L to b, 3L to a), authorsHeight = authorsHeight,
        tips = listOf(TipCall("t", cut - 5, cut - 5, 0, b, "1", "1", "1")),
        olderAuthors = mapOf("v11" to emptyMap()),
    ).toJson().put("contract", V12_CONTRACT).put("version", 6)

    @Test
    fun aSavedV12ScanBecomesV12sPartOfAV17Scan() {
        val read = SocialCache.fromJson(v12Scan(cut + 20))!!
        assertEquals("v17's scan goes on from the switch", cut - 1, read.high)
        assertEquals(cut - 1, read.authorsHeight)
        assertEquals("its calls from the switch on are v12's tail", listOf("old1", "old2", "after"), read.posts.map { it.hash })
        assertEquals(cut + 20, read.v12High)
        assertEquals("its map was read with them", cut + 20, read.v12AuthorsHeight)
        assertTrue(read.posts.all { it.version == "v12" } && read.tips.all { it.version == "v12" })
        assertEquals(mapOf(1L to a, 2L to b, 3L to a), read.olderAuthors["v12"])
        assertTrue(read.authors.isEmpty())
        // v12's posts keep their ids, below the current contract's; its tail is hidden, as on the website.
        val feed = read.feed()
        assertEquals(listOf(V12_VERSION.appId(2), V12_VERSION.appId(1)), feed.map { it.id })
        assertTrue(feed.all { it.isOlder && it.id < 0 })
        assertEquals(1, feed.last().tips.size)
        // Saved again, it is a scan of v17.
        val again = SocialCache.fromJson(read.toJson())!!
        assertEquals(read, again)
        assertNull("another contract's", SocialCache.fromJson(read.toJson().put("contract", a)))
        assertNull("an unknown version", SocialCache.fromJson(read.toJson().put("version", 8)))
    }

    @Test
    fun aScanLeftBeforeTheSwitchReadsV12sLastBlocksThenV17sThenV12sTailAndMapOnce() {
        val read = SocialCache.fromJson(v12Scan(cut - 100))!!
        assertEquals(cut - 100, read.high)
        assertNull("its map was read before the switch", read.olderAuthors["v12"])
        assertEquals(-1L, read.v12AuthorsHeight)
        val source = Source(cut + 50, v12Authors = mapOf(1L to a, 2L to b, 3L to a, 4L to b))
        val next = checkNewBlocks(read, source) {}
        assertEquals(listOf(Triple(cut - 99, cut - 1, "v12"), Triple(cut, cut + 50, "v17"), Triple(cut, cut + 50, "v12")), source.ranges)
        assertEquals(listOf("v12", "v17"), source.authorReads)
        assertEquals(4, next.olderAuthors["v12"]!!.size)
        assertEquals(cut + 50, next.v12AuthorsHeight)
        assertEquals(cut + 50, next.authorsHeight)
        // Read once: the next pass reads no map of v12.
        val later = Source(cut + 60)
        checkNewBlocks(next, later) {}
        assertEquals(listOf("v17"), later.authorReads)
    }

    @Test
    fun aScanSavedAfterTheSwitchIsReadAgainWithNoBlockTwice() {
        // Saved by a build before v7 that started its scan after the switch: v12's tail alone, not from its start.
        val saved = SocialCache(
            low = cut + 1_000, high = cut + 2_000, posts = listOf(post("tail", a, cut + 1_500)), authors = mapOf(7L to a),
            authorsHeight = cut + 2_000, tips = listOf(TipCall("t", cut + 1_600, cut + 1_600, 0, b, "7", "1", "1")),
        ).toJson().put("contract", V12_CONTRACT).put("version", 6)
        val read = SocialCache.fromJson(saved)!!
        assertEquals(cut, read.low)
        assertEquals(cut - 1, read.high)
        assertTrue(read.posts.isEmpty() && read.tips.isEmpty())
        assertEquals(-1L, read.v12AuthorsHeight)
        val v7Post = post("n1", b, cut + 1_200, id = 1)
        val tip7 = TipCall("t7", cut + 1_300, cut + 1_300, 0, a, "1", "1", "1")
        val source = object : SocialSource by Source(cut + 3_000) {
            override fun calls(from: Long, to: Long, version: SocialVersion) =
                if (version.name == "v17") BlockCalls(listOf(v7Post).filter { it.height in from..to }, listOf(tip7).filter { it.height in from..to })
                else BlockCalls(emptyList(), emptyList())
        }
        var next = checkNewBlocks(read, source) {}
        next = scanOlderBlocks(next, source) {}
        assertEquals("v7's post and tip once each", listOf("n1"), next.posts.filter { !it.isOlder }.map { it.hash })
        assertEquals(listOf("t7"), next.tips.filter { it.version.isEmpty() }.map { it.hash })
        assertTrue("the history goes on below the switch", next.low < cut)
    }

    @Test
    fun v12sPostsShowAsFarAsScannedOnceItsTailAndMapAreRead() {
        // A new scan: v7 from the switch, the history a little way into v12 (far above its first block).
        val c = post("c", a, cut - 30, version = "v12")
        val d = post("d", b, cut - 20, version = "v12")
        val e = post("e", a, cut + 5, version = "v12")
        val reply = PostCall("r", cut + 6, cut + 6, 0, b, "late reply", "12", "", false, version = "v12")
        val cache = SocialCache(
            low = cut - 100, high = cut + 50, posts = listOf(c, d, e, reply), authors = emptyMap(), authorsHeight = cut + 50,
            tips = listOf(TipCall("late", cut + 7, cut + 7, 0, b, "11", "1", "1", version = "v12")),
            olderAuthors = mapOf("v12" to (1L..10L).associateWith { "0x" + "9".repeat(40) } + mapOf(11L to a, 12L to b, 13L to a, 14L to b)),
            v12High = cut + 50, v12AuthorsHeight = cut + 50,
        )
        val feed = cache.feed()
        // Ids 11 and 12 (c, d) from the newest down; e (13) and the reply (14) came after the switch: hidden.
        assertEquals(listOf(V12_VERSION.appId(12), V12_VERSION.appId(11)), feed.map { it.id })
        assertTrue("a tip after the switch is hidden", feed.all { it.tips.isEmpty() })
        assertTrue(cache.low > V12_VERSION.from)
        // Without its tail and map read, v12 waits for the history, as before.
        assertTrue(cache.copy(v12AuthorsHeight = -1).feed().isEmpty())
    }

    @Test
    fun theCurrentFeedIsV17sWithItsLikesAndDeletions() {
        val cache = SocialCache(
            low = cut, high = cut + 10, posts = listOf(post("n1", a, cut + 1, id = 1), post("n2", b, cut + 2, id = 2)),
            authors = emptyMap(), authorsHeight = cut + 10,
            likes = listOf(LikeCall("l", cut + 3, cut + 3, 0, 0, b, 1, true)),
            deletes = listOf(DeleteCall("d", cut + 4, cut + 4, 0, 0, b, 2)),
        )
        val feed = cache.feed()
        assertEquals(listOf(1L), feed.map { it.id })
        assertEquals(listOf(b), feed.single().likedBy)
        assertEquals(cache, SocialCache.fromJson(cache.toJson()))
    }
}
