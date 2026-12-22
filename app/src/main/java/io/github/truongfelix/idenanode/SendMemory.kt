package io.github.truongfelix.idenanode

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/*
 * The sends whose outcome is unknown ([TxSender]), kept on the phone too: the app may be stopped in the middle of one. A
 * file per address, written before the request goes out, and deleted once nothing is unknown any more. What a send says
 * and to whom is kept only as hashes keyed by the file's own salt ([SendSeal]): enough to know it again.
 */

/** Hashes what is kept of the sends (HMAC-SHA256): the same text gives the same hash with the same [salt] only. */
class SendSeal(val salt: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }) {
    fun of(text: String): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(salt, "HmacSHA256")) }
        return bytesToHex(mac.doFinal(text.toByteArray())).removePrefix("0x")
    }
}

/**
 * A send whose outcome is unknown: its [SendTrace], where [id] (the key), [to], [amount] and [pieces] are hashes; [at] is
 * when it was asked ([TxSender]'s clock), and [date] the phone's date then, only told to the person (0: not known).
 */
data class UnsureSend(
    val id: String,
    val type: String,
    val to: String?,
    val amount: String?,
    val pieces: List<String>,
    val mark: SendMark,
    val at: Long,
    val date: Long = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("type", type).put("to", to ?: JSONObject.NULL).put("amount", amount ?: JSONObject.NULL)
        .put("pieces", JSONArray(pieces)).put("epoch", mark.epoch).put("nonce", mark.nonce).put("at", at).put("date", date)

    companion object {
        fun of(trace: SendTrace, mark: SendMark, at: Long, seal: SendSeal, date: Long = 0) = UnsureSend(
            seal.of(trace.key), trace.type, trace.to?.let { seal.of(it.lowercase()) }, trace.amount?.let { seal.of(amountText(it)) },
            trace.pieces.map { seal.of(it.lowercase()) }, mark, at, date,
        )

        /** The send of [json]; null for one that cannot be read. A field added later must be optional: a send dropped here may be paid twice. */
        fun fromJson(json: JSONObject): UnsureSend? = runCatching {
            fun text(name: String) = if (json.isNull(name)) null else json.getString(name)
            val pieces = json.getJSONArray("pieces")
            UnsureSend(
                json.getString("id"), json.getString("type"), text("to"), text("amount"), (0 until pieces.length()).map { pieces.getString(it) },
                SendMark(json.getInt("epoch"), json.getLong("nonce")), json.getLong("at"), json.optLong("date"),
            )
        }.getOrNull()
    }
}

/** An amount as it is hashed: to the 18 decimals of the chain. */
private fun amountText(amount: BigDecimal): String = amount.setScale(18, RoundingMode.DOWN).toPlainString()

/**
 * The transaction of [sent] among [txs] (bcn_pendingTransactions, bcn_transactions) of [from], or null: made after its
 * mark, since the node gives each new transaction the next nonce, and none of [known], those the node confirmed for
 * other sends. The epoch may have changed between the mark and the request, but not twice: later ones are other sends.
 */
fun matchSent(txs: List<JSONObject>, from: String, sent: UnsureSend, known: Set<String>, seal: SendSeal): JSONObject? = txs.firstOrNull { tx ->
    val epoch = tx.optInt("epoch", -1)
    (epoch == sent.mark.epoch + 1 || epoch == sent.mark.epoch && tx.optLong("nonce") > sent.mark.nonce) &&
        tx.optString("hash").lowercase() !in known &&
        tx.optString("type") == sent.type &&
        tx.optString("from").equals(from, ignoreCase = true) &&
        (sent.to == null || !tx.isNull("to") && seal.of(tx.optString("to").lowercase()) == sent.to) &&
        (sent.amount == null || tx.optString("amount").toBigDecimalOrNull()?.let { seal.of(amountText(it)) } == sent.amount) &&
        (sent.pieces.isEmpty() || payloadParts(tx.optString("payload")).mapTo(HashSet()) { seal.of(it) }.containsAll(sent.pieces))
}

/**
 * What a transaction's [payload] ("0x…") is made of, in hex: the whole of it, and each text or bytes field of the message
 * it is (idena-go's attachments are protobuf messages: a contract call is its method, then each argument).
 */
fun payloadParts(payload: String): List<String> {
    val hex = payload.removePrefix("0x").lowercase()
    val parts = arrayListOf(hex)
    val bytes = runCatching { hexToBytes(hex) }.getOrNull() ?: return parts
    var at = 0
    fun varint(): Long {
        var value = 0L
        var shift = 0
        while (at < bytes.size && shift < 64) {
            val byte = bytes[at++].toLong()
            value = value or ((byte and 0x7f) shl shift)
            if (byte >= 0) return value
            shift += 7
        }
        return -1
    }
    while (at < bytes.size) {
        val tag = varint()
        when ((tag and 7).toInt()) {
            0 -> varint()
            1 -> at += 8
            2 -> {
                val length = varint()
                if (length < 0 || length > bytes.size - at) return parts
                parts += hex.substring(2 * at, 2 * (at + length.toInt()))
                at += length.toInt()
            }
            5 -> at += 4
            else -> return parts
        }
    }
    return parts
}

/**
 * The sends whose outcome is unknown and the hashes of the confirmed ones, by address: in memory, and in the files of
 * [keepIn] while something is unknown. A file that cannot be read counts as none, and one that cannot be written (a full
 * phone) stops no send: that send is then known again only while the app runs.
 */
class SendMemory(private var dir: File? = null) {
    private class Account(val seal: SendSeal, val unsure: LinkedHashMap<String, UnsureSend>, val confirmed: LinkedHashSet<String>)

    private val accounts = HashMap<String, Account>()
    private val running = HashSet<String>()

    /** Keeps the sends in [dir] from now on. Called once, at the app's start. */
    @Synchronized
    fun keepIn(dir: File) {
        this.dir = dir
    }

    fun seal(from: String): SendSeal = account(from).seal

    fun id(trace: SendTrace): String = seal(trace.from).of(trace.key)

    /** Starts the send [id], until [end]; false when it runs already (a second tap). */
    @Synchronized
    fun begin(id: String): Boolean = running.add(id)

    @Synchronized
    fun end(id: String) {
        running.remove(id)
    }

    @Synchronized
    fun unsure(from: String, id: String): UnsureSend? = account(from).unsure[id]

    @Synchronized
    fun unsureOf(from: String, type: String): List<UnsureSend> = account(from).unsure.values.filter { it.type == type }

    /** Keeps [sent], in place of the one of the same id. [now] is the time: the oldest over their wait leave a list too long. */
    @Synchronized
    fun keep(from: String, sent: UnsureSend, now: Long) {
        val account = account(from)
        account.unsure[sent.id] = sent
        val over = account.unsure.values.filter { it.id != sent.id && waited(now, it.at) >= TxSender.HOLD_MS }
        over.take((account.unsure.size - MAX_UNSURE).coerceAtLeast(0)).forEach { account.unsure.remove(it.id) }
        write(from, account)
    }

    /** The send [id] is over: refused or never sent, or with the node as the transaction [hash]. */
    @Synchronized
    fun settle(from: String, id: String, hash: String? = null) {
        val account = account(from)
        hash?.let { account.confirmed += it.lowercase() }
        account.unsure.remove(id)
        write(from, account)
    }

    @Synchronized
    fun known(from: String): Set<String> = account(from).confirmed.toSet()

    @Synchronized
    private fun account(from: String): Account = accounts.getOrPut(from.lowercase()) {
        runCatching { file(from)?.takeIf { it.exists() }?.let { read(JSONObject(it.readText())) } }.getOrNull()
            ?: Account(SendSeal(), LinkedHashMap(), LinkedHashSet())
    }

    private fun file(from: String): File? = dir?.takeIf { isAddress(from) }?.let { File(it, "${from.lowercase()}.json") }

    private fun read(json: JSONObject): Account {
        val salt = hexToBytes(json.getString("salt"))
        require(salt.size == 32) { "not a salt" }
        val unsure = json.getJSONArray("unsure").let { list -> (0 until list.length()).mapNotNull { i -> list.optJSONObject(i)?.let(UnsureSend::fromJson) } }
        val confirmed = json.getJSONArray("confirmed").let { list -> (0 until list.length()).map { list.getString(it) } }
        return Account(SendSeal(salt), unsure.associateByTo(LinkedHashMap()) { it.id }, LinkedHashSet(confirmed))
    }

    /** Writes a new file, on the storage before it takes the old one's place; no file when nothing is unknown. */
    private fun write(from: String, account: Account) {
        val file = file(from) ?: return
        val tmp = File(file.path + ".tmp")
        runCatching {
            if (account.unsure.isEmpty()) {
                file.delete()
                return
            }
            file.parentFile?.mkdirs()
            val json = JSONObject()
                .put("salt", bytesToHex(account.seal.salt))
                .put("unsure", JSONArray(account.unsure.values.map { it.toJson() }))
                .put("confirmed", JSONArray(account.confirmed.toList().takeLast(MAX_CONFIRMED)))
            FileOutputStream(tmp).use {
                it.write(json.toString().toByteArray())
                it.fd.sync()
            }
            tmp.renameTo(file)
        }
        tmp.delete()
    }

    companion object {
        val shared = SendMemory()

        /** The most sends kept, and the most confirmed ones: more than the node is asked for ([SendNode.recent]). */
        private const val MAX_UNSURE = 50
        private const val MAX_CONFIRMED = 100

        /**
         * How long ago [at] was at [now] at least, on a clock that starts at zero with the phone: started again since, the
         * phone has run for less time than has passed. Never more than the truth.
         */
        fun waited(now: Long, at: Long): Long = if (now >= at) now - at else now.coerceAtLeast(0)
    }
}
