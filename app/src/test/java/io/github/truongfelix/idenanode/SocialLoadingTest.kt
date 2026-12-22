package io.github.truongfelix.idenanode

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SocialLoadingTest {
    private fun feed(
        restored: Boolean = true, ready: Boolean = true, scanning: Boolean = true, failed: Boolean = false,
        waitsForBlocks: Boolean = false, historyDone: Boolean = false,
    ) = isFirstLoad(restored, ready, scanning, failed, waitsForBlocks, historyDone)

    private fun chats(
        restored: Boolean = true, answers: Boolean = true, failed: Boolean = false, read: Boolean = false,
        hasScan: Boolean = true, starts: Boolean = false,
    ) = isFirstChatLoad(restored, answers, failed, read, hasScan, starts)

    @Test
    fun anEmptyFeedLoadsWhileTheScanIsReadBackOrGoesOn() {
        assertTrue(feed(restored = false, ready = false))
        assertTrue(feed())
    }

    @Test
    fun anEmptyFeedDoesNotLoadWhenNothingIsRead() {
        assertFalse("off, syncing or in a validation", feed(ready = false))
        assertFalse("Scan blocks off", feed(scanning = false))
        assertFalse("the last step failed", feed(failed = true))
        assertFalse("waiting for the newest blocks", feed(waitsForBlocks = true))
        assertFalse("all read: there is nothing", feed(historyDone = true))
    }

    @Test
    fun conversationsLoadUntilTheMessagesWereLookedFor() {
        assertTrue(chats(restored = false, answers = false))
        assertTrue(chats())
        assertTrue("the scan starts", chats(hasScan = false, starts = true))
        assertFalse(chats(read = true))
        assertFalse("node off", chats(answers = false))
        assertFalse(chats(failed = true))
        assertFalse("no scan and none that starts", chats(hasScan = false))
    }
}
