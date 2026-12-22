package io.github.truongfelix.idenanode

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.math.BigDecimal

/*
 * The rewards fund chosen for a voting without an owner fee: its contract drops it at the deploy (it keeps one only to
 * reckon the owner's fee), so the phone keeps it until the voting is launched with it.
 */

/** Whether the contract of [form] forgets its rewards fund. */
fun fundIsForgotten(form: NewVotingForm): Boolean = form.ownerFee == 0 && form.rewardsFund.signum() > 0

/** The funds in a saved list (a JSON object, amounts by contract), skipping what cannot be read. */
fun parseFunds(text: String): Map<String, BigDecimal> {
    val json = runCatching { JSONObject(text) }.getOrNull() ?: return emptyMap()
    return json.keys().asSequence().mapNotNull { contract ->
        json.optString(contract).toBigDecimalOrNull()?.takeIf { it.signum() > 0 }?.let { contract to it }
    }.toMap()
}

/** The kept funds (voting_funds.json in the node's folder). The calls touch files: use them off the main thread. */
object VotingFunds {
    private fun file(context: Context) = File(NodeSettings.nodeDir(context), "voting_funds.json")

    private fun all(context: Context): Map<String, BigDecimal> = runCatching { parseFunds(file(context).readText()) }.getOrDefault(emptyMap())

    /** The fund to launch [contract] with, zero when none is kept. */
    fun of(context: Context, contract: String): BigDecimal = all(context)[contract.lowercase()] ?: BigDecimal.ZERO

    @Synchronized
    fun save(context: Context, contract: String, fund: BigDecimal) = write(context, all(context) + (contract.lowercase() to fund))

    /** Forgets the fund of [contract], once launched. */
    @Synchronized
    fun remove(context: Context, contract: String) {
        val funds = all(context)
        if (contract.lowercase() in funds) write(context, funds - contract.lowercase())
    }

    private fun write(context: Context, funds: Map<String, BigDecimal>) {
        val target = file(context)
        val tmp = File(target.path + ".tmp")
        tmp.writeText(JSONObject(funds.mapValues { it.value.toPlainString() }).toString())
        if (!tmp.renameTo(target)) throw IOException("cannot save the rewards fund")
    }
}
