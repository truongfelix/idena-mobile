package io.github.truongfelix.idenanode

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** A sent transaction in a block: the block's [height], and the contract's [error] when it refused the call. */
data class InBlock(val height: Long, val error: String?)

/** What [waitForBlock] asks the node about a sent transaction. */
interface TxLookup {
    /** The transaction (bcn_transaction), or null when the node does not know it. */
    fun transaction(hash: String): JSONObject?

    /** The height of block [blockHash]. */
    fun blockHeight(blockHash: String): Long

    /** The receipt of a contract call (bcn_txReceipt), or null without one. */
    fun receipt(hash: String): JSONObject?

    /** Whether the node is on at all: while it is not, it is not asked. */
    fun nodeOn(): Boolean = true

    /**
     * Whether the node is synced. Until then a transaction it does not list is not dropped: the node keeps those sent on
     * the disk (txs.json) and takes them back once synced.
     */
    fun synced(): Boolean = true
}

/** How often a sent transaction is looked up until it is in a block. */
const val BLOCK_POLL_MS = 10_000L

/** Lookups in a row that find nothing before a sent transaction counts as dropped by the node. */
const val UNKNOWN_LOOKUPS = 3

/**
 * Waits until the node has the transaction [hash] in a block, looking it up every [BLOCK_POLL_MS]: its block
 * and the contract's verdict, or null once the node no longer knows it ([UNKNOWN_LOOKUPS] lookups in a row
 * find nothing while it is synced). A lookup that fails (the node restarting) is tried again. While sync is off the wait
 * goes on without asking the node. The lookups block: run it on an IO thread.
 */
suspend fun waitForBlock(lookup: TxLookup, hash: String, pause: suspend (Long) -> Unit = { delay(it) }): InBlock? {
    var unknown = 0
    while (true) {
        if (!lookup.nodeOn()) {
            unknown = 0
            pause(BLOCK_POLL_MS)
            continue
        }
        try {
            val tx = lookup.transaction(hash)
            if (tx == null) {
                if (lookup.synced()) unknown++ else unknown = 0
                if (unknown >= UNKNOWN_LOOKUPS) return null
            } else {
                unknown = 0
                val blockHash = tx.optString("blockHash")
                if (blockHash.removePrefix("0x").any { it != '0' }) {
                    val height = lookup.blockHeight(blockHash)
                    val receipt = runCatching { lookup.receipt(hash) }.getOrNull()
                    val error = receipt?.takeUnless { it.optBoolean("success", true) }?.let { it.optString("error").ifEmpty { t(R.string.wallet_tx_contract_refused) } }
                    return InBlock(height, error)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The node restarting, say: asked again.
            unknown = 0
        }
        pause(BLOCK_POLL_MS)
    }
}

/** [TxLookup] through the RPC of the app's node, while sync is on. */
class NodeTxLookup(private val context: Context) : TxLookup {
    private val rpc = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))

    override fun nodeOn(): Boolean = NodeSettings.isSyncEnabled(context)

    override fun synced(): Boolean = rpc.synced()

    override fun transaction(hash: String): JSONObject? = rpc.call("bcn_transaction", JSONArray().put(hash)) as? JSONObject

    override fun blockHeight(blockHash: String): Long =
        (rpc.call("bcn_block", JSONArray().put(blockHash)) as? JSONObject)?.getLong("height") ?: throw IOException("block $blockHash is missing")

    override fun receipt(hash: String): JSONObject? = rpc.call("bcn_txReceipt", JSONArray().put(hash)) as? JSONObject
}

/** How a screen ends its message when the node no longer has a sent transaction ([waitUntilMined] false). */
val NOT_SENT: String get() = t(R.string.wallet_tx_not_sent_reason)

/**
 * Waits until the node has the transaction [hash] in a block ([waitForBlock]): true then, false once the node
 * no longer has it (it never came in a block).
 */
internal suspend fun waitUntilMined(context: Context, hash: String): Boolean = withContext(Dispatchers.IO) {
    waitForBlock(NodeTxLookup(context), hash) != null
}
