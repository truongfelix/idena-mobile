package io.github.truongfelix.idenanode

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

/** A practice flip: the flip, its right story and why it should be reported (0: a good flip). */
class PracticeFlip(val flip: Flip, val answer: Choice, val reportReason: Int)

/**
 * The flips of a practice validation: the sample validation of the Idena web app (6 short-session and
 * 9 long-session flips with their right answers), bundled in `assets/practice-flips.json`. Each practice
 * shuffles the flips and swaps their left and right stories at random.
 */
class Practice(val short: List<PracticeFlip>, val long: List<PracticeFlip>) {
    companion object {
        fun load(context: Context, random: Random = Random.Default): Practice {
            val json = JSONObject(context.assets.open("practice-flips.json").bufferedReader().use { it.readText() })
            val translate = keywordTranslator(context)
            fun flips(name: String): List<PracticeFlip> {
                val array = json.getJSONArray(name)
                return (0 until array.length()).map { flip(array.getJSONObject(it), random, translate) }.shuffled(random)
            }
            return Practice(flips("short"), flips("long"))
        }

        private fun flip(json: JSONObject, random: Random, translate: (Keyword) -> Keyword): PracticeFlip {
            val images = json.getJSONArray("images")
            val orders = json.getJSONArray("orders")
            val keywords = json.getJSONArray("keywords")
            val first = ints(orders.getJSONArray(0))
            val second = ints(orders.getJSONArray(1))
            val firstIsRight = json.getInt("answer") == 1
            val swap = random.nextBoolean()
            val flip = Flip(
                hash = json.getString("hash"),
                images = (0 until images.length()).map { Base64.decode(images.getString(it), Base64.DEFAULT) },
                leftOrder = if (swap) second else first,
                rightOrder = if (swap) first else second,
                keywords = (0 until keywords.length()).map {
                    val keyword = keywords.getJSONObject(it)
                    translate(Keyword(keyword.getString("name"), keyword.optString("desc")))
                },
            )
            val answer = if (firstIsRight != swap) Choice.Left else Choice.Right
            return PracticeFlip(flip, answer, json.getInt("reportReason"))
        }

        private fun ints(array: JSONArray) = (0 until array.length()).map { array.getInt(it) }
    }
}

/** What the validator made of a flip's stories. */
enum class StoryResult { Right, Wrong, NotSolved }

/** What the validator made of a flip's keywords. [NoReportLeft]: to report, but the reports went to other flips to report. */
enum class CheckResult { Approved, Reported, ShouldApprove, ShouldReport, NoReportLeft, NotChecked }

/**
 * A flip of a finished practice session: its place in it ([number]), the story chosen, and how it was judged. [story] is
 * null for a flip to report, whose stories do not count, as in the validation; [check] is null in the short session.
 */
class FlipResult(val number: Int, val practice: PracticeFlip, val choice: Choice, val story: StoryResult?, val check: CheckResult?, val best: Boolean) {
    /** Whether something was missed. A flip that could not be reported any more was not. */
    val toReview: Boolean
        get() = story == StoryResult.Wrong || story == StoryResult.NotSolved ||
            check == CheckResult.ShouldApprove || check == CheckResult.ShouldReport || check == CheckResult.NotChecked
}

/** The [answers] of a practice session judged flip by flip, in its order; the long session's also [withKeywords]. */
fun practiceResults(flips: List<PracticeFlip>, answers: Answers, withKeywords: Boolean): List<FlipResult> {
    // The sample has more flips to report than a session allows reports: the last one is no mistake.
    val allReportsRight = answers.reportsLeft <= 0 &&
        flips.none { it.reportReason == 0 && answers.relevance(it.flip.hash) == Relevance.Reported }
    return flips.mapIndexed { i, it ->
        val hash = it.flip.hash
        val toReport = withKeywords && it.reportReason != 0
        val relevance = answers.relevance(hash)
        val story = when {
            toReport -> null
            answers.choice(hash) == it.answer -> StoryResult.Right
            answers.choice(hash) == Choice.None -> StoryResult.NotSolved
            else -> StoryResult.Wrong
        }
        val check = when {
            !withKeywords -> null
            toReport && relevance == Relevance.Reported -> CheckResult.Reported
            toReport && allReportsRight -> CheckResult.NoReportLeft
            toReport -> CheckResult.ShouldReport
            relevance == Relevance.Reported -> CheckResult.ShouldApprove
            relevance == Relevance.None -> CheckResult.NotChecked
            else -> CheckResult.Approved
        }
        FlipResult(i + 1, it, answers.choice(hash), story, check, best = withKeywords && answers.best == hash)
    }
}

/** Why a flip should be reported, as the Idena web app explains it (idena-web GetReasonDesc). */
fun reportReasonText(reason: Int): String = when (reason) {
    1 -> t(R.string.flip_reason_keywords)
    2 -> t(R.string.flip_reason_order)
    3 -> t(R.string.flip_reason_enumerated)
    4 -> t(R.string.flip_reason_text)
    5 -> t(R.string.flip_reason_inappropriate)
    6 -> t(R.string.flip_reason_unrelated)
    7 -> t(R.string.flip_reason_waking_up)
    8 -> t(R.string.flip_reason_thumbs)
    9 -> t(R.string.flip_reason_inserted)
    else -> t(R.string.flip_reason_good)
}
