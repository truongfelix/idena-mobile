package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PracticeResultsTest {
    private fun flip(hash: String, answer: Choice = Choice.Left, reason: Int = 0) =
        PracticeFlip(Flip(hash, List(4) { ByteArray(1) }, listOf(0, 1, 2, 3), listOf(3, 2, 1, 0), listOf(Keyword("ice", ""))), answer, reason)

    /** As the bundled long session: nine flips, four of them to report, three reports allowed. */
    private val long = (1..5).map { flip("good$it") } + (1..4).map { flip("bad$it", reason = it) }

    private fun solved() = long.fold(Answers(long.size)) { a, f -> a.choose(f.flip.hash, f.answer) }

    private fun approveGood(answers: Answers) = (1..5).fold(answers) { a, i -> a.approve("good$i") }

    @Test
    fun theShortSessionJudgesTheStoriesOnly() {
        val flips = listOf(flip("a"), flip("b", Choice.Right), flip("c"))
        val results = practiceResults(flips, Answers(3).choose("a", Choice.Left).choose("b", Choice.Left), withKeywords = false)
        assertEquals(listOf(StoryResult.Right, StoryResult.Wrong, StoryResult.NotSolved), results.map { it.story })
        assertTrue(results.all { it.check == null })
        assertEquals(listOf(false, true, true), results.map { it.toReview })
        assertEquals(listOf(1, 2, 3), results.map { it.number })
    }

    @Test
    fun aPerfectPracticeHasNothingToReview() {
        // Three reports for four flips to report: the fourth is no mistake, even approved.
        val answers = approveGood(solved()).report("bad1").report("bad2").report("bad3").approve("bad4").toggleBest("good1")
        val results = practiceResults(long, answers, withKeywords = true)
        assertEquals(CheckResult.NoReportLeft, results.last().check)
        assertEquals(0, results.count { it.toReview })
        assertEquals(listOf(1), results.filter { it.best }.map { it.number })
        assertTrue("the stories of a flip to report do not count", results.takeLast(4).all { it.story == null })
    }

    @Test
    fun aReportSpentOnAGoodFlipMakesTheOthersMissed() {
        val results = practiceResults(long, solved().report("good1").report("bad1").report("bad2"), withKeywords = true)
        assertEquals(CheckResult.ShouldApprove, results.first().check)
        assertEquals(CheckResult.NotChecked, results[1].check)
        assertEquals(listOf(CheckResult.Reported, CheckResult.Reported, CheckResult.ShouldReport, CheckResult.ShouldReport), results.takeLast(4).map { it.check })
    }

    @Test
    fun aFlipNotReportedWhileReportsAreLeftIsMissed() {
        val results = practiceResults(long, approveGood(solved()).report("bad1").report("bad2"), withKeywords = true)
        assertEquals(2, results.count { it.toReview })
        assertFalse(results.first().toReview)
    }

    @Test
    fun theTimeLeftIsSaidOnceForTheLastMinuteAndTheLastSeconds() {
        assertNull(timeMilestone(61))
        assertEquals(setOf(60), (21L..60L).map { timeMilestone(it) }.toSet())
        assertEquals(setOf(20), (1L..20L).map { timeMilestone(it) }.toSet())
        assertNull(timeMilestone(0))
    }

    @Test
    fun aStoryIsNamedByItsSideOnly() {
        assertEquals("Left story", storyName(Choice.Left))
        assertEquals("Right story", storyName(Choice.Right))
        assertNull(storyName(Choice.None))
    }
}
