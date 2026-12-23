package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The automatic submit is held back for a session nobody answered, where that cannot cost the identity more; never else. */
class BlankSessionTest {
    private val states = listOf("Undefined", "Invite", "Candidate", "Newbie", "Verified", "Human", "Suspended", "Zombie", "Killed", "", "Other", null)
    private val here = Flip("here", List(4) { ByteArray(1) }, listOf(0, 1, 2, 3), listOf(3, 2, 1, 0), emptyList())
    private val away = Flip.loading("away")
    private val none = Answers(2)

    @Test
    fun theRuleOfEachState() {
        for (state in states) {
            assertEquals("short, $state", if (state in setOf("Verified", "Human", "Suspended")) BlankRule.Hold else BlankRule.Send, blankRule(short = true, state))
            assertEquals("long, $state", if (state in setOf("Verified", "Suspended")) BlankRule.Hold else BlankRule.Send, blankRule(short = false, state))
        }
        assertEquals("blank long answers save a Zombie", BlankRule.Send, blankRule(short = false, "Zombie"))
    }

    @Test
    fun onlyASessionNobodyAnsweredIsHeldBack() {
        val lists = listOf(emptyList(), listOf(away), listOf(away, here), listOf(here), listOf(here, here))
        val given = listOf(
            none,
            none.choose("here", Choice.Left),
            none.choose("here", Choice.Right),
            // A flip no longer shown (an extra one took its place) was answered all the same.
            none.choose("gone", Choice.Left),
            none.approve("here"),
            none.report("here"),
            Answers(3).report("here"),
            none.toggleBest("here"),
            none.withKept(KeptSession(mapOf("here" to Choice.Left)), setOf("here")),
        )
        for (rule in listOf(BlankRule.Hold, BlankRule.Send, null)) for (flips in lists) for (answers in given) {
            val untouched = answers == none
            val expected = rule == BlankRule.Hold && flips.isNotEmpty() && untouched
            assertEquals("$rule ${flips.map { it.hash }} $answers", expected, holdsBack(rule, flips, answers))
        }
    }

    @Test
    fun aBlankSessionWaitsAMomentButNotIntoItsEnd() {
        assertEquals(12_000L, blankWaitUntil(now = 10_000, endsAt = 20_000))
        assertEquals("three seconds stay for the node", 17_000L, blankWaitUntil(now = 16_000, endsAt = 20_000))
        assertTrue("no wait at the very end", blankWaitUntil(now = 18_000, endsAt = 20_000) < 18_000)
    }

    @Test
    fun aStoryAskedAsNoneIsNoAnswer() {
        assertTrue(isBlank(listOf(here), none.choose("here", Choice.None)))
    }

    @Test
    fun flipsThatDidNotLoadAreNoAnswer() {
        assertTrue(isBlank(listOf(away), none))
        assertTrue(holdsBack(BlankRule.Hold, listOf(away, away), none))
        assertFalse("sent as ever where holding cannot help", holdsBack(BlankRule.Send, listOf(away), none))
        assertFalse("answered before, its flip loading again", holdsBack(BlankRule.Hold, listOf(away), none.choose("away", Choice.Left)))
        assertFalse(isBlank(emptyList(), none))
    }

    @Test
    fun theEndSaysNobodyAnswered() {
        assertEquals(emptyList<Int>(), notSentLines(SentReport.All, shortBlank = true, longBlank = true))
        assertEquals(listOf(R.string.validation_blank_both), notSentLines(SentReport.NoneSent, shortBlank = true, longBlank = true))
        assertEquals(listOf(R.string.validation_none_sent), notSentLines(SentReport.NoneSent, shortBlank = false, longBlank = false))
        assertEquals(listOf(R.string.validation_blank_short, R.string.validation_no_long_sent), notSentLines(SentReport.NoneSent, shortBlank = true, longBlank = false))
        assertEquals(listOf(R.string.validation_blank_long), notSentLines(SentReport.LongMissing, shortBlank = true, longBlank = true))
        assertEquals(listOf(R.string.validation_no_short_sent), notSentLines(SentReport.ShortMissing, shortBlank = false, longBlank = true))
    }

    @Test
    fun onlyBlankAnswersOfThisPhoneAreSaidBlank() {
        val hashes = listOf("here", "away")
        val blank = shortSessionAnswers(hashes, none)
        assertTrue(blankWasSent(blank, null, firstTry = true))
        assertTrue(blankWasSent(blank, null, firstTry = false))
        assertTrue("the first try arrived, its answer was lost", blankWasSent(blank, "tx already exists", firstTry = false))
        assertFalse("others were there before", blankWasSent(blank, "tx already exists", firstTry = true))
        for (firstTry in listOf(true, false)) {
            assertFalse(blankWasSent(blank, "duplicated tx", firstTry))
            assertFalse(blankWasSent(blank, "timeout", firstTry))
            assertFalse("one story", blankWasSent(shortSessionAnswers(hashes, none.choose("away", Choice.Left)), null, firstTry))
            assertFalse("a mark alone", blankWasSent(longSessionAnswers(hashes, Answers(3).report("here")), null, firstTry))
        }
    }

    @Test
    fun onlyAnswersTakenAfterTheEndAreLate() {
        val end = java.time.Instant.parse("2027-01-10T13:32:00Z")
        assertFalse(takenLate(null, end, end))
        assertTrue(takenLate(null, end.plusSeconds(1), end))
        assertFalse("there before, in time perhaps", takenLate("tx already exists", end.plusSeconds(1), end))
        assertFalse(takenLate("timeout", end.plusSeconds(1), end))
    }

    @Test
    fun theEndSaysWhatWentBlank() {
        assertEquals(emptyList<Int>(), blankSentLines(short = false, long = false))
        assertEquals(listOf(R.string.validation_blank_sent_short), blankSentLines(short = true, long = false))
        assertEquals(listOf(R.string.validation_blank_sent_long), blankSentLines(short = false, long = true))
        assertEquals(listOf(R.string.validation_blank_sent_both), blankSentLines(short = true, long = true))
    }
}
