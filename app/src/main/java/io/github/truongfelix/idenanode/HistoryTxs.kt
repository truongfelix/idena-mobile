package io.github.truongfelix.idenanode

import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import org.json.JSONObject

/*
 * What the History makes of the transactions: what each one moved for the account, the filters, the months, the pages
 * put together, and the file they are saved in. Plain functions, tested on the JVM.
 */

/** What a transaction did to the account's coins. */
enum class TxMove {
    /** Coins came to the balance. */
    Received,

    /** Coins left the balance, for someone else, a contract or the fire. */
    Sent,

    /** From the balance to the account's own stake: the coins stay the account's. */
    OwnStake,

    /** Someone else added to the account's stake. */
    StakeReceived,

    /** Sent to itself: only the fee is gone. */
    Itself,

    /** Coins moved with it (a stake given back or burned, what an invitation held), but the transaction does not say how many. */
    Untold,

    /** Nothing but the fee. */
    None,
}

private fun String?.isSame(address: String) = this != null && equals(address, ignoreCase = true)

/** Whether [address] sent it, and so paid its fee. */
fun HistoryTx.sentBy(address: String): Boolean = from.isSame(address)

/** What it moved for [address], as the node applies each type (idena-go's applyTxOnState). */
fun HistoryTx.move(address: String): TxMove {
    val mine = sentBy(address)
    val toMe = to.isSame(address)
    return when (type) {
        "activation" -> if (mine && toMe) TxMove.None else TxMove.Untold
        "kill", "killDelegator" -> TxMove.Untold
        // It burns the invitee's stake; the inviter gets an invitation back, no coins.
        "killInvitee" -> if (toMe) TxMove.Untold else TxMove.None
        else -> when {
            refused || amount.signum() == 0 -> TxMove.None
            type == "send" || type == "invite" -> if (mine && toMe) TxMove.Itself else if (mine) TxMove.Sent else TxMove.Received
            type == "replenishStake" -> if (mine && toMe) TxMove.OwnStake else if (mine) TxMove.Sent else TxMove.StakeReceived
            type == "burn" || type in CONTRACT_TYPES -> if (mine) TxMove.Sent else TxMove.None
            else -> TxMove.None
        }
    }
}

/** The sign before its amount, seen from [address]: none for what stays the account's. */
fun HistoryTx.sign(address: String): String = when (move(address)) {
    TxMove.Received, TxMove.StakeReceived -> "+"
    TxMove.Sent -> "-"
    else -> ""
}

/** An [amount] of a list: at most 4 decimals, but all of them when it would else show as 0. */
fun listAmount(amount: BigDecimal): String {
    val short = idna(amount.toPlainString())
    return if (amount.signum() != 0 && short == idna("0")) exactIdna(amount) else short
}

private val identityTypes = setOf(
    "activation", "invite", "killInvitee", "kill", "killDelegator", "submitFlip", "deleteFlip", "submitAnswersHash", "submitShortAnswers",
    "submitLongAnswers", "evidence", "changeProfile", "online", "delegate", "undelegate", "replenishStake",
)

/** The kinds of transactions one can ask for; one can be of several (an invitation with coins is sent, and the identity's). */
enum class TxFilter { All, Received, Sent, Identity, Contracts }

/** Whether [filter] keeps the transaction, seen from [address]. */
fun HistoryTx.matches(filter: TxFilter, address: String): Boolean = when (filter) {
    TxFilter.All -> true
    TxFilter.Received -> when (move(address)) {
        TxMove.Received, TxMove.StakeReceived -> true
        TxMove.Untold -> type == "activation" && to.isSame(address)
        else -> false
    }
    TxFilter.Sent -> move(address) == TxMove.Sent || move(address) == TxMove.Itself
    TxFilter.Identity -> type in identityTypes
    TxFilter.Contracts -> type in CONTRACT_TYPES
}

/** [txs], the newest first, by month in [zone]. */
fun byMonth(txs: List<HistoryTx>, zone: ZoneId): List<Pair<YearMonth, List<HistoryTx>>> =
    txs.groupBy { YearMonth.from(Instant.ofEpochSecond(it.timestamp).atZone(zone)) }.toList()

/** The transactions loaded, the newest first, and the [token] of the page after them (null: there is none). */
data class TxPages(val txs: List<HistoryTx> = emptyList(), val token: String? = null)

/** With the older [page] after them, and [next] the token after it. */
fun TxPages.older(page: List<HistoryTx>, next: String?): TxPages {
    val known = txs.mapTo(HashSet()) { it.hash }
    return TxPages(txs + page.filter { known.add(it.hash) }, next)
}

/**
 * With the newest [page] read again, [next] the token after it: before what it follows on from, else, when so many
 * came that they do not meet, in place of all. The receipts known stay.
 */
fun TxPages.newest(page: List<HistoryTx>, next: String?): TxPages {
    val receipts = txs.mapNotNull { tx -> tx.receipt?.let { tx.hash to it } }.toMap()
    val fresh = withReceipts(page.distinctBy { it.hash }, receipts)
    val hashes = fresh.mapTo(HashSet()) { it.hash }
    val met = txs.indexOfLast { it.hash in hashes }
    if (met < 0) return TxPages(fresh, next)
    val rest = txs.drop(met + 1)
    // Nothing kept after the page: its own token says what comes next.
    return if (rest.isEmpty()) TxPages(fresh, next) else TxPages(fresh + rest, token)
}

/** The comment of a transfer: its payload as UTF-8 text, null without one or when it is no text. */
fun HistoryTx.comment(): String? {
    if (type != "send" || payload.length <= 2) return null
    val text = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(hexToBytes(payload))).toString()
    } catch (e: CharacterCodingException) {
        return null
    } catch (e: IllegalArgumentException) {
        return null
    }
    // Control and direction characters could make it look like something else.
    return text.filterNot { it != '\n' && (it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt()) }.trim().ifEmpty { null }
}

/** [tx] as text, to keep the open one through a recreated screen; read back with [txFromText]. */
fun txToText(tx: HistoryTx): String = JSONObject()
    .put("hash", tx.hash).put("type", tx.type).put("payload", tx.payload).put("from", tx.from).put("to", tx.to ?: JSONObject.NULL)
    .put("amount", tx.amount.toPlainString()).put("usedFee", tx.fee.toPlainString()).put("tips", tx.tips.toPlainString())
    .put("epoch", tx.epoch).put("timestamp", tx.timestamp)
    .also { json ->
        tx.receipt?.let {
            json.put("receipt", JSONObject().put("gasCost", it.gasCost.toPlainString()).put("success", !it.refused).put("method", it.method).put("error", it.error))
        }
    }
    .toString()

fun txFromText(text: String): HistoryTx? = runCatching {
    val json = JSONObject(text)
    historyTx(json).copy(receipt = parseContractReceipt(json.optJSONObject("receipt")))
}.getOrNull()

/**
 * A cell of a CSV file (RFC 4180): quoted when it holds a separator, a quote or a new line. A text that a spreadsheet
 * would run as a formula gets an apostrophe in front, which makes it a text there.
 */
fun csvCell(text: String): String {
    val safe = if (text.firstOrNull() in listOf('=', '+', '-', '@', '\t', '\r', '\n')) "'$text" else text
    return if (safe.any { it == ',' || it == ';' || it == '"' || it == '\n' || it == '\r' }) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
}

/** The columns of [transactionsCsv]: in English whatever the app's language, so that a file always reads the same. */
private val CSV_COLUMNS = listOf(
    "date_utc", "type", "received_idna", "sent_idna", "to_own_stake_idna", "fee_idna", "from", "to", "epoch", "result", "note", "hash",
)

/**
 * [txs] of [address] as a CSV file: UTC dates (ISO 8601), exact amounts with a point, no unit. The fee, with the gas
 * and the tip, stands only where the account paid it; a transfer to itself is both received and sent. The note says what
 * the transaction does not tell.
 */
fun transactionsCsv(txs: List<HistoryTx>, address: String): String = buildString {
    fun line(cells: List<String>) = append(cells.joinToString(",") { csvCell(it) }).append("\r\n")
    line(CSV_COLUMNS)
    txs.forEach { tx ->
        val move = tx.move(address)
        val amount = plain(tx.amount)
        fun amountIf(vararg moves: TxMove) = if (move in moves) amount else ""
        val fee = if (tx.sentBy(address)) plain(tx.totalFee + tx.tips) else ""
        val note = when {
            tx.needsReceipt -> "result and gas not known: the fee is without the gas"
            move == TxMove.Untold -> "it also moved coins: the amount is not in the transaction"
            move == TxMove.StakeReceived -> "added to the stake by someone else"
            else -> ""
        }
        val result = if (tx.needsReceipt) "unknown" else if (tx.refused) "refused" else "done"
        line(
            listOf(
                Instant.ofEpochSecond(tx.timestamp).toString(), tx.type, amountIf(TxMove.Received, TxMove.Itself), amountIf(TxMove.Sent, TxMove.Itself),
                amountIf(TxMove.OwnStake, TxMove.StakeReceived), fee, tx.from, tx.to.orEmpty(), tx.epoch.toString(), result, note, tx.hash,
            ),
        )
    }
}

private fun plain(value: BigDecimal): String = if (value.signum() == 0) "0" else value.stripTrailingZeros().toPlainString()
