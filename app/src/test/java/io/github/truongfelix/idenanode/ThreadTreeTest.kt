package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadTreeTest {
    private fun comment(id: Long, replyTo: Long) = SocialPost(
        id,
        PostCall("0x%08x".format(id), id, id, 0, "0xa", "text $id", replyTo.toString(), discussChannel(10), hasMedia = false),
        emptyList(),
        emptyList(),
        emptyList(),
    )

    @Test
    fun commentsNestUnderWhatTheyAnswer() {
        // Reply 10: 11 and 14 answer it, 12 answers 11, 13 answers 12, 15 answers an unknown comment.
        val tree = commentTree(10, listOf(comment(11, 10), comment(12, 11), comment(13, 12), comment(14, 10), comment(15, 99)))
        assertEquals(listOf(11L, 14L, 15L), tree.map { it.comment.id })
        val first = tree[0]
        assertEquals(listOf(12L), first.children.map { it.comment.id })
        assertEquals(listOf(13L), first.children[0].children.map { it.comment.id })
        assertEquals(2, first.descendants)
        assertEquals(0, tree[1].descendants)
        assertTrue(first.contains(13))
        assertFalse(first.contains(14))
    }

    @Test
    fun aLoopStillShowsEveryComment() {
        val tree = commentTree(10, listOf(comment(11, 12), comment(12, 11), comment(13, 13)))
        assertEquals(setOf(11L, 12L, 13L), tree.flatMap { listOf(it.comment.id) + it.children.map { c -> c.comment.id } }.toSet())
        assertEquals(3, tree.size + tree.sumOf { it.descendants })
    }

    /** Reply 10 with [comments], under post 1. */
    private fun thread(comments: List<SocialPost>): SocialPost {
        val reply = SocialPost(10, comment(10, 1).call.copy(author = "0xr", channel = ""), emptyList(), emptyList(), comments)
        return SocialPost(1, comment(1, 0).call.copy(replyTo = "", channel = ""), emptyList(), emptyList(), listOf(reply))
    }

    @Test
    fun aThreadIsOneLinePerCommentBehindItsRails() {
        val post = thread(listOf(comment(11, 10), comment(12, 11), comment(13, 12), comment(14, 10)))
        val rows = threadRows(replyTrees(post), indent = 3) { false }
        assertEquals(listOf(10L, 11L, 12L, 13L, 14L), rows.map { it.item.id })
        assertEquals(listOf(0, 1, 2, 3, 1), rows.map { it.depth })
        assertEquals(listOf(listOf(10L), listOf(10L, 11L), listOf(10L, 11L, 12L), listOf(10L, 11L, 12L), listOf(10L, 14L)), rows.map { it.rails })
        assertEquals("past the last indented level, no rail of its own", listOf(true, true, true, false, true), rows.map { it.indented })
        assertEquals(listOf(null, "0xr", "0xa", "0xa", "0xr"), rows.map { it.answered })
        assertTrue(rows.all { it.replyId == 10L })

        val folded = threadRows(replyTrees(post), indent = 3) { it.id == 11L }
        assertEquals(listOf(10L, 11L, 14L), folded.map { it.item.id })
        assertEquals("what it hides", 2, folded[1].hidden)
        assertEquals("a comment folded away: the line that holds it", 1, rowOf(folded, post, 13))
        assertEquals(2, rowOf(folded, post, 14))
        assertEquals(null, rowOf(folded, post, 99))
    }

    @Test
    fun aLongChainIsReadWithoutRecursion() {
        val count = 20_000L
        val post = thread((1..count).map { comment(10 + it, 9 + it) })
        val trees = replyTrees(post)
        assertEquals(count.toInt(), trees[0].descendants)
        assertTrue(trees[0].contains(10 + count))
        val rows = threadRows(trees, indent = 6) { false }
        assertEquals(count.toInt() + 1, rows.size)
        assertEquals(6, rows.last().rails.size)
        assertEquals(rows.size - 1, rowOf(rows, post, 10 + count))
        // Community moderation: all hidden but the last, all stay as placeholders over it.
        val hidden = post.replies[0].replies.dropLast(1).associate { it.call.hash to HiddenPost("0xm", 1, "", 0) }
        val moderated = moderatedFeed(listOf(post), ModerationState(hidden = hidden), null)
        assertEquals(count.toInt(), moderated.feed[0].replies[0].replies.size)
        assertEquals(count.toInt() - 1, moderated.placeholders.size)
        // A blocked account at the top: everything under it leaves with it.
        val byBlocked = thread(post.replies[0].replies.mapIndexed { i, it -> if (i == 0) it.copy(call = it.call.copy(author = "0xb")) else it })
        assertTrue(threadPost(listOf(byBlocked), 1, Hiding(blocked = setOf("0xb")), "0xme")!!.replies[0].replies.isEmpty())
    }

    @Test
    fun twoThreadsOfEachFivePostsShowAnAd() {
        for (salt in listOf(0L, 1L, -7L, 123456789L)) {
            for (group in 0 until 50) {
                val shown = (0 until POSTS_PER_AD).count { threadShowsAd(group * POSTS_PER_AD + it, salt) }
                assertEquals(THREAD_ADS_PER_GROUP, shown)
            }
        }
        // The same post keeps its answer while the app runs (same salt).
        assertEquals(threadShowsAd(17, 42), threadShowsAd(17, 42))
        assertFalse("a post not in the feed", threadShowsAd(-1, 42))
        // Another app start picks other posts somewhere.
        assertTrue((0 until 100).any { threadShowsAd(it, 1) != threadShowsAd(it, 2) })
    }

    @Test
    fun twoLongChainsAreComparedWithoutRecursion() {
        val trees = List(2) { replyTrees(thread((1..50_000L).map { comment(10 + it, 9 + it) })) }
        assertFalse(trees[0] == trees[1])
    }
}
