package io.github.truongfelix.idenanode

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import kotlin.random.Random

/*
 * Making a flip, as idena-desktop does (renderer/screens/flips/utils.js, machines.js): four frames telling
 * a story with the two words of a keyword pair, one of them a nonsense "anti-AI" frame made from other
 * pictures, and a second order of the same frames that breaks the story. The node encrypts the flip,
 * keeps it on IPFS and sends the transaction (flip_submit). The rules are the node's
 * (blockchain/validation validateSubmitFlipTx, core/state GetMaximumAvailableFlips): no flip once the flip
 * lottery started, at most the available flips; an identity that misses its required flips is killed
 * (a Verified or Human one suspended) at the next validation.
 */

/** The frames of a flip. */
const val FLIP_FRAMES = 4

/** The size of a flip frame as the apps send it, and its JPEG quality (desktop: 240 x 180, 0.6). */
const val FLIP_WIDTH = 240
const val FLIP_HEIGHT = 180
const val FLIP_JPEG_QUALITY = 60

/** The node takes a flip up to 2 MB of hex (desktop publishFlip). */
const val MAX_FLIP_HEX = 2 * 1024 * 1024

/** A keyword pair of the identity this epoch (dna_identity flipKeyWordPairs): two word numbers, used by a flip already or not. */
data class KeywordPair(val id: Int, val words: List<Int>, val used: Boolean)

/** The keyword pairs of [identity] (dna_identity). */
fun keywordPairs(identity: JSONObject): List<KeywordPair> {
    val array = identity.optJSONArray("flipKeyWordPairs") ?: return emptyList()
    return (0 until array.length()).mapNotNull { i ->
        val pair = array.optJSONObject(i) ?: return@mapNotNull null
        val words = pair.optJSONArray("words") ?: return@mapNotNull null
        KeywordPair(pair.optInt("id"), (0 until words.length()).map { words.getInt(it) }, pair.optBoolean("used"))
    }
}

/** The words of [pair] from the node's keyword list ([all], assets/keywords.json); unknown numbers are left out. */
fun pairWords(pair: KeywordPair, all: List<Keyword>): List<Keyword> = pair.words.mapNotNull { all.getOrNull(it) }

/**
 * The flips of an identity this epoch: [required] to stay validated, at most [available], [made] so far,
 * in identity [state].
 */
data class FlipQuota(val state: String, val required: Int, val available: Int, val made: Int) {
    /** Whether the identity may submit a flip now (the node checks again): Candidate or better, with flips left. */
    val canMake: Boolean
        get() = made < available && state !in NO_FLIP_STATES

    /** The required flips not made yet. */
    val missing: Int
        get() = (required - made).coerceAtLeast(0)

    /** What happens at the next validation when [missing] flips are still missing. */
    val missingOutcome: String
        get() = if (state == "Verified" || state == "Human") "Suspended" else "Killed"

    /** [missingOutcome] as the screens say it. */
    val missingOutcomeLabel: String
        get() = if (missingOutcome == "Suspended") t(R.string.flip_outcome_suspended) else t(R.string.flip_outcome_killed)

    companion object {
        private val NO_FLIP_STATES = setOf("", "Undefined", "Invite", "Killed")
    }
}

/**
 * The last time a flip can be sent: the flip lottery's start, [lotterySeconds] (dna_ceremonyIntervals
 * FlipLotteryDuration) before the validation at [validation].
 */
fun flipDeadline(validation: Instant, lotterySeconds: Double): Instant = validation.minusMillis((lotterySeconds * 1000).toLong())

/** A random position for the anti-AI frame: any of the four (desktop: the last one unless moved). */
fun randomAdversarialSlot(random: Random = Random.Default): Int = random.nextInt(FLIP_FRAMES)

/**
 * Whether [shuffled] (story positions in the order shown) breaks the story: a permutation of the four
 * positions, not the story itself ([0, 1, 2, 3]), and not the story again once the anti-AI frame
 * ([adversarial], a story position) is set aside (desktop areEqual / areEqualExceptOne).
 */
fun isValidShuffle(shuffled: List<Int>, adversarial: Int?): Boolean {
    val story = (0 until FLIP_FRAMES).toList()
    if (shuffled.sorted() != story) return false
    if (shuffled == story) return false
    if (adversarial != null && shuffled.filter { it != adversarial } == story.filter { it != adversarial }) return false
    return true
}

/** The story order of the frames: where the shuffle starts (B-205). */
val STORY_ORDER: List<Int> = (0 until FLIP_FRAMES).toList()

/** [order] with its picture at [index] moved one place by [by] (-1 up, 1 down); unchanged at an end. */
fun movedInOrder(order: List<Int>, index: Int, by: Int): List<Int> {
    val to = index + by
    if (index !in order.indices || to !in order.indices) return order
    return order.toMutableList().also { it[index] = order[to]; it[to] = order[index] }
}

/** A random order that breaks the story ([isValidShuffle]). */
fun randomShuffle(adversarial: Int?, random: Random = Random.Default): List<Int> {
    while (true) {
        val order = (0 until FLIP_FRAMES).shuffled(random)
        if (isValidShuffle(order, adversarial)) return order
    }
}

/** A flip as flip_submit takes it: its public and private parts, as hex. */
data class FlipHex(val publicHex: String, val privateHex: String) {
    val size: Int
        get() = publicHex.length + privateHex.length
}

/**
 * The flip of [frames] (JPEG, in story order) and the order [shuffled] (story positions), encoded as the
 * apps do (desktop flipToHex): the frames in a random order, the first two in the public part and the
 * last two in the private part with the two orders, each order listing frame indexes; which order
 * comes first is random too.
 */
fun encodeFlip(frames: List<ByteArray>, shuffled: List<Int>, random: Random = Random.Default): FlipHex {
    require(frames.size == FLIP_FRAMES) { "a flip has $FLIP_FRAMES frames" }
    require(shuffled.sorted() == (0 until FLIP_FRAMES).toList()) { "not an order of the frames" }
    // seed[i]: the story position of the frame sent at index i; at[p]: the index of story position p.
    val seed = (0 until FLIP_FRAMES).shuffled(random)
    val sent = seed.map { frames[it] }
    val at = IntArray(FLIP_FRAMES).also { at -> seed.forEachIndexed { index, position -> at[position] = index } }
    val story = (0 until FLIP_FRAMES).map { at[it] }
    val broken = shuffled.map { at[it] }
    val orders = if (random.nextBoolean()) listOf(story, broken) else listOf(broken, story)
    fun images(list: List<ByteArray>) = Rlp.encodeList(list.map { Rlp.encodeBytes(it) })
    val public = Rlp.encodeList(listOf(images(sent.subList(0, 2))))
    val private = Rlp.encodeList(
        listOf(images(sent.subList(2, 4)), Rlp.encodeList(orders.map { order -> Rlp.encodeList(order.map { Rlp.encodeInt(it) }) })),
    )
    return FlipHex(bytesToHex(public), bytesToHex(private))
}

/** The argument of flip_submit. */
fun flipSubmitArgs(flip: FlipHex, pairId: Int): JSONArray =
    JSONArray().put(JSONObject().put("publicHex", flip.publicHex).put("privateHex", flip.privateHex).put("pairId", pairId))

/** What the node's refusal of a flip means for the user (desktop publishFlip). */
fun flipRefusal(message: String): String = when {
    "candidate" in message.lowercase() -> t(R.string.flip_refusal_state)
    "ceremony" in message.lowercase() || "late" in message.lowercase() -> t(R.string.flip_refusal_lottery)
    else -> message
}

/** What the flip screen says of a flip that failed with [error]: refused only when the node said so. */
fun flipFailureText(error: Throwable): String = when (error) {
    is RpcError -> t(R.string.flip_refused, flipRefusal(error.message.orEmpty()))
    is SendFailure -> error.message.orEmpty()
    // Before the request: the pictures could not be put in a flip.
    else -> t(R.string.ads_not_sent, error.message.toString())
}

/*
 * After a flip is sent, the node counts it (madeFlips, the pair "used") only once its transaction is in a
 * block, and checks a new flip only against the flips in blocks (validateSubmitFlipTx). Until then the
 * app keeps the flip sent ([SentFlip], files/flips/sent.json) and counts it itself, so that the same pair
 * is not used twice and no more flips are sent than allowed.
 * It is kept before the request, too: when the answer is lost (or the app stopped), the flip may be sent
 * ([SentFlip.unsure]). It is then looked for in the node's pool and among the pairs used, and not sent
 * again until it is known, for [UNSURE_FLIP_TIMEOUT_MS] at most.
 */

/**
 * A flip sent and maybe not in a block yet: its transaction (empty until the node gave it: [unsure]), its hash (CID; empty
 * when the answer that gave it was lost), its keyword pair and epoch, and the account that sent it (null in a record of an
 * earlier version: taken for the node's).
 */
data class SentFlip(val txHash: String, val hash: String, val pairId: Int, val sentAt: Long, val epoch: Int, val address: String? = null) {
    /** Whether the node may not have taken it: its answer did not come. */
    val unsure: Boolean
        get() = txHash.isEmpty()

    fun toJson(): JSONObject =
        JSONObject().put("txHash", txHash).put("hash", hash).put("pairId", pairId).put("sentAt", sentAt).put("epoch", epoch)
            .also { json -> address?.let { json.put("address", it) } }

    companion object {
        /** A record without an epoch (app 0.1.31) reads as epoch -1: it is from no current epoch. */
        fun fromJson(json: JSONObject): SentFlip? = runCatching {
            SentFlip(json.getString("txHash"), json.optString("hash"), json.getInt("pairId"), json.getLong("sentAt"), json.optInt("epoch", -1),
                json.optString("address").ifEmpty { null })
        }.getOrNull()
    }
}

/** Whether what was kept for the account [kept] is [address]'s; a record without an account (an earlier version's) is. */
fun isKeptFor(kept: String?, address: String): Boolean = kept == null || kept.equals(address, ignoreCase = true)

/**
 * The transaction, among [txs] (bcn_pendingTransactions of the account), of the flip [sent] whose answer was lost: one that
 * submits a flip for its pair in its epoch. Null when there is none.
 */
fun pendingFlip(txs: List<JSONObject>, sent: SentFlip): String? = txs.firstOrNull { tx ->
    tx.optString("type") == "submitFlip" && tx.optInt("epoch", -1) == sent.epoch && flipTxPair(tx.optString("payload")) == sent.pairId
}?.optString("hash")?.ifEmpty { null }

/** The keyword pair in the [payload] of a flip's transaction (ProtoFlipSubmitAttachment: bytes cid = 1, uint32 pair = 2; none for 0). */
fun flipTxPair(payload: String): Int? {
    val bytes = runCatching { hexToBytes(payload) }.getOrNull() ?: return null
    if (bytes.size < 2 || bytes[0].toInt() != 0x0A || bytes[1] < 0 || bytes.size < 2 + bytes[1]) return null
    val rest = bytes.drop(2 + bytes[1])
    return when {
        rest.isEmpty() -> 0
        rest.size == 2 && rest[0].toInt() == 0x10 && rest[1] >= 0 -> rest[1].toInt()
        else -> null
    }
}

/** Whether the node counts [sent] already: its pair is used in [pairs] (dna_identity, from the blocks). */
fun isCounted(sent: SentFlip, pairs: List<KeywordPair>): Boolean = pairs.any { it.id == sent.pairId && it.used }

/** What becomes of the flip sent, at each check. */
enum class SentFlipCheck { Wait, Counted, OtherEpoch, TimedOut }

/**
 * The flip sent is [SentFlipCheck.Counted] once its pair is used; from another epoch (pair ids start
 * again each epoch, so its pair says nothing now) it is forgotten; and after [SENT_FLIP_TIMEOUT_MS]
 * without being counted, too, whether the node still knows its transaction or not: the record must
 * never block flip making for good. One that is [SentFlip.unsure] is given up after [UNSURE_FLIP_TIMEOUT_MS]:
 * [now] is then when [pairs] were read, so that they say what became of it. It is given up sooner when flips stop
 * soon ([deadline]; [unsureFlipHold]), and only by a node that is [synced]: one behind may not have its block yet.
 */
fun checkSent(
    sent: SentFlip, epoch: Int, pairs: List<KeywordPair>, now: Long, synced: Boolean = true, deadline: Instant? = null,
): SentFlipCheck = when {
    sent.epoch != epoch -> SentFlipCheck.OtherEpoch
    isCounted(sent, pairs) -> SentFlipCheck.Counted
    sent.unsure && !synced -> SentFlipCheck.Wait
    now - sent.sentAt > (if (sent.unsure) unsureFlipHold(sent.sentAt, deadline) else SENT_FLIP_TIMEOUT_MS) -> SentFlipCheck.TimedOut
    else -> SentFlipCheck.Wait
}

/**
 * How long a flip asked at [sentAt], whose answer was lost, holds the next one: [UNSURE_FLIP_TIMEOUT_MS], but a quarter of
 * the time left before [deadline] at most, so that there is time to send it again. Were both sent, the node counts one:
 * the pair is used once (validateSubmitFlipTx).
 */
fun unsureFlipHold(sentAt: Long, deadline: Instant?): Long =
    if (deadline == null) UNSURE_FLIP_TIMEOUT_MS
    else ((deadline.toEpochMilli() - sentAt) / 4).coerceIn(UNSURE_FLIP_LAST_MS, UNSURE_FLIP_TIMEOUT_MS)

/**
 * The quota and pairs as they will be once [sent] is in a block: one more flip made and its pair used,
 * when the node does not count it yet. One that is [SentFlip.unsure] does not count: its pair may be free.
 */
fun countSent(quota: FlipQuota, pairs: List<KeywordPair>, sent: SentFlip?, epoch: Int): Pair<FlipQuota, List<KeywordPair>> {
    if (sent == null || sent.unsure || sent.epoch != epoch || isCounted(sent, pairs)) return quota to pairs
    return quota.copy(made = quota.made + 1) to pairs.map { if (it.id == sent.pairId) it.copy(used = true) else it }
}

/** How long a sent flip may stay uncounted before the app forgets it (the node's mempool drops it by then). */
const val SENT_FLIP_TIMEOUT_MS = 30 * 60 * 1000L

/**
 * How long after its request a flip whose answer was lost holds the next one: the minute the node has to answer, and
 * another for its transaction to show. Short: flips stop at the lottery.
 */
const val UNSURE_FLIP_TIMEOUT_MS = 2 * 60 * 1000L

/** The shortest such hold, when flips are about to stop: the time for its transaction to show in the pool. */
const val UNSURE_FLIP_LAST_MS = 10 * 1000L

/**
 * What identifies a draft's pictures: its frames (bytes) and which one is the anti-AI frame. Pictures
 * protected for one fingerprint are not sent for another.
 */
fun draftFingerprint(frames: List<ByteArray?>, adversarial: Int): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    frames.forEach { frame ->
        digest.update(if (frame == null) byteArrayOf(0) else byteArrayOf(1))
        frame?.let { digest.update(java.nio.ByteBuffer.allocate(4).putInt(it.size).array()); digest.update(it) }
    }
    digest.update(adversarial.toByte())
    return bytesToHex(digest.digest())
}

/**
 * The order of the draft writes: the screen saves each change in the background, so a write may come
 * late. A write is done only when it is the newest so far ([next] gives its ticket) and was asked after
 * the last [clear] (a flip sent), so that a late write never brings back an older or a sent draft.
 */
class DraftWriteOrder {
    data class Ticket(val generation: Int, val sequence: Long)

    private var generation = 0
    private var sequence = 0L
    private var written = 0L

    @Synchronized
    fun next(): Ticket = Ticket(generation, ++sequence)

    /** Whether the write of [ticket] may happen now; true marks it as the newest written. */
    @Synchronized
    fun claim(ticket: Ticket): Boolean {
        if (ticket.generation != generation || ticket.sequence <= written) return false
        written = ticket.sequence
        return true
    }

    /** Every write asked before this is dropped. */
    @Synchronized
    fun clear() {
        generation++
    }
}
