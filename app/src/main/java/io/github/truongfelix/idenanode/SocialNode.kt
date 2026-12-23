package io.github.truongfelix.idenanode

import android.content.Context
import android.net.ConnectivityManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.concurrent.atomic.AtomicLong

/**
 * The blocks one bcn_blocksWithAddress call checks (at most api.MaxBlocksWithAddressRange, 100,000): on the
 * phone it reads about 4,000 headers a second (10,000 in 2.3 s, 30,000 in 11.7 s), so a call stays short
 * and "Scan blocks" stops quickly.
 */
private const val FILTER_BATCH = 10_000L

/**
 * The blocks one bcn_contractCalls call reads: the node reads 8 bodies at once, each up to 30 s when it fetches
 * it from its peers, so that one call stays within the node's minute (its HTTP write timeout).
 */
const val BLOCKS_PER_CALL = 8

/**
 * idena.social through the phone's node: bcn_blocksWithAddress picks the blocks with a transaction to a
 * contract version from their headers' transaction filters, bcn_contractCalls reads those calls (sender,
 * method, argument, whether the contract accepted it) from the bodies, which the node fetches from its peers
 * when it does not have them.
 */
class NodeSocialSource(private val rpc: NodeRpc) : SocialSource {
    override fun batchSize(): Long = FILTER_BATCH

    override fun head(): Long = headBlock().first

    /** The node's head block: its height and time (seconds). */
    fun headBlock(): Pair<Long, Long> = (rpc.call("bcn_lastBlock") as JSONObject).let { it.getLong("height") to it.getLong("timestamp") }

    override fun calls(from: Long, to: Long, version: SocialVersion): BlockCalls {
        val found = rpc.call(
            "bcn_blocksWithAddress",
            JSONArray().put(JSONObject().put("address", version.address).put("from", from).put("to", to)),
            readTimeoutMs = 70_000,
        ) as? JSONArray ?: JSONArray()
        val heights = (0 until found.length()).map { found.getLong(it) }
        val calls = JSONArray()
        for (chunk in heights.chunked(BLOCKS_PER_CALL)) {
            val page = rpc.call(
                "bcn_contractCalls",
                // Contract v7's calls are read from their events (SocialV17.kt).
                JSONArray().put(
                    JSONObject().put("contract", version.address).put("heights", JSONArray(chunk))
                        .apply { if (version.format == CallFormat.V17) put("events", true) },
                ),
                readTimeoutMs = 70_000,
            ) as? JSONArray ?: continue
            for (i in 0 until page.length()) calls.put(page.get(i))
        }
        return callsToActivity(calls, version)
    }

    override fun authors(version: SocialVersion): Map<Long, String> {
        // Contract v7's posts carry their ids in their events: it keeps no "p:" map to read.
        if (version.format == CallFormat.V17) return emptyMap()
        val authors = HashMap<Long, String>()
        val seen = HashSet<String>()
        var token: String? = null
        do {
            val page = rpc.call(
                "contract_iterateMap",
                JSONArray().put(version.address).put("p:").put(token ?: JSONObject.NULL).put("hex").put("hex").put(100),
            ) as? JSONObject ?: break
            page.optJSONArray("items")?.let { authors += postAuthors(it) }
            token = nextPageToken(page.opt("continuationToken"))
            // A token seen before would start the same pages again.
            if (token != null && !seen.add(token)) throw IOException("contract_iterateMap repeats its pages")
        } while (token != null)
        return authors
    }

    /** The identity state of each address (Human, Verified...), in one request. */
    fun identityStates(addresses: List<String>): Map<String, AuthorIdentity> =
        addresses.zip(rpc.batch("dna_identity", addresses.map { JSONArray().put(it) }))
            .associate { (address, identity) ->
                val json = identity as? JSONObject
                address to AuthorIdentity(json?.optString("state") ?: "", json?.optInt("age") ?: 0, json?.optString("stake")?.toDoubleOrNull() ?: 0.0)
            }

    /** The state, age and stake of [address]'s identity. */
    fun identity(address: String): ProfileIdentity =
        ProfileIdentity.fromJson(rpc.call("dna_identity", JSONArray().put(address)) as JSONObject)

    /** The identities of [addresses] in one request (a JSON-RPC batch), by lowercase address. */
    fun identities(addresses: List<String>): Map<String, ProfileIdentity> {
        val list = addresses.map { it.lowercase() }.distinct()
        if (list.isEmpty()) return emptyMap()
        return list.zip(rpc.batch("dna_identity", list.map { JSONArray().put(it) }))
            .associate { (address, json) -> address to ProfileIdentity.fromJson(json as? JSONObject ?: JSONObject()) }
    }
}

/** The fee of a post as the node estimates it, and the most it may cost (the transaction's max fee). */
data class PostFee(val fee: BigDecimal, val maxFee: BigDecimal)

/**
 * A call of the idena.social contract: [method] with its one JSON [argument] and [amount] iDNA sent, as
 * idena.social makes them (a post sends [SocialPosting.POST_AMOUNT], a tip the tipped amount). Another
 * [contract] takes its calls the same way (the profiles contract, [ProfileCalls]); a call without argument
 * (null) sends none.
 */
data class SocialCall(
    val method: String,
    val argument: String?,
    val amount: String,
    val contract: String = SOCIAL_CONTRACT,
    /** Arguments of their own formats (format to value), in place of [argument]: contract v7's likes and messages. */
    val args: List<Pair<String, String>>? = null,
)

/** Whether the call deletes, hides or bans: its Send is written in the error color. */
val SocialCall.endsSomething: Boolean
    get() = method in setOf("deletePost", "banTransaction", "banTransactions", "ban", "revokeVouches")

/** [call]'s arguments for contract_call: its own formats, its JSON argument as a string, or none. */
fun callArgList(call: SocialCall): JSONArray {
    call.args?.let { list ->
        return JSONArray(list.mapIndexed { i, (format, value) -> JSONObject().put("index", i).put("format", format).put("value", value) })
    }
    return call.argument?.let { JSONArray().put(JSONObject().put("index", 0).put("format", "string").put("value", it)) } ?: JSONArray()
}

/** [postId] when it is a v7 post id (1 to 2^53 - 1), else throws: an older post is read only. */
fun v17PostId(postId: Long): Long = postId.takeIf { it in 1 until (1L shl 53) } ?: throw IllegalArgumentException("not a post id: $postId")

/** Calling idena.social with the node's key: posts (makePost) and tips (sendTip). */
class SocialPosting(private val rpc: NodeRpc) {
    private fun callArgs(from: String, call: SocialCall, maxFee: BigDecimal?): JSONArray {
        val args = JSONObject()
            .put("from", from)
            .put("contract", call.contract)
            .put("method", call.method)
            .put("amount", call.amount)
            .put("args", callArgList(call))
        maxFee?.let { args.put("maxFee", it.toPlainString()) }
        return JSONArray().put(args)
    }

    /**
     * The node's dry run of [call] from [from] (its receipt). Throws with the first refusal, of the call or of any
     * promise or callback it made ([receiptErrors]): a callback runs after the call, in the same transaction.
     */
    fun estimateReceipt(from: String, call: SocialCall): JSONObject {
        val receipt = rpc.call("contract_estimateCall", callArgs(from, call, null)) as JSONObject
        receiptErrors(receipt).firstOrNull()?.let { throw ContractRefusal(it) }
        return receipt
    }

    /**
     * The fee of posting [argument] from [from], from a dry run of the call by the node. The max fee is
     * twice the estimate, as the node's own margin for plain transactions: the gas price may change
     * before the post is in a block, and only the fee actually used is taken. Throws with the node's
     * reason (e.g. insufficient funds) or the contract's.
     */
    fun estimate(from: String, call: SocialCall): PostFee {
        val receipt = rpc.call("contract_estimateCall", callArgs(from, call, null)) as JSONObject
        if (!receipt.optBoolean("success")) throw ContractRefusal(receipt.optString("error").ifEmpty { t(R.string.social_error_contract_refused) })
        val fee = BigDecimal(receipt.optString("txFee", "0")) + BigDecimal(receipt.optString("gasCost", "0"))
        return PostFee(fee, (fee * BigDecimal(2)).setScale(6, RoundingMode.UP))
    }

    /** Sends the call; returns the transaction hash. [key] names the action when the call differs at each try (an encrypted message). */
    fun send(from: String, call: SocialCall, maxFee: BigDecimal, key: String? = null): String {
        val params = callArgs(from, call, maxFee)
        return rpc.send("contract_call", params) { callTrace(params, key ?: sendKey(call)) }
    }

    /**
     * As [send]; a first try whose answer was lost and that the node has counts as sent, [first] is told of it. One of long
     * ago does not: the same text may be meant once more, and is not to leave the editor unsent.
     */
    fun sendOnce(from: String, call: SocialCall, maxFee: BigDecimal, key: String?, first: (SendRepeated) -> Unit): String = try {
        send(from, call, maxFee, key)
    } catch (e: SendRepeated) {
        if (e.since != null) throw e
        first(e)
        e.hash
    }

    /** A first try of [send] whose answer was lost ([TxSender.firstTry]). */
    fun firstTry(from: String, call: SocialCall, maxFee: BigDecimal, key: String? = null): String? =
        rpc.firstTry { callTrace(callArgs(from, call, maxFee), key ?: sendKey(call)) }

    /** The spendable balance of [address] in iDNA. */
    fun balance(address: String): BigDecimal =
        BigDecimal((rpc.call("dna_getBalance", JSONArray().put(address)) as JSONObject).optString("balance", "0"))

    /** The network's fee per gas, in the smallest unit (10^-18 iDNA). */
    fun feePerGas(): BigDecimal = BigDecimal(rpc.call("bcn_feePerGas").toString())

    /** The CID [bytes] get once added to IPFS, computed by the node without adding them. */
    fun cid(bytes: ByteArray): String = rpc.call("ipfs_cid", JSONArray().put(bytesToHex(bytes))) as String

    /** The senders' public keys of the calls in block [height] (bcn_contractCalls, [publicKeyHex]). */
    fun callKeysAt(height: Long): Map<String, String> {
        val contract = versionAt(height)?.address ?: SOCIAL_CONTRACT
        val calls = rpc.call(
            "bcn_contractCalls",
            JSONArray().put(JSONObject().put("contract", contract).put("heights", JSONArray().put(height))),
            readTimeoutMs = 70_000,
        ) as? JSONArray ?: return emptyMap()
        val keys = HashMap<String, String>()
        for (call in calls.objects()) publicKeyHex(call.optString("senderPubKey"))?.let { keys[call.getString("from").lowercase()] = it }
        return keys
    }

    /** [address]'s public key as `dna_identity` gives it (hex, no 0x); empty when the node knows none. */
    fun publicKey(address: String): String =
        (rpc.call("dna_identity", JSONArray().put(address)) as? JSONObject)?.optString("pubkey").orEmpty().removePrefix("0x")

    /** The parts of a private message: [plain] encrypted for the account, then for each of [publicKeys] (social_encrypt). */
    fun encrypt(publicKeys: List<String>, plain: String): List<String> {
        val args = JSONObject().put("publicKeys", JSONArray(publicKeys.map { "0x$it" })).put("message", plain)
        val parts = rpc.call("social_encrypt", JSONArray().put(args), readTimeoutMs = 30_000) as JSONArray
        return (0 until parts.length()).map { parts.getString(it) }
    }

    /**
     * The fee of storing [size] bytes under [cid] on IPFS from [from] (a storeToIpfs transaction), from a
     * dry run by the node, which also checks the balance. Throws with the node's reason.
     */
    fun estimateStore(from: String, cid: String, size: Int): BigDecimal {
        val args = JSONObject().put("type", STORE_TO_IPFS_TX).put("from", from).put("payload", bytesToHex(storeToIpfsPayload(cid, size)))
        val result = rpc.call("bcn_estimateTx", JSONArray().put(args)) as JSONObject
        return BigDecimal(result.optString("txFee", "0"))
    }

    /** Adds [bytes] to the node's IPFS, pinned; returns their CID. */
    fun add(bytes: ByteArray): String =
        rpc.call("ipfs_add", JSONArray().put(bytesToHex(bytes)).put(true), readTimeoutMs = 180_000) as String

    /**
     * Sends the storeToIpfs transaction of [cid] (added before): the network's nodes keep the file. The node
     * sets the nonce and a max fee of twice the fee. Returns the transaction hash; asked again after a lost answer, that
     * of the first when the node has it.
     */
    fun store(cid: String): String = try {
        rpc.send("dna_storeToIpfs", JSONArray().put(JSONObject().put("cid", cid))) {
            val from = rpc.call("dna_getCoinbaseAddr") as String
            SendTrace("${from.lowercase()}:store:$cid", from, "storeToIpfs", pieces = listOf(bytesToHex(cidBytes(cid)).removePrefix("0x")))
        }
    } catch (e: SendRepeated) {
        e.hash
    } catch (e: SendUnsure) {
        throw StoreUnsure(e)
    }

    companion object {
        /** What goes with a post: nothing (contract v7 keeps what is sent with anything but a tip, as the website, Q-70). */
        const val POST_AMOUNT = "0"

        fun post(argument: String) = SocialCall("makePost", argument, POST_AMOUNT)

        /** A like or unlike of v7 post [postId]: its id as a uint64, not JSON. */
        fun like(postId: Long, like: Boolean = true) =
            SocialCall(if (like) "like" else "unlike", null, "0", args = listOf("uint64" to v17PostId(postId).toString()))

        /** The deletion of the account's own v7 post [postId]. */
        fun deletePost(postId: Long) = SocialCall("deletePost", "{\"postId\":\"${v17PostId(postId)}\"}", "0")

        /** A tip of [amount] iDNA (decimals allowed) to v7 post [postId]'s author: exactly the tip is sent. */
        fun tip(postId: Long, amount: BigDecimal) =
            SocialCall("sendTip", sendTipArgument(v17PostId(postId), amount), amount.stripTrailingZeros().toPlainString())

        /** What idena.social sends with a private message. */
        const val MESSAGE_AMOUNT = "0.00002"

        fun message(argument: String) = SocialCall("sendMessage", argument, MESSAGE_AMOUNT)

        /**
         * A message of contract v7 (SocialMessageFormat.kt): the website's '{}' first, then [content] as raw bytes; sent
         * with no coins, as the website (Q-70). [isPublic]: sendPublicMessage, else sendMessage.
         */
        fun message17(content: ByteArray, isPublic: Boolean) = SocialCall(
            if (isPublic) "sendPublicMessage" else "sendMessage", null, POST_AMOUNT,
            args = listOf("string" to "{}", "hex" to bytesToHex(content)),
        )


        /** The type of a storeToIpfs transaction (types.StoreToIpfsTx). */
        private const val STORE_TO_IPFS_TX = 0x15
    }
}

/** The scan kept in the app's files ([SocialCache]) and the "Scan blocks" choice. */
object SocialStore {
    private fun dir(context: Context): File = File(context.filesDir, "social").also { it.mkdirs() }
    /**
     * The scan of contract v7. The scan of v12 stays in the file builds before v7 saved it ([v12File]): such a build,
     * after a downgrade, goes on from it instead of reading the whole history again (it drops a scan of another
     * contract), and this build reads it once, while it has no scan of its own.
     */
    private fun cacheFile(context: Context) = File(dir(context), "idena-social-v17.json")
    private fun v12File(context: Context) = File(dir(context), "idena-social.json")
    private fun scanOffFile(context: Context) = File(dir(context), "scan_off")

    fun load(context: Context): SocialCache? = read(cacheFile(context)) ?: read(v12File(context))

    private fun read(file: File): SocialCache? = runCatching { SocialCache.fromJson(JSONObject(file.readText())) }.getOrNull()

    /** Writes a new file and renames it over the old one, so a stop mid-write keeps the previous scan. */
    fun save(context: Context, cache: SocialCache) {
        val file = cacheFile(context)
        val tmp = File(file.parentFile, file.name + ".tmp")
        try {
            tmp.bufferedWriter().use(cache::writeTo)
            if (!tmp.renameTo(file)) throw IOException(t(R.string.social_error_save_scan))
        } finally {
            tmp.delete()
        }
    }

    /** "Scan blocks": on until unselected. */
    fun isScanning(context: Context): Boolean = !scanOffFile(context).exists()

    fun setScanning(context: Context, enabled: Boolean) {
        val file = scanOffFile(context)
        if (enabled) file.delete() else file.createNewFile()
    }

    private fun notifyOffFile(context: Context) = File(dir(context), "notify_off")
    private fun seenFile(context: Context) = File(dir(context), "activity_seen")

    /** The kinds of activity that notify: all at first; the file lists those turned off. */
    fun notifyKinds(context: Context): Set<NotifyKind> {
        val off = runCatching { notifyOffFile(context).readLines() }.getOrDefault(emptyList()).toSet()
        return NotifyKind.entries.filter { it.name !in off }.toSet()
    }

    fun setNotifyKinds(context: Context, kinds: Set<NotifyKind>) {
        notifyOffFile(context).writeText(NotifyKind.entries.filter { it !in kinds }.joinToString("\n") { it.name })
    }

    /**
     * The block through which the Activity was seen; null before the first scan, and below the history's first block
     * (seen through a scan started at the node's first block, which [SocialCache.fromJson] drops: its new scan's
     * history would all be news).
     */
    fun seenThrough(context: Context): Long? =
        runCatching { seenFile(context).readText().trim().toLong() }.getOrNull()?.takeIf { it >= HISTORY_START }

    fun setSeenThrough(context: Context, height: Long) {
        seenFile(context).writeText(height.toString())
    }

    private fun picturesFile(context: Context) = File(dir(context), "pictures_in_posts")

    /** The Social setting "Pictures in posts": Show until changed. */
    fun picturesMode(context: Context): PicturesMode = PicturesMode.of(runCatching { picturesFile(context).readText().trim() }.getOrNull())

    fun setPicturesMode(context: Context, mode: PicturesMode) {
        picturesFile(context).writeText(mode.name)
    }

    private fun topicsFile(context: Context) = File(dir(context), "topics_followed")

    /** The topics followed, kept on the phone only: one name per line. */
    fun followedTopics(context: Context): Set<String> =
        runCatching { topicsFile(context).readLines() }.getOrDefault(emptyList()).mapNotNull { topicOf(TOPIC_PREFIX + it.trim()) }.toSet()

    fun setFollowedTopics(context: Context, topics: Set<String>) {
        topicsFile(context).writeText(topics.sorted().joinToString("\n"))
    }

    private fun hiddenWordsFile(context: Context) = File(dir(context), "hidden_words")

    /** The hidden words ([WordFilter]), kept on the phone only: one per line. */
    fun hiddenWords(context: Context): Set<String> =
        runCatching { hiddenWordsFile(context).readLines() }.getOrDefault(emptyList()).mapNotNull(::cleanHiddenWord).toSet()

    fun setHiddenWords(context: Context, words: Set<String>) {
        hiddenWordsFile(context).writeText(words.sorted().joinToString("\n"))
    }

    private fun hiddenPostsFile(context: Context) = File(dir(context), "hidden_posts")

    /** The posts hidden one by one ([Hiding.posts]): one transaction hash per line. */
    fun hiddenPosts(context: Context): Set<String> =
        runCatching { hiddenPostsFile(context).readLines() }.getOrDefault(emptyList()).mapNotNull(::txHashOf).toSet()

    fun setHiddenPosts(context: Context, hashes: Set<String>) {
        hiddenPostsFile(context).writeText(hashes.sorted().joinToString("\n"))
    }

    private fun savedPostsFile(context: Context) = File(dir(context), "saved_posts")

    /** The transaction hashes of the posts saved, lowercase, in the order saved. */
    fun savedPosts(context: Context): List<String> =
        runCatching { savedPostsFile(context).readLines() }.getOrDefault(emptyList()).mapNotNull(::txHashOf).distinct()

    fun setSavedPosts(context: Context, hashes: List<String>) {
        savedPostsFile(context).writeText(hashes.joinToString("\n"))
    }

    private fun blockedTopicsFile(context: Context) = File(dir(context), "topics_blocked")

    /** The topics blocked ([Hiding.topics]): one name per line. */
    fun blockedTopics(context: Context): Set<String> =
        runCatching { blockedTopicsFile(context).readLines() }.getOrDefault(emptyList()).mapNotNull { topicOf(TOPIC_PREFIX + it.trim()) }.toSet()

    fun setBlockedTopics(context: Context, topics: Set<String>) {
        blockedTopicsFile(context).writeText(topics.sorted().joinToString("\n"))
    }

    /** Everything hidden on this phone ([Hiding]), with the accounts blocked and muted in [people]. */
    fun hiding(context: Context, people: Map<String, Person>): Hiding = Hiding(
        blockedAddresses(people), WordFilter(hiddenWords(context)), hiddenPosts(context), blockedTopics(context), mutedAddresses(people), picturesMode(context),
    )

    private fun peopleFile(context: Context) = File(dir(context), "people.json")

    /** The People list ([Person]); empty when there is none yet. */
    fun people(context: Context): Map<String, Person> =
        runCatching { peopleFromJson(JSONObject(peopleFile(context).readText())) }.getOrDefault(emptyMap())

    /** Writes a new file and renames it over the old one, as [save]. */
    fun setPeople(context: Context, people: Map<String, Person>) {
        val file = peopleFile(context)
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(peopleToJson(people).toString())
        if (!tmp.renameTo(file)) throw IOException(t(R.string.social_error_save_people))
    }
}

/** How long content no peer could give stays marked unavailable: a peer that has it may connect meanwhile. */
private const val UNAVAILABLE_FOR_MS = 60 * 60_000L

/** The IPFS content kept on the phone, above which the one not shown for longest goes, down to nine tenths of it. */
private const val IPFS_KEPT_BYTES = 200L * 1024 * 1024

/** The files are counted at the first write of a process, then each time this much was written. */
private const val IPFS_COUNT_EVERY_BYTES = 10L * 1024 * 1024

/** How long the account's own content is kept whatever the size: it is being sent, and few peers have it yet. */
private const val OWN_KEPT_MS = 30 * 24 * 60 * 60_000L

/** Whether a mark of unavailable content made at [markedAt] still counts at [now]; one of the future (the clock changed) does not. */
internal fun unavailableStill(markedAt: Long, now: Long): Boolean = now - markedAt in 0 until UNAVAILABLE_FOR_MS

/** A file of the store: its [name], [size] and when it was last shown or written ([usedAt], ms). */
internal data class KeptFile(val name: String, val size: Long, val usedAt: Long)

/**
 * The names of [files] to delete at [now]: above [limit] bytes in all, the contents not used for longest, until a tenth
 * of the limit is free, but none of the account's own ("<cid>.own" beside it, [OWN_KEPT_MS]); and the marks past their time.
 */
internal fun ipfsToDelete(files: List<KeptFile>, now: Long, limit: Long = IPFS_KEPT_BYTES): List<String> {
    val (marks, contents) = files.partition { '.' in it.name }
    val oldMarks = marks.filter {
        when (it.name.substringAfter('.')) {
            "unavailable" -> !unavailableStill(it.usedAt, now)
            "own" -> now - it.usedAt > OWN_KEPT_MS
            // A write that was cut off.
            else -> now - it.usedAt > UNAVAILABLE_FOR_MS
        }
    }.map { it.name }
    val own = marks.map { it.name }.filter { it.endsWith(".own") && it !in oldMarks }.mapTo(HashSet()) { it.removeSuffix(".own") }
    var total = contents.sumOf { it.size }
    if (total <= limit) return oldMarks
    return oldMarks + contents.filter { it.name !in own }.sortedBy { it.usedAt }
        .takeWhile { (total > limit - limit / 10).also { over -> if (over) total -= it.size } }.map { it.name }
}

/**
 * Texts and media idena.social keeps on IPFS, fetched only through the phone's own node (ipfs_get, which
 * asks the node's IPFS peers) and kept in the app's files, up to [IPFS_KEPT_BYTES]. Content the node's peers could not
 * give is marked unavailable for a while, or until asked again ([retry]); a node that does not answer, or has no peer
 * to ask, marks nothing.
 */
object IpfsStore {
    private fun dir(context: Context): File = File(context.filesDir, "social/ipfs").also { it.mkdirs() }

    // What was written since the files were last counted.
    private val uncounted = AtomicLong(IPFS_COUNT_EVERY_BYTES)

    /** The content of [cid] kept on the phone, or null. [cid] comes from [ipfsCid]: letters and digits. */
    fun cached(context: Context, cid: String): ByteArray? {
        val file = File(dir(context), cid)
        // Null too when it was just deleted for its room.
        val bytes = runCatching { file.takeIf { it.exists() }?.readBytes() }.getOrNull() ?: return null
        val now = System.currentTimeMillis()
        // When it was last used, to the hour: a write less for each picture shown.
        if (now - file.lastModified() !in 0 until 60 * 60_000L) file.setLastModified(now)
        return bytes
    }

    fun isUnavailable(context: Context, cid: String): Boolean =
        File(dir(context), "$cid.unavailable").let { it.exists() && unavailableStill(it.lastModified(), System.currentTimeMillis()) }

    /** Keeps [bytes], just added to IPFS as [cid] by the account, so that the post shows them without asking the node. */
    fun put(context: Context, cid: String, bytes: ByteArray) {
        if (ipfsCid("ipfs://$cid") == null) return
        File(dir(context), "$cid.own").createNewFile()
        keep(context, cid, bytes)
    }

    private fun keep(context: Context, cid: String, bytes: ByteArray) {
        val dir = dir(context)
        val tmp = File(dir, "$cid.tmp")
        tmp.writeBytes(bytes)
        tmp.renameTo(File(dir, cid))
        if (uncounted.addAndGet(bytes.size.toLong()) < IPFS_COUNT_EVERY_BYTES) return
        uncounted.set(0)
        val files = dir.listFiles().orEmpty().map { KeptFile(it.name, it.length(), it.lastModified()) }
        ipfsToDelete(files, System.currentTimeMillis()).forEach { File(dir, it).delete() }
    }

    /** Forgets that [cid] was unavailable, so that it is fetched again. */
    fun retry(context: Context, cid: String) {
        File(dir(context), "$cid.unavailable").delete()
    }

    /**
     * Fetches [cid] through the node: the content, or null when the node could not find it on IPFS (then
     * marked unavailable, unless the node had nobody to ask). Throws when the node does not answer.
     */
    fun fetch(context: Context, cid: String): ByteArray? {
        val rpc = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))
        val hex = try {
            // The node gives up by itself when no IPFS peer has the content.
            rpc.call("ipfs_get", JSONArray().put(cid), readTimeoutMs = 120_000) as? String
        } catch (e: IOException) {
            // An RPC error names IPFS ("timeout while reading data from ipfs"); a closed port does not.
            if (e.message?.contains("ipfs", ignoreCase = true) != true) throw e
            null
        }
        if (hex.isNullOrEmpty() || hex == "0x") {
            if (hasPeers(context, rpc)) markUnavailable(File(dir(context), "$cid.unavailable"))
            return null
        }
        val bytes = hexToBytes(hex)
        keep(context, cid, bytes)
        return bytes
    }

    /** Whether the node could ask anybody: the phone is on a network and the node has peers. */
    private fun hasPeers(context: Context, rpc: NodeRpc): Boolean =
        context.getSystemService(ConnectivityManager::class.java).activeNetwork != null &&
            runCatching { (rpc.call("net_peers") as? JSONArray)?.length() ?: 0 }.getOrDefault(0) > 0

    // An older mark counts from now again.
    private fun markUnavailable(mark: File) {
        if (!mark.createNewFile()) mark.setLastModified(System.currentTimeMillis())
    }
}
