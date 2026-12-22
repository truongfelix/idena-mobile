package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IpfsStoreTest {
    private val hour = 60 * 60_000L
    private val now = 1_000 * 24 * hour

    @Test
    fun aMarkOfUnavailableContentLastsAnHour() {
        assertTrue(unavailableStill(now, now))
        assertTrue(unavailableStill(now - hour + 1, now))
        assertFalse(unavailableStill(now - hour, now))
        // The clock was set back.
        assertFalse(unavailableStill(now + 1, now))
    }

    @Test
    fun nothingGoesBelowTheLimit() {
        assertEquals(emptyList<String>(), ipfsToDelete(listOf(KeptFile("a", 60, 1), KeptFile("b", 40, 2)), now, limit = 100))
    }

    @Test
    fun theContentUnusedForLongestGoesFirstUntilATenthIsFree() {
        val files = listOf(KeptFile("new", 50, 30), KeptFile("old", 5, 10), KeptFile("older", 8, 5), KeptFile("mid", 40, 20))
        // 103 bytes: down to 90 at most.
        assertEquals(listOf("older", "old"), ipfsToDelete(files, now, limit = 100))
    }

    @Test
    fun theAccountsOwnContentStays() {
        val files = listOf(
            KeptFile("mine", 90, 1), KeptFile("mine.own", 0, now - 24 * hour),
            KeptFile("sentLongAgo", 20, 2), KeptFile("sentLongAgo.own", 0, now - 31 * 24 * hour),
            KeptFile("other", 10, 3),
        )
        assertEquals(listOf("sentLongAgo.own", "sentLongAgo", "other"), ipfsToDelete(files, now, limit = 100))
    }

    @Test
    fun oldMarksAndCutWritesGo() {
        val files = listOf(
            KeptFile("a.unavailable", 0, now - 2 * hour), KeptFile("b.unavailable", 0, now - 1),
            KeptFile("c.tmp", 5, now - 2 * hour), KeptFile("d.tmp", 5, now - 1),
        )
        assertEquals(listOf("a.unavailable", "c.tmp"), ipfsToDelete(files, now))
    }
}
