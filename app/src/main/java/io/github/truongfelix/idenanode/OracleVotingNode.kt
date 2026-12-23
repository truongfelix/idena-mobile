package io.github.truongfelix.idenanode

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.math.RoundingMode

/** A vote ready to send: the option, its salt and hash, the block at which the node sends the vote, and its cost. */
data class VotePlan(
    val from: String,
    val contract: String,
    val option: Int,
    val salt: String,
    val voteHash: String,
    val voteBlock: Long,
    /** The voting's minimum payment, sent with the secret vote. */
    val payment: BigDecimal,
    /** The secret vote's fee as the node estimates it, and the most it may cost (twice that). */
    val fee: BigDecimal,
    val maxFee: BigDecimal,
    /** The pool the identity delegates to, which gets the voting's reward in its place; null without one. */
    val pool: String? = null,
)

/** A secret vote ready to be opened by hand. */
class OpeningPlan(val from: String, val contract: String, val vote: FoundVote, val cost: TxCost)

/** Oracle votings through the app's own node. The calls block: use them off the main thread. */
class OracleVotingNode(private val rpc: NodeRpc) {
    /** A page of [tab] relative to [oracle]; the node may first scan its state for the live votings (after a fast sync). */
    fun page(tab: VotingTab, oracle: String, token: String? = null): VotingPage =
        parseVotingPage(rpc.call("contract_oracleVotings", votingListParams(tab, oracle, token), readTimeoutMs = 60_000) as? JSONObject)

    fun voting(contract: String, oracle: String): OracleVoting =
        parseVoting(rpc.call("contract_oracleVoting", JSONArray().put(contract).put(oracle), readTimeoutMs = 60_000) as JSONObject)

    /** The option [address] opened in [contract]; null while its vote is still secret, or without one. */
    fun openedVote(contract: String, address: String): Int? = try {
        (rpc.call("contract_readMap", JSONArray().put(contract).put("votes").put(address).put("byte")) as? Number)?.toInt()
    } catch (e: IOException) {
        if (e.message == NO_DATA) null else throw e
    }

    /** The hash of the secret vote of [address] that [contract] holds; null without one, or once it is opened. */
    fun secretVote(contract: String, address: String): String? = try {
        rpc.call("contract_readMap", JSONArray().put(contract).put("voteHashes").put(address).put("hex")) as? String
    } catch (e: IOException) {
        if (e.message == NO_DATA) null else throw e
    }

    /**
     * Prepares opening the secret vote of [from] by hand, from its key alone: its option and salt found again ([findVote])
     * and the cost of the call. Throws with the reason: no option matches, or the contract's.
     */
    fun planOpening(from: String, voting: OracleVoting): OpeningPlan {
        val contract = voting.contract
        val stored = secretVote(contract, from) ?: throw ContractRefusal("wrong vote hash")
        // Two bytes: too short for the node's "uint64".
        val epoch = littleEndian(rpc.call("contract_readData", JSONArray().put(contract).put("epoch").put("hex")) as String).toInt()
        val vote = findVote(stored, epoch, voting.fact.options.map { it.id }, { salt(contract, it) }, { option, salt -> voteHash(contract, option, salt) })
            ?: throw IOException(t(R.string.voting_open_vote_not_found))
        return OpeningPlan(from, contract, vote, openingCost(from, contract, vote))
    }

    /** The cost of opening [vote] now; throws the contract's refusal. */
    private fun openingCost(from: String, contract: String, vote: FoundVote): TxCost =
        receiptCost(rpc.call("contract_estimateCall", openVoteParams(from, contract, vote, null)) as JSONObject).getOrElse { throw ContractRefusal(it.message) }

    /**
     * Sends the vote of [plan] now; returns its transaction. The contract is asked again first: prolonged since the plan,
     * the voting is secret again, and a refused transaction would still show the vote to everyone.
     */
    fun open(plan: OpeningPlan): String {
        openingCost(plan.from, plan.contract, plan.vote)
        val params = openVoteParams(plan.from, plan.contract, plan.vote, plan.cost.maxFee)
        return rpc.send("contract_call", params) { callTrace(params) }
    }

    private fun salt(contract: String, epoch: Int): String = rpc.call("dna_sign", JSONArray().put(saltMessage(contract, epoch))) as String

    private fun voteHash(contract: String, option: Int, salt: String): String = rpc.call(
        "contract_readonlyCall",
        readonlyCallParams(contract, "voteHash", "hex", contractArg(0, "byte", option.toString()), contractArg(1, "hex", salt)),
    ) as String

    /**
     * Prepares the vote for [option] as the desktop does: the contract checks that the identity may send a secret
     * vote now (its committee, the time), the node signs the salt, the contract hashes the vote, and the node
     * estimates the secret vote. Throws with the node's or the contract's reason.
     */
    fun plan(from: String, contract: String, option: Int, epoch: Int): VotePlan {
        rpc.call("contract_readonlyCall", readonlyCallParams(contract, "proof", "hex", contractArg(0, "hex", from)))
        val salt = salt(contract, epoch)
        val voteHash = voteHash(contract, option, salt)
        // A free voting stores no minimum payment.
        val payment = try {
            BigDecimal(rpc.call("contract_readData", JSONArray().put(contract).put("votingMinPayment").put("dna")).toString())
        } catch (e: IOException) {
            if (e.message == NO_DATA) BigDecimal.ZERO else throw e
        }
        val voteBlock = (rpc.call("contract_readonlyCall", readonlyCallParams(contract, "voteBlock", "uint64")) as Number).toLong()
        val receipt = rpc.call("contract_estimateCall", secretVoteParams(from, contract, voteHash, payment, null)) as JSONObject
        if (!receipt.optBoolean("success")) throw IOException(receipt.optString("error").ifEmpty { t(R.string.voting_refused_the_vote) })
        val fee = BigDecimal(receipt.optString("txFee", "0")) + BigDecimal(receipt.optString("gasCost", "0"))
        val pool = (rpc.call("dna_identity", JSONArray().put(from)) as JSONObject).let { if (it.isNull("delegatee")) "" else it.optString("delegatee") }
        return VotePlan(from, contract, option, salt, voteHash, voteBlock, payment, fee, (fee * BigDecimal(2)).setScale(6, RoundingMode.UP), pool.ifEmpty { null })
    }

    /**
     * Sends the vote of [plan]: first the vote itself to the node, which keeps it and sends it at the plan's block,
     * then the secret vote. In that order a secret vote that fails leaves only a kept vote the contract refuses at
     * that block, which the node then drops without sending it. Returns the secret vote's transaction, or that of a first
     * try whose answer was lost: the node keeps its vote already, and would send a second one with its own fee. A voting has
     * one vote: a first try for another option counts as well, and throws [OtherVoteSent] once the node has it.
     */
    fun send(plan: VotePlan): String {
        val secret = secretVoteParams(plan.from, plan.contract, plan.voteHash, plan.payment, plan.maxFee)
        val trace = { callTrace(secret, "${plan.contract.lowercase()}:sendVoteProof") }
        if (rpc.firstTry(trace) == null) {
            rpc.call("contract_call", voteParams(plan.from, plan.contract, plan.option, plan.salt, plan.voteBlock, plan.maxFee))
        }
        return try {
            rpc.send("contract_call", secret, trace)
        } catch (e: SendRepeated) {
            if (!isVote(e.found, plan.voteHash)) throw OtherVoteSent()
            e.hash
        }
    }

    private companion object {
        /** The node's answer for a contract value that is not stored. */
        const val NO_DATA = "data is nil"
    }
}

/** Whether the secret vote [tx] is the one of [voteHash]. */
private fun isVote(tx: JSONObject, voteHash: String): Boolean = voteHash.removePrefix("0x").lowercase() in payloadParts(tx.optString("payload"))

/** The first try of a vote, for another option, is with the node: this one was not sent. */
class OtherVoteSent : SendFailure(t(R.string.voting_other_vote_sent))

/** The votes sent from this phone (oracle_votes.json in the node's folder), so the screen can show them. */
object SentVotes {
    private fun file(context: Context) = File(NodeSettings.nodeDir(context), "oracle_votes.json")

    fun all(context: Context): List<SentVote> = runCatching { parseSentVotes(file(context).readText()) }.getOrDefault(emptyList())

    fun of(context: Context, from: String, contract: String): SentVote? =
        all(context).lastOrNull { it.from == from.lowercase() && it.contract == contract.lowercase() }

    fun save(context: Context, vote: SentVote) = write(context, withSentVote(all(context), vote))

    fun remove(context: Context, vote: SentVote) = write(context, all(context).filterNot { it == vote })

    /** The votings in which the vote [from] sent from this phone is still to open; one the node cannot tell of counts for two weeks. */
    fun waiting(context: Context, node: OracleVotingNode, from: String): List<String> = all(context).filter { vote ->
        vote.from == from.lowercase() && runCatching {
            val state = node.voting(vote.contract, from).state
            state == VotingState.OPEN || state == VotingState.VOTED || state in OPENING_STATES && node.secretVote(vote.contract, from) != null
        }.getOrElse { System.currentTimeMillis() - vote.sentAt < 14 * 86_400_000L }
    }.map { it.contract }

    private fun write(context: Context, votes: List<SentVote>) {
        val target = file(context)
        val tmp = File(target.path + ".tmp")
        tmp.writeText(JSONArray(votes.map { it.toJson() }).toString())
        if (!tmp.renameTo(target)) throw IOException("cannot save the vote")
    }
}
