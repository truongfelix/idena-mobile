package io.github.truongfelix.idenanode

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.math.BigDecimal
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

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

/** What the same transaction waits for before it may be sent again. */
enum class HeldFor { Minutes, Sync, Peers }

/** The same transaction was asked again too soon after a [SendUnsure]: nothing more was sent. [waits]: what ends it. */
class SendHeld(val waits: HeldFor = HeldFor.Minutes) : SendFailure(
    t(R.string.wallet_send_held) + " " + when (waits) {
        HeldFor.Minutes -> t(R.string.wallet_send_held_minutes)
        HeldFor.Sync -> t(R.string.wallet_send_held_sync)
        HeldFor.Peers -> t(R.string.wallet_send_held_peers)
    },
)

/**
 * The same transaction was asked again after a [SendUnsure], and the first one is with the node, as [found]: nothing more
 * was sent. [since]: when the first was asked (the phone's date), if that is long ago: the person may now want another one.
 */
class SendRepeated(val hash: String, val found: JSONObject, val since: Long? = null) : SendFailure(
    if (since == null) t(R.string.wallet_send_repeated, hash.take(10))
    else t(R.string.wallet_send_repeated_since, DATE.withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(since)), hash.take(10)),
) {
    private companion object {
        val DATE: DateTimeFormatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    }
}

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
 * sender, [type] (bcn_transaction's name), receiver, amount, and in hex [pieces] of its payload, each the whole of it or a
 * field of it ([payloadParts]). A null is not compared.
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

    /** The transactions of [address] in the node's pool, then those in blocks back to [since] at least. */
    fun recent(address: String, since: SendMark): List<JSONObject>

    /** False also without peers. */
    fun synced(): Boolean

    fun peers(): Int
}

/** A transaction with the node: its [hash], and the node's [answer], or the transaction as [found] when the answer was lost. */
class SentTx(val hash: String, val answer: Any?, val found: JSONObject?)

/**
 * Sends a transaction so that it is never sent twice nor said to be refused when it may be sent. When the answer is lost,
 * the transaction is looked for in the node's pool and in the account's last blocks: found, the send succeeded. Not
 * found, it is unknown ([SendUnsure]): the node may still be working on it. The same action asked again then looks for
 * the first, and is not sent for [HOLD_MS]. A send is kept ([SendMemory]) before its request goes out: the app stopped
 * in between counts as an answer lost. The calls block, up to a minute without an answer.
 */
class TxSender(
    private val node: SendNode,
    private val memory: SendMemory = SendMemory.shared,
    // Not the phone's date: set back or forward, it would end the wait at once. It starts again with the phone
    // ([SendMemory.waited]), and stops while the phone sleeps, as the node does.
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val date: () -> Long = System::currentTimeMillis,
    private val pause: (Long) -> Unit = Thread::sleep,
) {
    fun send(method: String, params: JSONArray, makeTrace: () -> SendTrace): SentTx {
        val trace = beforeSending(makeTrace)
        val id = memory.id(trace)
        if (!memory.begin(id)) throw SendHeld()
        try {
            return send(method, params, trace, id)
        } finally {
            memory.end(id)
        }
    }

    /**
     * Asked before what a send needs first (a file to store, with its own fee): the hash of a first try whose answer was
     * lost, when the node has it ([send] then says so), or null without one. Throws [SendHeld] as [send] would.
     */
    fun firstTry(makeTrace: () -> SendTrace): String? {
        val trace = beforeSending(makeTrace)
        return beforeSending { earlier(trace.from, memory.id(trace)) }?.getString("hash")
    }

    /**
     * Looks once for the sends of [type] from [from] whose answer was lost, none of those under way: [keep] is given each
     * one the node has, which is then over; so is one that a synced node does not have after [HOLD_MS]: never sent, it would
     * be taken for a later one made with another app. Throws when the node does not answer, or what [keep] throws: that send stays.
     */
    fun foundSince(from: String, type: String, keep: (UnsureSend, JSONObject) -> Unit) {
        // Those of a known receiver first: the others match any.
        for (id in memory.unsureOf(from, type).sortedBy { it.to == null }.map { it.id }) {
            if (!memory.begin(id)) continue
            try {
                val sent = memory.unsure(from, id) ?: continue
                // Asked before the lists, as in [earlier].
                val over = SendMemory.waited(now(), sent.at) >= HOLD_MS && node.synced()
                val tx = find(from, sent)
                if (tx == null) {
                    if (over) memory.settle(from, id)
                    continue
                }
                keep(sent, tx)
                settle(from, id, tx)
            } finally {
                memory.end(id)
            }
        }
    }

    private fun send(method: String, params: JSONArray, trace: SendTrace, id: String): SentTx {
        val from = trace.from
        val mark = beforeSending {
            val first = memory.unsure(from, id)
            earlier(from, id)?.let { throw SendRepeated(settle(from, id, it), it, first?.date?.takeUnless { asked -> asked == 0L || date() - asked in 0 until SAME_MS }) }
            node.mark(from)
        }
        // Before the request: stopped after it, the app would not know that it was sent.
        val asked = UnsureSend.of(trace, mark, now(), memory.seal(from), date())
        memory.keep(from, asked, asked.at)
        val lost = try {
            val answer = node.write(method, params)
            val hash = answerHash(answer)
            if (hash != null) {
                memory.settle(from, id, hash)
                return SentTx(hash, answer, null)
            }
            SendUnsure()
        } catch (e: SendUnsure) {
            e
        } catch (e: IOException) {
            // Refused, or never written.
            memory.settle(from, id)
            throw e
        }
        val unsure = asked.copy(at = now())
        memory.keep(from, unsure, unsure.at)
        val found = search(from, unsure) ?: throw lost
        return SentTx(settle(from, id, found), null, found)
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

    /** The transaction of the send [id] whose answer was lost, null when there is none or it is over; throws [SendHeld] while it is unknown. */
    private fun earlier(from: String, id: String): JSONObject? {
        val earlier = memory.unsure(from, id) ?: return null
        // Asked before the lists: a transaction the node takes back at the end of a sync is then in them.
        val synced = node.synced()
        find(from, earlier)?.let { return it }
        if (!synced) throw SendHeld(if (runCatching { node.peers() }.getOrNull() == 0) HeldFor.Peers else HeldFor.Sync)
        if (SendMemory.waited(now(), earlier.at) < HOLD_MS) throw SendHeld()
        memory.settle(from, id)
        return null
    }

    private fun settle(from: String, id: String, tx: JSONObject): String {
        val hash = tx.getString("hash")
        memory.settle(from, id, hash)
        return hash
    }

    private fun find(from: String, sent: UnsureSend): JSONObject? = matchSent(node.recent(from, sent.mark), from, sent, memory.known(from), memory.seal(from))

    /** Looks for the transaction of [sent] until [SEARCH_MS] have passed; a lookup without an answer is tried again. */
    private fun search(from: String, sent: UnsureSend): JSONObject? {
        while (true) {
            runCatching { find(from, sent) }.getOrNull()?.let { return it }
            if (now() - sent.at !in 0 until SEARCH_MS) return null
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

        /** How long the same action asked again is taken for the same try, by the phone's date; after, for a new one maybe. */
        const val SAME_MS = 60 * 60_000L
    }
}
