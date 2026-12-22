package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/** What the posts' actions, the threads, the conversations and the waiting screen decide without a screen. */
class SocialViewsTest {
    @Test
    fun aLikeSentCountsAtOnceAndOnce() {
        assertEquals(4, shownLikes(3, counted = false, pending = true))
        // The scan has read it, the sent one still listed: not twice.
        assertEquals(3, shownLikes(3, counted = true, pending = true))
        assertEquals(2, shownLikes(3, counted = true, pending = false))
        assertEquals(3, shownLikes(3, counted = false, pending = false))
        assertEquals(3, shownLikes(3, counted = true, pending = null))
    }

    @Test
    fun aNarrowScreenIndentsFewerLevels() {
        assertTrue(maxIndent(320) < maxIndent(412))
    }

    private fun message(from: String, time: Long, kind: String = "") =
        ChatMessage("0x$from$time", time, time, 0, from, listOf(from, "0xz"), "text", kind = kind)

    @Test
    fun messagesOfOnePersonInARowAreOneRun() {
        val first = message("0xa", 1_000)
        assertTrue(startsRun(null, first))
        assertFalse(startsRun(first, message("0xa", 1_060)))
        assertTrue(startsRun(first, message("0xb", 1_060)))
        assertTrue("after a pause", startsRun(first, message("0xa", 2_000)))
        assertTrue("after a group's line", startsRun(message("0xa", 1_000, kind = "x"), message("0xa", 1_060)))
    }

    @Test
    fun aDayStartsAtMidnightOfThePhonesZone() {
        val zone = ZoneId.of("Europe/Paris")
        val late = message("0xa", Instant.parse("2026-12-21T22:30:00Z").epochSecond)
        val next = message("0xa", Instant.parse("2026-12-21T23:30:00Z").epochSecond)
        assertTrue(startsDay(null, late, zone))
        assertTrue(startsDay(late, next, zone))
        assertFalse(startsDay(late, next, ZoneId.of("UTC")))
    }

    @Test
    fun theCountdownIsAClock() {
        val now = Instant.parse("2026-12-22T13:00:00Z")
        assertEquals("4:05", countdownClock(now, now.plusSeconds(245)))
        assertEquals("1:02:03", countdownClock(now, now.plusSeconds(3723)))
        assertEquals("0:01", countdownClock(now, now.plusMillis(200)))
        assertEquals("0:00", countdownClock(now, now.minusSeconds(5)))
    }

    @Test
    fun theFirstAdsShowLonger() {
        assertEquals(listOf(10_000L, 7_000L, 5_000L, 5_000L), (0..3).map(::adTurnMs))
    }
}
