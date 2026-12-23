package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FlipStoryTest {
    private fun draft(vararg filled: Int, antiAi: Int = 1) =
        FlipDraft(0, listOf(1, 2), frames = List(FLIP_FRAMES) { if (it in filled) "$it".toByteArray() else null }, adversarial = antiAi, notes = listOf("a", "", "b", "c"))

    @Test
    fun severalPicturesFillTheEmptyStoryFramesInOrder() {
        assertEquals(listOf(0, 2, 3), slotsForPictures(draft(), 2, 3))
        assertEquals("the anti-AI frame and the filled ones are left alone", listOf(0, 3), slotsForPictures(draft(2), 0, 4))
        assertEquals(emptyList<Int>(), slotsForPictures(draft(0, 2, 3), 0, 2))
        assertEquals(emptyList<Int>(), slotsForPictures(draft(), 0, 0))
    }

    @Test
    fun onePictureGoesToTheFrameChosen() {
        assertEquals(listOf(3), slotsForPictures(draft(), 3, 1))
        assertEquals("in place of its picture", listOf(2), slotsForPictures(draft(2), 2, 1))
        assertEquals("never in the anti-AI frame", listOf(0), slotsForPictures(draft(), 1, 1))
    }

    @Test
    fun eachPictureHasItsPartOfTheStory() {
        val three = draft()
        assertEquals(listOf(R.string.flip_plan_begin, R.string.flip_plan_happens, R.string.flip_plan_end), three.storySlots.map { storyPart(three, it) })
        val four = three.copy(ownPicture = true)
        assertEquals(listOf(R.string.flip_plan_begin, R.string.flip_plan_happens, R.string.flip_plan_then, R.string.flip_plan_end), four.storySlots.map { storyPart(four, it) })
    }

    @Test
    fun aPictureRemovedLeavesTheOthersAndItsNote() {
        val before = draft(0, 1, 2, 3).withPicture(2, "f".toByteArray(), "o".toByteArray(), FrameEdit(zoom = 2f)).withNoise(2, NoiseEffects(), 1L)
        val after = before.withoutPicture(2)
        assertNull(after.frames[2])
        assertNull(after.originals[2])
        assertNull(after.noise[2])
        assertEquals(FrameEdit(), after.edits[2])
        assertEquals("b", after.notes[2])
        assertSame(before.frames[3], after.frames[3])
    }

    @Test
    fun aMoveTakesTheNoteAndTheAntiAiMark() {
        val before = draft(0, 2).copy(shuffled = listOf(1, 0, 2, 3))
        val after = before.withMoved(1, 1)
        assertEquals(2, after.adversarial)
        assertSame(before.frames[2], after.frames[1])
        assertEquals(listOf("a", "b", "", "c"), after.notes)
        assertNull("the order is of the old places", after.shuffled)
        assertSame("past the end", before, before.withMoved(3, 1))
    }

    @Test
    fun aStepOpensOnlyWithWhatItNeeds() {
        val started = draft(0)
        val done = draft(0, 1, 2, 3)
        assertTrue(canOpenStep(FlipStep.Submit, FlipStep.Words, started))
        assertTrue(canOpenStep(FlipStep.Words, FlipStep.Frames, started))
        assertFalse(canOpenStep(FlipStep.Frames, FlipStep.Shuffle, started))
        assertTrue(canOpenStep(FlipStep.Frames, FlipStep.Shuffle, done))
        // The submission only from the shuffle, whose pictures are protected, with an order that breaks the story.
        assertFalse(canOpenStep(FlipStep.Frames, FlipStep.Submit, done.copy(shuffled = listOf(3, 2, 1, 0))))
        assertFalse(canOpenStep(FlipStep.Shuffle, FlipStep.Submit, done.copy(shuffled = STORY_ORDER)))
        assertTrue(canOpenStep(FlipStep.Shuffle, FlipStep.Submit, done.copy(shuffled = listOf(3, 2, 1, 0))))
        assertFalse(canOpenStep(FlipStep.Frames, FlipStep.Frames, done))
    }

    @Test
    fun aDraftSaysHowFarItIs() {
        assertEquals("1 of 3 pictures", draft(0, 1).glance().text())
        assertEquals("Pictures ready", draft(0, 2, 3).glance().text())
        assertEquals("3 of 4 pictures", draft(0, 2, 3).copy(ownPicture = true).glance().text())
        assertEquals("Story planned", draft().glance().text())
        assertNull(FlipDraft(0, listOf(1, 2)).glance().text())
    }

    @Test
    fun noStepAfterThePicturesOpensWhileOneIsPrepared() {
        val done = draft(0, 1, 2, 3).copy(shuffled = listOf(3, 2, 1, 0))
        FlipStep.entries.forEach { now ->
            assertFalse(canOpenStep(now, FlipStep.Shuffle, done, preparing = true))
            assertFalse(canOpenStep(now, FlipStep.Submit, done, preparing = true))
        }
        assertTrue(canOpenStep(FlipStep.Frames, FlipStep.Words, done, preparing = true))
        assertTrue(canOpenStep(FlipStep.Words, FlipStep.Frames, done, preparing = true))
    }

    @Test
    fun whatTheCameraWasOpenedForIsKeptWithItsWords() {
        val ask = PictureAsk(7, listOf(12, 3040), 2)
        assertEquals(ask, PictureAsk.of(ask.saved()))
        listOf(null, "", "7;2", "7;4;12-3040", "7;2;x").forEach { assertNull(PictureAsk.of(it)) }
    }
}
