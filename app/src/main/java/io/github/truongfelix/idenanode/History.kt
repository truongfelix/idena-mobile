package io.github.truongfelix.idenanode

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

/*
 * The History screen's data ([HistoryActivity.kt]): the address's history as its own node records it
 * (dna_identityHistory), and its transactions (bcn_transactions). Plain functions, tested on the JVM.
 */

enum class CeremonyOutcome { Validated, NotValidated, NoIdentity, Failed, Unknown }

/** One reward kind of a validation summary: earned, missed (null when the node cannot tell) and why. */
data class RewardLine(val kind: String, val earned: BigDecimal, val missed: BigDecimal?, val reason: String) {
    /** Something was lost, and the node does not say how much. */
    val lostUnknown: Boolean get() = missed == null && reason.isNotEmpty()
}

/** dna_validationSummary of one ceremony, the fields the report shows. */
data class ValidationReport(
    val participated: Boolean,
    val approved: Boolean,
    val missed: Boolean,
    val penalized: Boolean,
    val penaltyReason: String,
    val wrongGrades: Boolean,
    val madeFlips: Int,
    val shortPoints: Double,
    val shortFlips: Int,
    val longPoints: Double,
    val longFlips: Int,
    val shortAnswers: Int,
    val longAnswers: Int,
    val rewards: List<RewardLine>,
    val delegatee: String?,
    val delegated: BigDecimal,
) {
    val earned: BigDecimal get() = rewards.fold(BigDecimal.ZERO) { sum, r -> sum + r.earned }

    /** The rewards missed as far as the node gives them: more was lost when [missedMore]. */
    val missedRewards: BigDecimal get() = rewards.fold(BigDecimal.ZERO) { sum, r -> sum + (r.missed ?: BigDecimal.ZERO) }
    val missedMore: Boolean get() = rewards.any { it.lostUnknown }
}

data class CeremonyRow(
    val epoch: Int,
    /** The block that ended the epoch (Unix seconds), null when the node did not place it. */
    val time: Long?,
    val outcome: CeremonyOutcome,
    val prevState: String?,
    val state: String?,
    /** Short session points and qualified flips, when known. */
    val score: Pair<Double, Int>?,
    /** Flips made (from the summary) or submitted (from the own transactions). */
    val flips: Int,
    val shortAnswersSent: Boolean,
    val longAnswersSent: Boolean,
    val report: ValidationReport?,
) {
    /**
     * The number scan.idena.io shows for this ceremony: the epoch it opens. The node numbers it by the epoch it ends
     * ([epoch], one less), which the RPC calls keep.
     */
    val shownEpoch: Int get() = epoch + 1
}

data class MiningRow(
    val epoch: Int,
    val proposedBlocks: Int,
    val proposerReward: BigDecimal,
    val committeeBlocks: Int,
    val committeeReward: BigDecimal,
    val penaltyBurnt: BigDecimal,
) {
    val total: BigDecimal get() = proposerReward + committeeReward - penaltyBurnt
}

data class IdentityHistory(
    val address: String,
    val own: Boolean,
    val epoch: Int,
    /** False while the node is still finding its past ceremony blocks (polled again). */
    val ceremoniesComplete: Boolean,
    val ceremonies: List<CeremonyRow>,
    val mining: List<MiningRow>,
)

/** Amounts arrive as decimal strings; anything else counts as zero. */
internal fun decimal(value: Any?): BigDecimal = try {
    if (value == null || value == JSONObject.NULL) BigDecimal.ZERO else BigDecimal(value.toString())
} catch (e: NumberFormatException) {
    BigDecimal.ZERO
}

private val rewardKinds = listOf(
    "staking" to R.string.wallet_history_reward_staking,
    "candidate" to R.string.wallet_history_reward_candidate,
    "flips" to R.string.wallet_history_reward_flips,
    "extraFlips" to R.string.wallet_history_reward_extra_flips,
    "invitations" to R.string.wallet_history_reward_invitations,
    "invitee" to R.string.wallet_history_reward_invitee,
    "reports" to R.string.wallet_history_reward_reports,
    "validation" to R.string.wallet_history_reward_validation,
)

/** The flips an identity must make at most; those past them are the extra ones. */
private const val REQUIRED_FLIPS = 3

internal fun parseValidationReport(json: JSONObject): ValidationReport {
    val rewards = json.optJSONObject("rewards")
    val short = json.optJSONObject("shortAnswers")
    val long = json.optJSONObject("longAnswers")
    val delegatee = json.optJSONObject("delegateeReward")
    return ValidationReport(
        participated = json.optBoolean("participated"),
        approved = json.optBoolean("approved"),
        missed = json.optBoolean("missed"),
        penalized = json.optBoolean("penalized"),
        penaltyReason = json.optString("penaltyReason"),
        wrongGrades = json.optBoolean("wrongGrades"),
        madeFlips = json.optInt("madeFlips"),
        shortPoints = short?.optDouble("point", 0.0) ?: 0.0,
        shortFlips = short?.optInt("flipsCount") ?: 0,
        longPoints = long?.optDouble("point", 0.0) ?: 0.0,
        longFlips = long?.optInt("flipsCount") ?: 0,
        shortAnswers = json.optInt("shortAnswersCount"),
        longAnswers = json.optInt("longAnswersCount"),
        rewards = rewardKinds.mapNotNull { (key, label) ->
            val reward = rewards?.optJSONObject(key) ?: return@mapNotNull null
            val missed = if (reward.isNull("missed")) null else decimal(reward.opt("missed"))
            // The node gives the reason for both kinds of flips, also to who made none, or none past the three required.
            val made = json.optInt("madeFlips")
            val nothingToLose = missed == null && (key == "flips" && made == 0 || key == "extraFlips" && made <= REQUIRED_FLIPS)
            RewardLine(t(label), decimal(reward.opt("earned")), missed, if (nothingToLose) "" else reward.optString("reason"))
        },
        delegatee = delegatee?.optString("address")?.ifEmpty { null },
        delegated = decimal(delegatee?.opt("amount")),
    )
}

private fun outcome(summary: JSONObject?, validated: Boolean?): Triple<CeremonyOutcome, String?, String?> {
    if (summary != null) {
        if (summary.optBoolean("validationFailed")) return Triple(CeremonyOutcome.Failed, null, null)
        val state = summary.optString("state")
        if (!summary.optBoolean("participated") && state == "Undefined") return Triple(CeremonyOutcome.NoIdentity, null, null)
        val result = if (state in validatedStates) CeremonyOutcome.Validated else CeremonyOutcome.NotValidated
        return Triple(result, summary.optString("prevState"), state)
    }
    return when (validated) {
        true -> Triple(CeremonyOutcome.Validated, null, null)
        false -> Triple(CeremonyOutcome.NotValidated, null, null)
        null -> Triple(CeremonyOutcome.Unknown, null, null)
    }
}

private fun CeremonyRow.hasActivity(): Boolean =
    outcome == CeremonyOutcome.Validated || report?.participated == true || score != null || flips > 0 ||
        shortAnswersSent || longAnswersSent

/**
 * The history: one ceremony row per past epoch the node knows, newest first, down to the first ceremony where
 * the address shows any activity (older ones say nothing about it), and the epochs with recorded mining.
 */
fun parseIdentityHistory(json: JSONObject): IdentityHistory {
    val current = json.optInt("epoch")
    val scores = HashMap<Int, Pair<Double, Int>>()
    val scoreArray = json.optJSONArray("scores") ?: JSONArray()
    for (i in 0 until scoreArray.length()) {
        val score = scoreArray.optJSONObject(i) ?: continue
        if (score.isNull("epoch") || !score.has("epoch")) continue
        scores[score.optInt("epoch")] = score.optDouble("shortPoints", 0.0) to score.optInt("shortFlips")
    }
    val ceremonies = ArrayList<CeremonyRow>()
    val mining = ArrayList<MiningRow>()
    val epochs = json.optJSONArray("epochs") ?: JSONArray()
    for (i in 0 until epochs.length()) {
        val item = epochs.optJSONObject(i) ?: continue
        val epoch = item.optInt("epoch")
        item.optJSONObject("mining")?.let {
            mining += MiningRow(
                epoch,
                it.optInt("proposedBlocks"),
                decimal(it.opt("proposerReward")),
                it.optInt("committeeBlocks"),
                decimal(it.opt("committeeReward")),
                decimal(it.opt("penaltyBurnt")),
            )
        }
        val ceremony = item.optJSONObject("ceremony")
        val summary = item.optJSONObject("summary")
        if (epoch >= current || (ceremony == null && summary == null)) continue
        val validated = if (item.isNull("validated") || !item.has("validated")) null else item.optBoolean("validated")
        val (result, prevState, state) = outcome(summary, validated)
        val report = summary?.let { parseValidationReport(it) }
        val txs = item.optJSONObject("transactions")
        val score = when {
            report != null && report.participated && !report.missed -> report.shortPoints to report.shortFlips
            else -> scores[epoch]
        }
        ceremonies += CeremonyRow(
            epoch = epoch,
            time = ceremony?.optLong("time"),
            outcome = result,
            prevState = prevState,
            state = state,
            score = score,
            flips = if (report?.participated == true) report.madeFlips else txs?.optInt("flips") ?: 0,
            shortAnswersSent = txs?.optBoolean("shortAnswers") ?: false,
            longAnswersSent = txs?.optBoolean("longAnswers") ?: false,
            report = report,
        )
    }
    val last = ceremonies.indexOfLast { it.hasActivity() }
    return IdentityHistory(
        address = json.optString("address"),
        own = json.optBoolean("own"),
        epoch = current,
        ceremoniesComplete = json.optBoolean("ceremoniesComplete") || current == 0,
        ceremonies = ceremonies.subList(0, last + 1).toList(),
        mining = mining,
    )
}

/**
 * What the contract made of a transaction, from its receipt: the [gasCost], paid on top of the fee, whether it was
 * [refused] and the [error] it gave then, and the [method] called.
 */
data class ContractReceipt(val gasCost: BigDecimal, val refused: Boolean, val method: String = "", val error: String = "")

/** A receipt as bcn_txReceipt gives it; null without one. */
fun parseContractReceipt(json: JSONObject?): ContractReceipt? = json?.let {
    fun text(key: String) = if (it.isNull(key)) "" else it.optString(key)
    ContractReceipt(decimal(it.opt("gasCost")), !it.optBoolean("success"), text("method"), text("error"))
}

/** The transactions a contract runs: their gas and its verdict are only in their receipt. */
internal val CONTRACT_TYPES = setOf("deployContract", "callContract", "terminateContract")

/** A transaction of the own address (bcn_transactions). */
data class HistoryTx(
    val hash: String,
    val type: String,
    val payload: String,
    val from: String,
    val to: String?,
    val amount: BigDecimal,
    val fee: BigDecimal,
    val epoch: Int,
    val timestamp: Long,
    /** A contract transaction's receipt, once read ([needsReceipt] until then). */
    val receipt: ContractReceipt? = null,
    /** What the sender paid on top of the fee. */
    val tips: BigDecimal = BigDecimal.ZERO,
) {
    /** Whether the fee is still without its gas, and the contract's verdict unknown. */
    val needsReceipt: Boolean get() = type in CONTRACT_TYPES && receipt == null

    /** The whole fee: the transaction's, and the gas of a contract. */
    val totalFee: BigDecimal get() = fee + (receipt?.gasCost ?: BigDecimal.ZERO)

    /** Whether the contract refused it: its amount came back, its fee did not. */
    val refused: Boolean get() = receipt?.refused == true
}

/** [txs] with the [receipts] known, by hash. */
fun withReceipts(txs: List<HistoryTx>, receipts: Map<String, ContractReceipt>): List<HistoryTx> =
    txs.map { tx -> receipts[tx.hash]?.takeIf { tx.needsReceipt }?.let { tx.copy(receipt = it) } ?: tx }

/** One transaction as bcn_transactions gives it. */
internal fun historyTx(tx: JSONObject) = HistoryTx(
    hash = tx.optString("hash"),
    type = tx.optString("type"),
    payload = tx.optString("payload"),
    from = tx.optString("from"),
    to = if (tx.isNull("to")) null else tx.optString("to").ifEmpty { null },
    amount = decimal(tx.opt("amount")),
    fee = decimal(tx.opt("usedFee")),
    epoch = tx.optInt("epoch"),
    timestamp = tx.optLong("timestamp"),
    tips = decimal(tx.opt("tips")),
)

/** One page of bcn_transactions: the transactions and the token of the next page (null: the last one). */
fun parseTransactions(json: JSONObject?): Pair<List<HistoryTx>, String?> {
    if (json == null) return emptyList<HistoryTx>() to null
    val list = json.optJSONArray("transactions") ?: JSONArray()
    val txs = (0 until list.length()).mapNotNull { i ->
        list.optJSONObject(i)?.let { historyTx(it) }
    }
    val token = if (json.isNull("token")) null else json.optString("token").ifEmpty { null }
    return txs to token
}

private val txTypeNames = mapOf(
    "send" to R.string.wallet_history_tx_send,
    "activation" to R.string.wallet_history_tx_activation,
    "invite" to R.string.wallet_history_tx_invite,
    "killInvitee" to R.string.wallet_history_tx_kill_invitee,
    "kill" to R.string.wallet_history_tx_kill,
    "killDelegator" to R.string.wallet_history_tx_kill_delegator,
    "submitFlip" to R.string.wallet_history_tx_submit_flip,
    "deleteFlip" to R.string.wallet_history_tx_delete_flip,
    "submitAnswersHash" to R.string.wallet_history_tx_submit_answers_hash,
    "submitShortAnswers" to R.string.wallet_history_tx_submit_short_answers,
    "submitLongAnswers" to R.string.wallet_history_tx_submit_long_answers,
    "evidence" to R.string.wallet_history_tx_evidence,
    "changeProfile" to R.string.wallet_history_tx_change_profile,
    "deployContract" to R.string.wallet_history_tx_deploy_contract,
    "callContract" to R.string.wallet_history_tx_call_contract,
    "terminateContract" to R.string.wallet_history_tx_terminate_contract,
    "delegate" to R.string.wallet_history_tx_delegate,
    "undelegate" to R.string.wallet_history_tx_undelegate,
    "replenishStake" to R.string.wallet_history_tx_replenish_stake,
    "burn" to R.string.wallet_history_tx_burn,
    "storeToIpfs" to R.string.wallet_history_tx_store_to_ipfs,
    "changeGodAddress" to R.string.wallet_history_tx_change_god_address,
)

fun txTypeName(type: String, payload: String): String =
    if (type == "online") {
        t(if (payload == "0x") R.string.wallet_history_tx_mining_off else R.string.wallet_history_tx_mining_on)
    } else {
        txTypeNames[type]?.let { t(it) } ?: type
    }

/** The amount seen from the address: negative when it sent the coins, none when the contract gave them back. */
fun HistoryTx.signedAmount(address: String): BigDecimal =
    if (refused) BigDecimal.ZERO else if (from.equals(address, ignoreCase = true)) amount.negate() else amount

/** The other side of the transaction, seen from the address. */
fun HistoryTx.counterParty(address: String): String? = if (from.equals(address, ignoreCase = true)) to else from

/** Why a reward was lost, as the summary says it. */
fun missedReason(reason: String): String = when (reason) {
    "penalty" -> t(R.string.wallet_history_reason_penalty)
    "not_validated" -> t(R.string.wallet_history_reason_not_validated)
    "missed" -> t(R.string.wallet_history_reason_missed)
    "grades_ignored" -> t(R.string.wallet_history_reason_grades_ignored)
    else -> reason
}

/** Why the identity was penalized, as the summary names it; null when the node does not know. */
fun penaltyText(reason: String): String? = when (reason) {
    "", "Unknown" -> null
    "NoQualifiedFlips" -> t(R.string.wallet_history_penalty_no_qualified)
    "QualifiedByNone" -> t(R.string.wallet_history_penalty_by_none)
    "WrongWords" -> t(R.string.wallet_history_penalty_wrong_words)
    else -> reason
}

/**
 * What the ceremonies listed add up to, each number only over those the node knows it for: [validated] of [known]
 * results, the short answers' [points] of [flips] over [scored] ceremonies, and the rewards [earned] and [missed] over
 * the [reports] recorded ([missed] null when no report gives one, and only a part of the losses when [missedMore]);
 * [toPool] is the part of [earned] that went to a pool instead of the identity.
 */
data class CeremonySummary(
    val validated: Int,
    val known: Int,
    val points: Double,
    val flips: Int,
    val scored: Int,
    val earned: BigDecimal,
    val missed: BigDecimal?,
    val reports: Int,
    val missedMore: Boolean = false,
    val toPool: BigDecimal = BigDecimal.ZERO,
)

/** The [CeremonySummary] of [rows]; a ceremony that failed for everyone, or before which there was no identity, is no result. */
fun ceremonySummary(rows: List<CeremonyRow>): CeremonySummary {
    val results = rows.filter { it.outcome == CeremonyOutcome.Validated || it.outcome == CeremonyOutcome.NotValidated }
    val scores = rows.mapNotNull { it.score }
    val reports = rows.mapNotNull { it.report }.filter { it.participated }
    val missed = reports.flatMap { it.rewards }.mapNotNull { it.missed }
    return CeremonySummary(
        validated = results.count { it.outcome == CeremonyOutcome.Validated },
        known = results.size,
        points = scores.sumOf { it.first },
        flips = scores.sumOf { it.second },
        scored = scores.size,
        earned = reports.fold(BigDecimal.ZERO) { sum, r -> sum + r.earned },
        missed = if (missed.isEmpty()) null else missed.fold(BigDecimal.ZERO, BigDecimal::add),
        reports = reports.size,
        missedMore = reports.any { it.missedMore },
        toPool = reports.fold(BigDecimal.ZERO) { sum, r -> sum + r.delegated },
    )
}

/** How long to wait before asking again a node that is still finding its past validations: twice as long each time, up to a minute; from the start when it [found] more. */
fun nextWait(wait: Long, found: Boolean): Long = if (found) FIRST_WAIT else minOf(wait * 2, LONGEST_WAIT)

const val FIRST_WAIT = 5_000L
private const val LONGEST_WAIT = 60_000L
