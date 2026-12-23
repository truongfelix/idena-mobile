package io.github.truongfelix.idenanode

import kotlin.math.abs
import kotlin.math.hypot

/*
 * What the phone can tell of a flip's pictures before it is sent, by measuring them: the same picture used twice, one
 * very dark, very bright or nearly blank, one too small for its frame. Advice only: it never holds a flip. The limits
 * are far from a normal photo (a night photo with a lamp, an object on a white table pass). Free of Android.
 */

/** What may be wrong with a picture. */
enum class FlipIssueKind { Same, Dark, Bright, Blank, Small }

/** [kind] found in the pictures at [slots] (two for [FlipIssueKind.Same]). */
data class FlipIssue(val kind: FlipIssueKind, val slots: List<Int>) {
    fun text(): String = when (kind) {
        FlipIssueKind.Same -> t(R.string.flip_check_same, slots[0] + 1, slots[1] + 1)
        FlipIssueKind.Dark -> t(R.string.flip_check_dark, slots[0] + 1)
        FlipIssueKind.Bright -> t(R.string.flip_check_bright, slots[0] + 1)
        FlipIssueKind.Blank -> t(R.string.flip_check_blank, slots[0] + 1)
        FlipIssueKind.Small -> t(R.string.flip_check_small, slots[0] + 1)
    }
}

private const val GRID_COLUMNS = 16
private const val GRID_ROWS = 12

/** All but 1 % of a very dark picture is below this grey level; of a very bright one, above the other. */
private const val DARK_BELOW = 45
private const val BRIGHT_ABOVE = 230

/** The grey levels of a nearly blank picture (but for 1 % at each end) are this close. */
private const val BLANK_RANGE = 14

/** Two pictures are the same when no colour of any of their [GRID_COLUMNS] x [GRID_ROWS] parts differs by more. */
private const val SAME_DIFFERENCE = 6

/** The part of an original seen in its frame, in its own pixels: smaller is blurred (a flip is sent at 240 x 180). */
private const val SMALL_WIDTH = 160
private const val SMALL_HEIGHT = 120

/** A picture as the checks see it: the mean colours of its parts, and its darkest and brightest grey (1 % left out). */
class PictureLook(val parts: IntArray, val low: Int, val high: Int)

/** The [PictureLook] of [pixels] (ARGB, [width] x [height]). */
fun pictureLook(pixels: IntArray, width: Int, height: Int): PictureLook {
    val sums = LongArray(GRID_COLUMNS * GRID_ROWS * 3)
    val counts = IntArray(GRID_COLUMNS * GRID_ROWS)
    for (y in 0 until height) for (x in 0 until width) {
        val c = pixels[y * width + x]
        val part = (y * GRID_ROWS / height) * GRID_COLUMNS + x * GRID_COLUMNS / width
        sums[part * 3] += ((c shr 16) and 0xff).toLong()
        sums[part * 3 + 1] += ((c shr 8) and 0xff).toLong()
        sums[part * 3 + 2] += (c and 0xff).toLong()
        counts[part]++
    }
    val levels = IntArray(256)
    for (g in grayLevels(pixels)) levels[g]++
    // The level with 1 % of the pixels at or beyond it, from each end.
    val rank = pixels.size / 100
    fun levelAt(order: IntProgression): Int {
        var seen = 0
        for (level in order) {
            seen += levels[level]
            if (seen > rank) return level
        }
        return order.last
    }
    return PictureLook(IntArray(sums.size) { (sums[it] / counts[it / 3].coerceAtLeast(1)).toInt() }, levelAt(0..255), levelAt(255 downTo 0))
}

/** Whether [a] and [b] look the same: a photo chosen twice, but not two photos in which something moved. */
fun looksSame(a: PictureLook, b: PictureLook): Boolean = a.parts.indices.all { abs(a.parts[it] - b.parts[it]) <= SAME_DIFFERENCE }

/** What the light of [look] says, if anything: only the worst. */
fun lightIssue(look: PictureLook): FlipIssueKind? = when {
    look.high < DARK_BELOW -> FlipIssueKind.Dark
    look.low > BRIGHT_ABOVE -> FlipIssueKind.Bright
    look.high - look.low < BLANK_RANGE -> FlipIssueKind.Blank
    else -> null
}

/** Whether what [edit] shows of an original of [width] x [height] has too few pixels for the frame. */
fun isTooSmall(width: Int, height: Int, edit: FrameEdit): Boolean {
    if (width <= 0 || height <= 0) return false
    val map = frameTransform(width, height, WORK_WIDTH.toFloat(), WORK_HEIGHT.toFloat(), edit)
    val seenWidth = WORK_WIDTH / hypot(map.a, map.c)
    val seenHeight = WORK_HEIGHT / hypot(map.b, map.d)
    return seenWidth < SMALL_WIDTH - 0.5f || seenHeight < SMALL_HEIGHT - 0.5f
}

/**
 * What to say of a flip's own pictures, by frame: [looks] (null for the anti-AI picture and for an empty frame) and
 * whether each is [tooSmall]. Two pictures without light are not said to be the same, too.
 */
fun flipIssues(looks: List<PictureLook?>, tooSmall: List<Boolean>): List<FlipIssue> {
    val light = looks.map { look -> look?.let { lightIssue(it) } }
    val issues = mutableListOf<FlipIssue>()
    for (i in looks.indices) for (j in i + 1 until looks.size) {
        val a = looks[i] ?: continue
        val b = looks[j] ?: continue
        if ((light[i] == null || light[j] == null) && looksSame(a, b)) issues += FlipIssue(FlipIssueKind.Same, listOf(i, j))
    }
    looks.indices.forEach { i ->
        light[i]?.let { issues += FlipIssue(it, listOf(i)) }
        if (looks[i] != null && tooSmall.getOrElse(i) { false }) issues += FlipIssue(FlipIssueKind.Small, listOf(i))
    }
    return issues
}
