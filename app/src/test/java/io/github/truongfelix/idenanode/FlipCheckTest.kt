package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class FlipCheckTest {
    private val w = 480
    private val h = 360

    private fun gray(v: Int) = v.coerceIn(0, 255).let { (0xff shl 24) or (it shl 16) or (it shl 8) or it }

    private fun look(level: (Int, Int) -> Int) = pictureLook(IntArray(w * h) { gray(level(it % w, it / w)) }, w, h)

    /** An ordinary picture: light from dark to bright across it, with a grain. */
    private fun photo(seed: Int = 1): PictureLook {
        val random = Random(seed)
        return look { x, y -> 40 + x * 150 / w + y * 40 / h + random.nextInt(-10, 10) }
    }

    @Test
    fun anOrdinaryPhotoIsNotCommentedOn() = assertNull(lightIssue(photo()))

    @Test
    fun aNightPhotoWithALampAndAnObjectOnAWhiteTablePass() {
        assertNull(lightIssue(look { x, y -> if (x in 200..260 && y in 100..160) 220 else 12 }))
        assertNull(lightIssue(look { x, y -> if (x in 200..260 && y in 100..160) 60 else 250 }))
    }

    @Test
    fun aPictureWithoutLightOrContrastIsNamed() {
        val random = Random(3)
        assertEquals(FlipIssueKind.Dark, lightIssue(look { _, _ -> 10 + random.nextInt(20) }))
        assertEquals(FlipIssueKind.Bright, lightIssue(look { _, _ -> 240 + random.nextInt(15) }))
        assertEquals(FlipIssueKind.Blank, lightIssue(look { _, _ -> 128 + random.nextInt(6) }))
        // A few stray pixels do not hide it.
        assertEquals(FlipIssueKind.Dark, lightIssue(look { x, y -> if (y == 0 && x < 300) 255 else 10 }))
    }

    @Test
    fun theSamePhotoTwiceIsFoundButNotTwoPhotosOfOneScene() {
        assertTrue("another grain, as after another JPEG", looksSame(photo(1), photo(2)))
        // The same place, with an object the size of a cup come into it.
        val random = Random(4)
        val moved = look { x, y -> if (x in 300..345 && y in 200..245) 20 else 40 + x * 150 / w + y * 40 / h + random.nextInt(-10, 10) }
        assertFalse(looksSame(photo(), moved))
    }

    @Test
    fun aPictureWithFewPixelsInItsFrameIsTooSmall() {
        assertFalse(isTooSmall(4000, 3000, FrameEdit()))
        assertFalse("a cut 4 times smaller of a photo", isTooSmall(ORIGINAL_MAX_SIDE, 960, FrameEdit(zoom = MAX_FRAME_ZOOM)))
        assertFalse("as small as is still clear", isTooSmall(160, 120, FrameEdit()))
        assertTrue(isTooSmall(100, 100, FrameEdit()))
        assertTrue("clear whole, not zoomed", isTooSmall(320, 240, FrameEdit(zoom = 3f)))
        assertTrue("a tall one is cut to its width", isTooSmall(130, 800, FrameEdit()))
        assertTrue("turned", isTooSmall(800, 130, FrameEdit(turns = 1)))
        assertFalse("not read", isTooSmall(-1, -1, FrameEdit()))
    }

    @Test
    fun issuesNameTheirPicturesAndSkipTheAntiAiOne() {
        val dark = look { _, _ -> 5 }
        assertEquals(emptyList<FlipIssue>(), flipIssues(listOf(photo(), null, null, null), List(4) { false }))
        assertEquals(
            listOf(FlipIssue(FlipIssueKind.Same, listOf(0, 3)), FlipIssue(FlipIssueKind.Dark, listOf(2)), FlipIssue(FlipIssueKind.Small, listOf(3))),
            flipIssues(listOf(photo(1), null, dark, photo(2)), listOf(false, true, false, true)),
        )
        assertEquals("two dark ones are only dark", 2, flipIssues(listOf(dark, dark, null, null), List(4) { false }).size)
        assertEquals("Pictures 1 and 4 look the same.", FlipIssue(FlipIssueKind.Same, listOf(0, 3)).text())
    }
}
