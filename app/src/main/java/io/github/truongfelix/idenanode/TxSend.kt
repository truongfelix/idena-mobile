package io.github.truongfelix.idenanode

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException

/** The node answered a call with an error: it refused it. The message is the node's. */
class RpcError(message: String) : IOException(message)

/** A transaction was asked of the node, and what became of it is not a refusal; the message says it to the person. */
sealed class SendFailure(message: String, cause: Throwable? = null) : IOException(message, cause) {
    /** Whether the transaction may be with the node all the same: then it is never said to be not sent. */
    open val maySend: Boolean get() = true
}

/** The request never reached the node: nothing was sent. */
class SendNotMade(cause: Throwable? = null) : SendFailure(t(R.string.wallet_send_not_made), cause) {
    override val maySend: Boolean get() = false
}

/**
 * The request was written and its answer never came (a timeout, a connection dropped): the node may have taken it.
 * [listed]: whether the transaction would show in the account's own list, where the person is sent to look.
 */
class SendUnsure(cause: Throwable? = null, listed: Boolean = true) : SendFailure(
    if (listed) t(R.string.wallet_send_unsure) + " " + t(R.string.wallet_send_check) else t(R.string.wallet_send_unsure),
    cause,
)

/** As [SendUnsure], for the storage of a file on IPFS, sent before what uses the file: that was not sent. */
class StoreUnsure(cause: Throwable? = null) : SendFailure(t(R.string.wallet_send_store_unsure), cause)

/** The same transaction was asked again too soon after a [SendUnsure]: nothing more was sent. */
class SendHeld : SendFailure(t(R.string.wallet_send_held))

/** The same transaction was asked again after a [SendUnsure], and the first one is with the node, as [found]: nothing more was sent. */
class SendRepeated(val hash: String, val found: JSONObject) : SendFailure(t(R.string.wallet_send_repeated, hash.take(10)))

/** What a failed request to send became. */
enum class SendOutcome { Refused, NotSent, Unknown }

/**
 * What became of a request to send that failed with [error]; [written] once its body was given to the connection. Only an
 * error the node answered is a refusal; without an answer, only a request never written is surely not sent.
 */
fun sendOutcome(error: Throwable, written: Boolean): SendOutcome = when {
    error is RpcError -> SendOutcome.Refused
    written -> SendOutcome.Unknown
    else -> SendOutcome.NotSent
}

/**
 * What a screen says of a transaction that failed with [error]: what became of it when the node did not answer, else
 * [refused] with the node's reason.
 */
fun sendFailureText(error: Throwable, refused: (String) -> String): String = when (error) {
    is SendFailure -> error.message.orEmpty()
    // From the reads made before the transaction.
    else -> if (noAnswer(error)) t(R.string.wallet_send_not_made) else refused(error.message.toString())
}

/** Whether [error] is a read the node did not answer: no connection, one that dropped (as Android's client and Java's say it), or no JSON. */
private fun noAnswer(error: Throwable): Boolean = when (error) {
    is RpcError -> false
    is SocketException, is SocketTimeoutException, is EOFException, is ProtocolException, is JSONException -> true
    else -> error is IOException && error.message.orEmpty().startsWith("unexpected end of stream", ignoreCase = true)
}

/**
 * How to know a transaction again: [key], the same for the same action asked twice, and what the node lists of it: its
 * sender, [type] (bcn_transaction's name), receiver, amount, and hex [pieces] its payload contains. A null is not compared.
 */
data class SendTrace(
    val key: String,
    val from: String,
    val type: String,
    val to: String? = null,
    val amount: BigDecimal? = null,
    val pieces: List<String> = emptyList(),
)

/** The account's last nonce, with those in the node's pool, before a send (dna_getBalance's mempoolNonce, for [epoch]). */
data class SendMark(val epoch: Int, val nonce: Long)

/**
 * The transaction of [trace] among [txs] (bcn_pendingTransactions, bcn_transactions), or null: made after [mark], since the
 * node gives each new transaction the next nonce, and none of [known], those the node confirmed for other sends.
 */
fun matchSent(txs: List<JSONObject>, trace: SendTrace, mark: SendMark, known: Set<String>): JSONObject? = txs.firstOrNull { tx ->
    val epoch = tx.optInt("epoch", -1)
    val payload = tx.optString("payload").lowercase()
    (epoch > mark.epoch || epoch == mark.epoch && tx.optLong("nonce") > mark.nonce) &&
        tx.optString("hash").lowercase() !in known &&
        tx.optString("type") == trace.type &&
        tx.optString("from").equals(trace.from, ignoreCase = true) &&
        (trace.to == null || !tx.isNull("to") && tx.optString("to").equals(trace.to, ignoreCase = true)) &&
        (trace.amount == null || sameAmount(tx.optString("amount"), trace.amount)) &&
        trace.pieces.all { it.lowercase() in payload }
}

/** Whether [text] is [amount], to the 18 decimals of the chain. */
private fun sameAmount(text: String, amount: BigDecimal): Boolean =
    text.toBigDecimalOrNull()?.setScale(18, RoundingMode.DOWN)?.compareTo(amount.setScale(18, RoundingMode.DOWN)) == 0

/** The names bcn_transaction gives the types the app sends with dna_sendTransaction. */
private val TYPE_NAMES = mapOf(
    SEND_TX to "send",
    KILL_INVITEE_TX to "killInvitee",
    BURN_TX to "burn",
    CHANGE_PROFILE_TX to "changeProfile",
    REPLENISH_STAKE_TX to "replenishStake",
)

/** The trace of a dna_sendTransaction with [args]: the same type, receiver, amount and payload are the same action. */
fun txTrace(args: JSONObject): SendTrace {
    val from = args.getString("from")
    val to = args.optString("to").ifEmpty { null }
    val amount = BigDecimal(args.optString("amount").ifEmpty { "0" })
    val payload = args.optString("payload").removePrefix("0x")
    val type = TYPE_NAMES.getValue(args.getInt("type"))
    val key = listOf(from.lowercase(), type, to?.lowercase(), amount.stripTrailingZeros().toPlainString(), payload.lowercase()).joinToString(":")
    return SendTrace(key, from, type, to, amount, listOf(payload).filter { it.isNotEmpty() })
}

/**
 * The trace of a contract_call with [params]. [key] names the action where the call itself does not (a gas or an amount
 * sized again at each try); by default the contract, the method, the amount and the arguments do.
 */
fun callTrace(params: JSONArray, key: String? = null): SendTrace {
    val args = params.getJSONObject(0)
    val from = args.getString("from")
    val contract = args.getString("contract")
    val method = args.getString("method")
    val amount = BigDecimal(args.getString("amount"))
    val list = args.optJSONArray("args") ?: JSONArray()
    val name = key ?: listOf(contract.lowercase(), method, amount.stripTrailingZeros().toPlainString(), list.toString()).joinToString(":")
    return SendTrace("${from.lowercase()}:call:$name", from, "callContract", contract, amount, listOf(utf8Hex(method).removePrefix("0x")) + argPieces(list))
}

/** What the payload of a contract transaction holds of its arguments [list], in hex (idena-go's DynamicArg.ToBytes). */
fun argPieces(list: JSONArray): List<String> = (0 until list.length()).mapNotNull { i ->
    val arg = list.getJSONObject(i)
    val value = arg.optString("value")
    when (arg.optString("format")) {
        "string" -> utf8Hex(value).removePrefix("0x")
        "hex" -> value.removePrefix("0x")
        "uint64" -> value.toULongOrNull()?.toLong()?.let { n -> (0 until 8).joinToString("") { "%02x".format((n ushr (8 * it)) and 0xff) } }
        else -> null
    }?.ifEmpty { null }
}

/** What [TxSender] asks of the node. */
interface SendNode {
    /** Writes the request once, never again by itself. Throws [RpcError], [SendNotMade] or [SendUnsure]. */
    fun write(method: String, params: JSONArray): Any?

    fun mark(address: String): SendMark

    /** The transactions of [address] in the node's pool, then its last ones in blocks. */
    fun recent(address: String): List<JSONObject>

    fun synced(): Boolean
}

/** The sends whose outcome is unknown, by [SendTrace.key], and the hashes of the confirmed ones, while the app runs. */
class SendMemory {
    class Unsure(val trace: SendTrace, val mark: SendMark, val at: Long)

    private val unsure = HashMap<String, Unsure>()
    private val confirmed = HashSet<String>()
    private val running = HashSet<String>()

    /** Starts the send [key], until [end]; false when it runs already (a second tap). */
    @Synchronized
    fun begin(key: String): Boolean = running.add(key)

    @Synchronized
    fun end(key: String) {
        running.remove(key)
    }

    @Synchronized
    fun unsure(key: String): Unsure? = unsure[key]

    @Synchronized
    fun keep(entry: Unsure) {
        unsure[entry.trace.key] = entry
    }

    @Synchronized
    fun forget(key: String) {
        unsure.remove(key)
    }

    @Synchronized
    fun confirm(hash: String) {
        confirmed += hash.lowercase()
    }

    @Synchronized
    fun known(): Set<String> = confirmed.toSet()

    companion object {
        val shared = SendMemory()
    }
}

/** A transaction with the node: its [hash], and the node's [answer], or the transaction as [found] when the answer was lost. */
class SentTx(val hash: String, val answer: Any?, val found: JSONObject?)

/**
 * Sends a transaction so that it is never sent twice nor said to be refused when it may be sent. When the answer is lost,
 * the transaction is looked for in the node's pool and in the account's last blocks: found, the send succeeded. Not
 * found, it is unknown ([SendUnsure]): the node may still be working on it. The same action asked again then looks for
 * the first, and is not sent for [HOLD_MS]. The calls block, up to a minute without an answer.
 */
class TxSender(
    private val node: SendNode,
    private val memory: SendMemory = SendMemory.shared,
    // Not the phone's date: set back or forward, it would end the wait at once.
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val pause: (Long) -> Unit = Thread::sleep,
) {
    fun send(method: String, params: JSONArray, makeTrace: () -> SendTrace): SentTx {
        val trace = beforeSending(makeTrace)
        if (!memory.begin(trace.key)) throw SendHeld()
        try {
            return send(method, params, trace)
        } finally {
            memory.end(trace.key)
        }
    }

    /**
     * Asked before what a send needs first (a file to store, with its own fee): the hash of a first try whose answer was
     * lost, when the node has it ([send] then says so), or null without one. Throws [SendHeld] as [send] would.
     */
    fun firstTry(makeTrace: () -> SendTrace): String? {
        val trace = beforeSending(makeTrace)
        return beforeSending { earlier(trace.key) }?.getString("hash")
    }

    private fun send(method: String, params: JSONArray, trace: SendTrace): SentTx {
        val mark = beforeSending {
            earlier(trace.key)?.let { throw SendRepeated(settle(trace.key, it), it) }
            node.mark(trace.from)
        }
        val lost = try {
            val answer = node.write(method, params)
            val hash = answerHash(answer)
            if (hash != null) {
                memory.confirm(hash)
                return SentTx(hash, answer, null)
            }
            SendUnsure()
        } catch (e: SendUnsure) {
            e
        }
        val entry = SendMemory.Unsure(trace, mark, now())
        memory.keep(entry)
        val found = search(entry) ?: throw lost
        return SentTx(settle(trace.key, found), null, found)
    }

    /** Runs the reads made before the request: a node that does not answer them was sent nothing. */
    private fun <T> beforeSending(read: () -> T): T = try {
        read()
    } catch (e: SendFailure) {
        throw e
    } catch (e: RpcError) {
        throw e
    } catch (e: Exception) {
        throw SendNotMade(e)
    }

    /** The transaction of the send [key] whose answer was lost, null when there is none or it is over; throws [SendHeld] while it is unknown. */
    private fun earlier(key: String): JSONObject? {
        val earlier = memory.unsure(key) ?: return null
        // Asked before the lists: a transaction the node takes back at the end of a sync is then in them.
        val synced = node.synced()
        find(earlier)?.let { return it }
        if (!synced || now() - earlier.at in 0 until HOLD_MS) throw SendHeld()
        memory.forget(key)
        return null
    }

    private fun settle(key: String, tx: JSONObject): String {
        val hash = tx.getString("hash")
        memory.confirm(hash)
        memory.forget(key)
        return hash
    }

    private fun find(entry: SendMemory.Unsure): JSONObject? = matchSent(node.recent(entry.trace.from), entry.trace, entry.mark, memory.known())

    /** Looks for the transaction of [entry] until [SEARCH_MS] have passed; a lookup without an answer is tried again. */
    private fun search(entry: SendMemory.Unsure): JSONObject? {
        while (true) {
            runCatching { find(entry) }.getOrNull()?.let { return it }
            if (now() - entry.at !in 0 until SEARCH_MS) return null
            pause(SEARCH_PAUSE_MS)
        }
    }

    /** The transaction's hash in the node's answer: the answer itself, or its "hash" (an invitation). */
    private fun answerHash(answer: Any?): String? = (if (answer is JSONObject) answer.optString("hash") else answer as? String)?.ifEmpty { null }

    companion object {
        /** How long a lost send is looked for, and how often. */
        const val SEARCH_MS = 20_000L
        const val SEARCH_PAUSE_MS = 2_000L

        /** How long the same action is not sent again after a send whose outcome is unknown: about 15 blocks. */
        const val HOLD_MS = 5 * 60_000L
    }
}
