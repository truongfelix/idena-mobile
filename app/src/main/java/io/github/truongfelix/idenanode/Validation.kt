package io.github.truongfelix.idenanode

import java.time.Duration
import java.time.Instant

/*
 * The real validation ceremony, as the Idena desktop app runs it (renderer/screens/validation), without
 * the screens: when each session ends and when answers are sent, which short-session flips are shown,
 * and the answers the node expects.
 */

/** A flip hash of the node (flip_shortHashes, flip_longHashes). */
data class FlipHash(val hash: String, val ready: Boolean, val extra: Boolean)

/** The times of a ceremony: it starts at [start]; the long session follows the short one. */
data class CeremonyTimes(val start: Instant, val shortSessionSeconds: Double, val longSessionSeconds: Double) {
    val shortEnd: Instant = start + seconds(shortSessionSeconds)
    val longEnd: Instant = shortEnd + seconds(longSessionSeconds)

    /** Answers go 10 s before a session ends, as in the desktop app: the node needs them in time. */
    val shortSubmit: Instant = shortEnd - SUBMIT_MARGIN
    val longSubmit: Instant = longEnd - SUBMIT_MARGIN

    /** From 35 s into the short session, extra flips replace the flips that did not load. */
    val extraFlipsFrom: Instant = start + Duration.ofSeconds(35)

    companion object {
        val SUBMIT_MARGIN: Duration = Duration.ofSeconds(10)
        private fun seconds(value: Double): Duration = Duration.ofMillis((value * 1000).toLong())
    }
}

/**
 * The extra flips that replace the regular flips that did not load, from 35 s into the short session as
 * in the desktop app: each regular flip not loaded and not replaced yet gets the next loaded extra flip
 * not used yet. A replacement is kept for the rest of the session, also if the regular flip loads later:
 * the validator may have answered the extra flip already.
 */
fun replaceWithExtras(hashes: List<FlipHash>, loaded: Set<String>, replaced: Map<String, String>): Map<String, String> {
    val extras = hashes.filter { it.extra && it.hash in loaded && it.hash !in replaced.values }.map { it.hash }.iterator()
    val result = replaced.toMutableMap()
    for (hash in hashes.filter { !it.extra }.map { it.hash }) {
        if (hash !in loaded && hash !in result && extras.hasNext()) result[hash] = extras.next()
    }
    return result
}

/** The short-session flips to show: the regular (not extra) flips in the node's order, as [replaced]. */
fun shortSessionFlips(hashes: List<FlipHash>, replaced: Map<String, String>): List<String> =
    hashes.filter { !it.extra }.map { replaced[it.hash] ?: it.hash }

/** An answer as flip_submitShortAnswers and flip_submitLongAnswers take it. */
data class SubmittedAnswer(val hash: String, val answer: Int, val grade: Int)

/**
 * The short-session answers: the story of every short-session flip, extra flips included (0 if none),
 * as the desktop app sends them: an answer stays even if its flip is no longer shown.
 */
fun shortSessionAnswers(hashes: List<String>, answers: Answers): List<SubmittedAnswer> =
    hashes.map { SubmittedAnswer(it, answers.choice(it).value, 0) }

/** The long-session answers: the story and the keyword check of every long-session flip. */
fun longSessionAnswers(hashes: List<String>, answers: Answers): List<SubmittedAnswer> =
    hashes.map { SubmittedAnswer(it, answers.choice(it).value, answers.grade(it)) }

/** The keywords of a flip from their indexes (flip_words) in the node's keyword list. */
fun keywordsOf(indexes: List<Int>, all: List<Keyword>): List<Keyword> = indexes.mapNotNull { all.getOrNull(it) }

/** An error that means the answers are already with the node (a second submit of the same answers). */
fun isAlreadySent(error: String?): Boolean = error?.contains("already exists") == true

/**
 * An error that means answers of this kind from the identity are already in a block (`duplicated tx`) or wait in
 * the node's pool (`multiple ceremony transaction`): sent before by this phone, whose answer from the node was
 * lost, or by another app with the same key. No retry changes it (the desktop's rule, idena-desktop #158).
 */
fun isSentBefore(error: String?): Boolean =
    error != null && ("duplicated tx" in error || "multiple ceremony transaction" in error)

/**
 * What becomes of a session nobody answered when its time is up: nothing is sent ([Hold]), or the blank answers go
 * ([Send]). The screen says which before it happens.
 */
enum class BlankRule { Hold, Send }

/**
 * The rule for an identity in [state] (dna_identity), from what the network makes of blank answers and of none
 * (determineNewIdentityState of core/ceremony/ceremony.go, missed: no short or no long answers in a block):
 * - Verified and Suspended: blank answers kill the identity, a missed validation makes it Suspended or Zombie.
 * - Human: Suspended either way; a blank short session also lowers the score for ten validations. After good short
 *   answers, a blank long session still counts them and pays the flips, which a missed validation does not.
 * - Zombie: blank long answers after good short ones make it Verified, a missed validation kills it.
 * - Candidate and Newbie: killed either way, but for the rare session with hardly a qualified flip, which only answers
 *   sent can pass; a Newbie's flips are not paid when it missed the validation.
 * Blank answers go as ever wherever holding them back cannot help, and while the state is not known.
 */
fun blankRule(short: Boolean, state: String?): BlankRule = when (state) {
    "Verified", "Suspended" -> BlankRule.Hold
    "Human" -> if (short) BlankRule.Hold else BlankRule.Send
    else -> BlankRule.Send
}

/**
 * Whether nobody answered the session: no flip has a story or a mark. So is one whose flips did not load on this phone:
 * they mostly did for the others, and blank answers then count as wrong ones, not as flips that never were.
 */
fun isBlank(flips: List<Flip>, answers: Answers): Boolean =
    flips.isNotEmpty() && answers.choiceByHash.none { it.value != Choice.None } && answers.relevanceByHash.none { it.value != Relevance.None }

/** Whether the automatic submit is held back: only for a session nobody answered, under [BlankRule.Hold]. */
fun holdsBack(rule: BlankRule?, flips: List<Flip>, answers: Answers): Boolean = rule == BlankRule.Hold && isBlank(flips, answers)

/**
 * Until when a blank session whose time is up waits for what may change its fate: the identity's state and the answers
 * kept, not read yet just after the screen opened. Two seconds from [now], and never into the last three before
 * [endsAt], which the node needs. A session with an answer never waits.
 */
fun blankWaitUntil(now: Long, endsAt: Long): Long = minOf(now + 2_000, endsAt - 3_000)

/**
 * Whether the [answers] the node has are blank ones of this phone: these hold no story and no mark, and the node took
 * them ([error] null), or has them from an earlier try of this send ([firstTry] false). Refused at the first try as
 * already there, others came before them, and nothing is said of those.
 */
fun blankWasSent(answers: List<SubmittedAnswer>, error: String?, firstTry: Boolean): Boolean =
    answers.none { it.answer != Choice.None.value || it.grade != 0 } && (error == null || isAlreadySent(error) && !firstTry)

/**
 * Whether the node said it took answers ([error] null) only after their session's end: a node behind the network still
 * takes them, the network may not; one slow to answer may have taken them in time. Those it had already came before, in time perhaps.
 */
fun takenLate(error: String?, now: Instant, sessionEnd: Instant): Boolean = error == null && now.isAfter(sessionEnd)

/** What the end says of the sessions sent blank ([blankWasSent]); nothing for a person who answered. */
fun blankSentLines(short: Boolean, long: Boolean): List<Int> = when {
    short && long -> listOf(R.string.validation_blank_sent_both)
    short -> listOf(R.string.validation_blank_sent_short)
    long -> listOf(R.string.validation_blank_sent_long)
    else -> emptyList()
}

/** What may keep the ceremony from working on this phone: the worst one is said ([ceremonyWarning]). */
enum class CeremonyWarning { WrongClock, NoPeers, Syncing }

/** What to warn of from the node's bcn_syncing and its number of peers; null when all is well. Without peers the node says it syncs, too. */
fun ceremonyWarning(wrongTime: Boolean, syncing: Boolean, peers: Int): CeremonyWarning? = when {
    wrongTime -> CeremonyWarning.WrongClock
    peers == 0 -> CeremonyWarning.NoPeers
    syncing -> CeremonyWarning.Syncing
    else -> null
}

/** What the end of the validation says was sent: from this phone's own notes, or from the blocks. */
enum class SentReport { All, ShortMissing, LongMissing, NoneSent }

/**
 * The answers of both sessions are sent when this phone noted it, or once they are in blocks ([answersInBlocks]),
 * whichever app sent them. A session this phone has no note of may still have been sent by another app with the same key.
 */
fun sentReport(shortSent: Boolean, longSent: Boolean, inBlocks: Boolean): SentReport = when {
    inBlocks || shortSent && longSent -> SentReport.All
    longSent -> SentReport.ShortMissing
    shortSent -> SentReport.LongMissing
    else -> SentReport.NoneSent
}

/** What the end says of the sessions not sent: nobody answered them ([shortBlank], [longBlank]), or this phone has no record. */
fun notSentLines(report: SentReport, shortBlank: Boolean, longBlank: Boolean): List<Int> {
    val short = if (shortBlank) R.string.validation_blank_short else R.string.validation_no_short_sent
    val long = if (longBlank) R.string.validation_blank_long else R.string.validation_no_long_sent
    return when (report) {
        SentReport.All -> emptyList()
        SentReport.ShortMissing -> listOf(short)
        SentReport.LongMissing -> listOf(long)
        SentReport.NoneSent -> when {
            shortBlank && longBlank -> listOf(R.string.validation_blank_both)
            shortBlank || longBlank -> listOf(short, long)
            else -> listOf(R.string.validation_none_sent)
        }
    }
}

/**
 * Whether the answers are in blocks: the long answers, and the short answers the node reveals once the
 * long ones are sent (their hash went in the short session). Until then the node must run; after, the
 * app may close. [txs] are the identity's transactions in blocks (bcn_transactions): type and epoch.
 */
fun answersInBlocks(txs: List<Pair<String, Int>>, epoch: Int): Boolean =
    listOf("submitShortAnswers", "submitLongAnswers").all { type -> txs.any { it.first == type && it.second == epoch } }
