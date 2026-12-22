package io.github.truongfelix.idenanode

import org.json.JSONArray
import org.json.JSONObject

/**
 * The continuation token of a contract_iterateMap page, or null after the last page, where the node
 * returns "0x" (an empty token, which would start over from the first page).
 */
fun nextPageToken(token: Any?): String? = (token as? String)?.takeUnless { it.isEmpty() || it == "0x" }

/**
 * The authors of the posts from the contract map "p:" (contract_iterateMap with hex keys and values):
 * the key is the post id as a little-endian u128, the value the author's address as text.
 */
fun postAuthors(items: JSONArray): Map<Long, String> {
    val authors = HashMap<Long, String>()
    for (i in 0 until items.length()) {
        val item = items.getJSONObject(i)
        val key = hexToBytes(item.getString("key"))
        // Ids stay far below 2^63: the upper bytes are zero.
        var id = 0L
        for (b in key.take(8).asReversed()) id = (id shl 8) or (b.toLong() and 0xff)
        authors[id] = String(hexToBytes(item.getString("value")), Charsets.UTF_8).lowercase()
    }
    return authors
}

/**
 * What the phone has scanned, kept in the app's files so that no block is scanned twice: the blocks
 * [low]..[high] (none while [high] < [low]), the posts and tips found there (those of an older contract
 * version carry its name), the current contract's post authors as of block [authorsHeight], and each older
 * version's authors (they no longer change), by version name.
 */
data class SocialCache(
    val low: Long,
    val high: Long,
    val posts: List<PostCall>,
    val authors: Map<Long, String>,
    val authorsHeight: Long,
    val tips: List<TipCall> = emptyList(),
    val olderAuthors: Map<String, Map<Long, String>> = emptyMap(),
    /** The private messages (sendMessage calls) read, still encrypted. */
    val messages: List<MessageCall> = emptyList(),
    /**
     * The first block from which the messages were read: a scan made before the app read them (version 4) has them
     * from the blocks scanned since, and reads the current contract's earlier blocks again for them ([scanOlderMessages]).
     */
    val messagesLow: Long = low,
    /**
     * While not 0, the block the messages are read again down to: a scan of version 5 dropped the one-part calls
     * (groups' messages) and reads the blocks from [GROUPS_FROM] again; there, [messagesLow] goes back to
     * [messagesResume], where it stood.
     */
    val messagesFloor: Long = 0,
    val messagesResume: Long = 0,
    /** The public keys of the callers seen (lowercase address -> hex key), to encrypt a message for them. */
    val keys: Map<String, String> = emptyMap(),
    /** Contract v7's likes and unlikes, deletions and messages (SocialV17.kt). */
    val likes: List<LikeCall> = emptyList(),
    val deletes: List<DeleteCall> = emptyList(),
    val messages17: List<Message17Call> = emptyList(),
    /**
     * Contract v12 after v7 came: the block its calls were read through (its "tail": older apps still write there),
     * from the switch on ([readV12Tail]); and the block its author map was read at with them, -1 while not read. Its
     * post ids then count down from its newest post, as while it was current (desktop scan-v12.js).
     */
    val v12High: Long = SOCIAL_FIRST_BLOCK - 1,
    val v12AuthorsHeight: Long = -1,
    /**
     * The blocks of contract v7's posts with media read by a build that kept their first one only: read again for the
     * others ([readPostMedia]).
     */
    val mediaToRead: List<Long> = emptyList(),
) {
    /** Whether blocks scanned before the app read messages are still to read for them (v12's and v7's). */
    val messagesPending: Boolean
        get() = messagesLow > maxOf(low, MESSAGES_FROM, messagesFloor)

    /** Whether v12's tail and its author map are still to read ([readV12Tail]): once v7's scan reached the switch. */
    val v12TailPending: Boolean
        get() = v12AuthorsHeight < 0 && high >= SOCIAL_FIRST_BLOCK - 1

    /** Whether the scan reached the first block of idena.social's history. */
    val historyDone: Boolean
        get() = low <= HISTORY_START

    /** The share of the history's blocks scanned, 0 to 1. */
    val scannedShare: Double
        get() = if (high < HISTORY_START) 0.0
        else (high - maxOf(low, HISTORY_START) + 1).coerceAtLeast(0).toDouble() / (high - HISTORY_START + 1)

    /** The oldest block time among the scanned posts; null without posts. */
    val oldestPostTime: Long?
        get() = posts.minOfOrNull { it.time }

    /**
     * The feed of the posts and tips the author maps cover: the current contract's, then each older version's
     * once the scan read all its blocks (its ids count from its first post), with the app's ids for them
     * ([withAppIds]). The versions follow each other in time, so the feed stays newest first.
     */
    fun feed(): List<SocialPost> {
        val current = socialFeed(
            posts.filter { !it.isOlder && it.height <= authorsHeight }, authors, tips.filter { it.version.isEmpty() && it.height <= authorsHeight },
            likeEvents = likes.filter { it.height <= authorsHeight }, deletes = deletes.filter { it.height <= authorsHeight },
        )
        val older = OLDER_VERSIONS.flatMap { version ->
            val versionAuthors = olderAuthors[version.name]
            // v12, its tail read with its map: its ids count down from its newest post, shown as far as scanned.
            val fromNewest = version == V12_VERSION && v12AuthorsHeight >= 0
            if (versionAuthors == null || (!fromNewest && low > version.from)) return@flatMap emptyList()
            val upTo = if (fromNewest) v12AuthorsHeight else Long.MAX_VALUE
            val feed = socialFeed(
                posts.filter { it.version == version.name && it.height <= upTo }, versionAuthors,
                tips.filter { it.version == version.name && it.height <= upTo }, fromOldest = !fromNewest,
            )
            // Its calls after the next version came are hidden, as the website hides them.
            version.withAppIds(version.to?.let { before(feed, it) } ?: feed)
        }
        return current + older
    }

    /** [feed] without the posts, replies, likes and tips from block [cut] on, at every depth. */
    private fun before(feed: List<SocialPost>, cut: Long): List<SocialPost> = feed.mapNotNull { post ->
        if (post.call.height >= cut) null
        else post.copy(
            likeCalls = post.likeCalls.filter { it.height < cut },
            tips = post.tips.filter { it.height < cut },
            replies = before(post.replies, cut),
        )
    }

    /** This cache with the calls of more blocks. */
    fun plus(calls: BlockCalls) = copy(
        posts = posts + calls.posts, tips = tips + calls.tips, messages = withMessages(calls.messages), keys = keys + calls.keys,
        likes = likes + calls.likes, deletes = deletes + calls.deletes, messages17 = withMessages17(calls.messages17),
    )

    /** The blocks where [address] (lowercase) called the contract, the newest first: their calls hold its key. */
    fun callHeightsOf(address: String): List<Long> =
        (posts.filter { it.author == address }.map { it.height } + tips.filter { it.from == address }.map { it.height } +
            messages.filter { it.from == address }.map { it.height } + messages17.filter { it.from == address }.map { it.height } +
            likes.filter { it.from == address }.map { it.height }).distinct().sortedDescending()

    /** Contract v7's messages with [more] added, each once. */
    fun withMessages17(more: List<Message17Call>): List<Message17Call> {
        if (more.isEmpty()) return messages17
        val known = messages17.mapTo(HashSet()) { it.hash }
        return (messages17 + more.filter { it.hash !in known }).sortedWith(compareBy({ it.height }, { it.index }))
    }

    /** The messages with [more] added, each once (a backfill may read blocks again). */
    fun withMessages(more: List<MessageCall>): List<MessageCall> {
        if (more.isEmpty()) return messages
        val known = messages.mapTo(HashSet()) { it.hash }
        return (messages + more.filter { it.hash !in known }).sortedWith(compareBy({ it.height }, { it.index }))
    }

    /**
     * Writes the scan as JSON, one post, tip or message at a time: the whole text of a long scan does not fit twice in a
     * phone's memory.
     */
    fun writeTo(out: Appendable) {
        fun name(key: String) { out.append(if (key == "contract") "{" else ",").append(jsonString(key)).append(':') }
        fun number(key: String, value: Long) { name(key); out.append(value.toString()) }
        fun array(key: String, items: Sequence<Any>) {
            name(key)
            out.append('[')
            items.forEachIndexed { i, item ->
                if (i > 0) out.append(',')
                out.append(item.toString())
            }
            out.append(']')
        }
        name("contract"); out.append(jsonString(SOCIAL_CONTRACT))
        number("version", VERSION.toLong())
        number("low", low)
        number("high", high)
        array("posts", posts.asSequence().map { it.toJson() })
        array("tips", tips.asSequence().map { it.toJson() })
        name("authors"); out.append(authorsJson(authors).toString())
        number("authorsHeight", authorsHeight)
        name("olderAuthors"); out.append(JSONObject().apply { olderAuthors.forEach { (name, map) -> put(name, authorsJson(map)) } }.toString())
        array("messages", messages.asSequence().map { it.toJson() })
        number("messagesLow", messagesLow)
        number("messagesFloor", messagesFloor)
        number("messagesResume", messagesResume)
        name("keys"); out.append(JSONObject(keys).toString())
        array("likes", likes.asSequence().map { it.toJson() })
        array("deletes", deletes.asSequence().map { it.toJson() })
        array("messages17", messages17.asSequence().map { it.toJson() })
        number("v12High", v12High)
        number("v12AuthorsHeight", v12AuthorsHeight)
        array("mediaToRead", mediaToRead.asSequence())
        out.append('}')
    }

    fun toJson(): JSONObject = JSONObject(StringBuilder().also(::writeTo).toString())

    companion object {
        /**
         * 3: the media references are kept too; a scan of an older version is done again. 4: the older contracts
         * too ([olderAuthors]); a scan of version 3 holds the current contract's blocks only and goes on below them.
         * 5: the private messages ([messages], [messagesLow]); a scan of version 3 or 4 has none and reads them again.
         * 6: the one-part calls too (groups' messages); a scan of version 5 reads the blocks from [GROUPS_FROM] again.
         * 7: contract v7 current ([likes], [deletes], [messages17]); a scan of v12 (3 to 6) is converted ([fromV12]).
         */
        const val VERSION = 7

        /** The first block whose messages the app reads: v12's first (the contracts before it had none). */
        const val MESSAGES_FROM = V12_FIRST_BLOCK

        /** A block before the first group message could be sent (2026-10-20): version 5 dropped none above it. */
        const val GROUPS_FROM = 11_460_000L

        private fun authorsJson(authors: Map<Long, String>) = JSONObject().apply { authors.forEach { (id, author) -> put(id.toString(), author) } }

        private fun authorsFrom(json: JSONObject): Map<Long, String> = json.keys().asSequence().associate { it.toLong() to json.getString(it) }

        /**
         * The cache from its JSON; null when it is for another contract or an unknown version, or when its scan
         * started below the history's first block: at the node's first block, before its sync (0.1.73 and earlier,
         * [scanStartWait]), it walks millions of blocks and takes the history as read.
         */
        fun fromJson(json: JSONObject): SocialCache? {
            val contract = json.optString("contract")
            val version = json.optInt("version", 1)
            if (contract.equals(V12_CONTRACT, ignoreCase = true) && version in 3..6) return readJson(json)?.let(::fromV12)
            if (!contract.equals(SOCIAL_CONTRACT, ignoreCase = true) || version != VERSION) return null
            return readJson(json)
        }

        /**
         * A scan made while v12 was current (versions 3 to 6) as a scan of v7, not scanned again: its posts and tips
         * become v12's, those from the switch on its tail ([v12High]); its author map stays v12's, and counts as read
         * with the tail when it was read at the scan's high, at or after the switch (else [readV12Tail] reads both); v7's
         * scan goes on from the switch. A
         * scan that started after the switch holds v12's tail alone, not from its start: it is left out, its blocks
         * read again (v7's from the switch, v12's tail, the history below).
         */
        fun fromV12(old: SocialCache): SocialCache {
            val cut = SOCIAL_FIRST_BLOCK
            if (old.low > cut) {
                return SocialCache(
                    low = cut, high = cut - 1, posts = emptyList(), authors = emptyMap(), authorsHeight = cut - 1,
                    olderAuthors = old.olderAuthors - V12_VERSION.name, keys = old.keys,
                )
            }
            fun v12(version: String) = version.ifEmpty { "v12" }
            // An empty map was never read (the contract has posts): it counts as read with no tail.
            val tailRead = old.authors.isNotEmpty() && old.authorsHeight == old.high && old.high >= cut - 1
            return old.copy(
                high = minOf(old.high, cut - 1),
                posts = old.posts.map { it.copy(version = v12(it.version)) },
                tips = old.tips.map { it.copy(version = v12(it.version)) },
                authors = emptyMap(),
                authorsHeight = minOf(old.authorsHeight, cut - 1),
                // v12's map stays, once read: with the history read, its ids count from its first post until the
                // tail's map. One never read is left to the history or the tail to read.
                olderAuthors = old.olderAuthors - V12_VERSION.name + (if (old.authors.isNotEmpty()) mapOf(V12_VERSION.name to old.authors) else emptyMap()),
                // v12's messages after the switch are hidden, as its other calls there.
                messages = old.messages.filter { it.height < cut },
                messagesLow = minOf(old.messagesLow, cut),
                v12High = maxOf(old.high, cut - 1),
                v12AuthorsHeight = if (tailRead) old.high else -1,
            )
        }

        private fun readJson(json: JSONObject): SocialCache? {
            if (json.getLong("low") < HISTORY_START) return null
            val postArray = json.getJSONArray("posts")
            val tipArray = json.optJSONArray("tips") ?: JSONArray()
            val olderObject = json.optJSONObject("olderAuthors") ?: JSONObject()
            val messageArray = json.optJSONArray("messages") ?: JSONArray()
            val high = json.getLong("high")
            val version = json.optInt("version", 1)
            // Before version 5, no block was read for messages. Version 5 read them without the one-part calls: from
            // [GROUPS_FROM] again, then on from where it stood; all again while it had not reached [GROUPS_FROM].
            val stood = json.optLong("messagesLow", high + 1)
            val again = version < 6 && json.has("messagesLow") && high >= GROUPS_FROM
            val floor = if (again && stood <= GROUPS_FROM) GROUPS_FROM else json.optLong("messagesFloor")
            val messagesLow = if (again) high + 1 else stood
            val messagesResume = if (again && floor > 0) stood else json.optLong("messagesResume")
            val posts = (0 until postArray.length()).map { PostCall.fromJson(postArray.getJSONObject(it)) }
            // A build that kept the first media only wrote no such list (and an older one, going on from this file, drops it).
            val mediaToRead = json.optJSONArray("mediaToRead")?.let { list -> (0 until list.length()).map { list.getLong(it) } }
                ?: posts.filter { it.isV17 && it.hasMedia && it.moreMedia.isEmpty() }.map { it.height }.distinct()
            return SocialCache(
                low = json.getLong("low"),
                high = high,
                posts = posts,
                authors = authorsFrom(json.getJSONObject("authors")),
                authorsHeight = json.getLong("authorsHeight"),
                tips = (0 until tipArray.length()).map { TipCall.fromJson(tipArray.getJSONObject(it)) },
                olderAuthors = olderObject.keys().asSequence().associateWith { authorsFrom(olderObject.getJSONObject(it)) },
                messages = (0 until messageArray.length()).map { MessageCall.fromJson(messageArray.getJSONObject(it)) },
                messagesLow = messagesLow,
                messagesFloor = floor,
                messagesResume = messagesResume,
                keys = json.optJSONObject("keys")?.let { k -> k.keys().asSequence().associateWith { k.getString(it) } }.orEmpty(),
                likes = json.optJSONArray("likes").objects().map(LikeCall::fromJson),
                deletes = json.optJSONArray("deletes").objects().map(DeleteCall::fromJson),
                messages17 = json.optJSONArray("messages17").objects().map(Message17Call::fromJson),
                v12High = json.optLong("v12High", SOCIAL_FIRST_BLOCK - 1),
                v12AuthorsHeight = json.optLong("v12AuthorsHeight", -1),
                mediaToRead = mediaToRead,
            )
        }
    }
}

/**
 * What a scan holds that would cost something to read again: how much was found, and how far it went, by thousands of
 * blocks (a block or a few more are read again in a moment).
 */
private fun SocialCache.progress(): List<Any> = listOf(
    posts.size, tips.size, messages.size, messages17.size, likes.size, deletes.size, keys.size, olderAuthors.size, mediaToRead.size,
    (high - low) / 1_000, messagesLow / 1_000, v12High / 1_000, v12AuthorsHeight >= 0,
)

/**
 * Writes the scan to the phone now and then, not at each block: the file is rewritten whole. [offer] keeps the newest scan
 * in memory and writes it at most once a minute when it found something or went far ([progress]), every ten minutes
 * otherwise; [flush] writes what waits, when the app leaves the screen. A write that fails (no room, no memory) keeps the
 * file as it was and is tried again a minute later. What a sudden stop loses is read again from the blocks. [now]: ms.
 */
class ScanSaver(private val now: () -> Long = { System.nanoTime() / 1_000_000 }, private val write: (SocialCache) -> Unit) {
    private var saved: List<Any>? = null
    private var triedAt: Long? = null
    private var waiting: SocialCache? = null

    /** The scan just read back from the phone. */
    @Synchronized
    fun loaded(cache: SocialCache) {
        saved = cache.progress()
        triedAt = now()
    }

    @Synchronized
    fun offer(cache: SocialCache) {
        waiting = cache
        val since = triedAt?.let { now() - it }
        if (since == null || since >= (if (cache.progress() != saved) SAVE_EVERY_MS else SAVE_HEIGHTS_EVERY_MS)) flush()
    }

    @Synchronized
    fun flush() {
        val cache = waiting ?: return
        triedAt = now()
        try {
            write(cache)
            saved = cache.progress()
            waiting = null
        } catch (e: Exception) {
            System.err.println("social scan not saved: $e")
        } catch (e: OutOfMemoryError) {
            System.err.println("social scan not saved: $e")
        }
    }

    private companion object {
        const val SAVE_EVERY_MS = 60_000L
        const val SAVE_HEIGHTS_EVERY_MS = 600_000L
    }
}

/** The node as the app reads it: its peers, its sync, whether a validation runs, and whether the phone's clock is wrong. */
data class NodeView(
    val peers: Int,
    val syncing: Boolean,
    val currentBlock: Long,
    val highestBlock: Long,
    val validation: Boolean,
    val wrongTime: Boolean = false,
    /** The first block of the current epoch; null when not known. */
    val epochStart: Long? = null,
    /** The chain's height (bcn_lastBlock), below [currentBlock] while a fast sync holds headers; null when not read. */
    val chainBlock: Long? = null,
    /** When the chain's head block was made (seconds); null when not read. */
    val headTime: Long? = null,
)

/** The step of [this] node's sync ([syncStep]); [chainMoving]: whether its chain grew lately. */
fun NodeView.syncStep(chainMoving: Boolean): SyncStep =
    syncStep(chainBlock ?: currentBlock, currentBlock, highestBlock, chainMoving)

/** Blocks the scan may lag the node's head and still be up to date: a block comes about every 20 s. */
const val UP_TO_DATE_LAG = 3

/** The oldest the node's head block may be for the first scan to start at it: a synced node's is about 20 s old. */
const val MAX_START_BLOCK_AGE_SECONDS = 3_600L

/**
 * Why the first scan waits rather than start at the node's head block [height], made at [time], when the phone's
 * clock reads [now] (both in seconds); null when it can start. A new node can report itself synced for a moment
 * while still at its first block (4,871,137 on mainnet, from 2022): a scan started there walks millions of blocks
 * before reaching the posts, and takes the history as read ([SocialCache.historyDone]).
 */
fun scanStartWait(height: Long, time: Long, now: Long): String? {
    val age = now - time
    return when {
        height < SOCIAL_FIRST_BLOCK -> t(R.string.social_wait_before_contract, blockNumber.format(height))
        age > MAX_START_BLOCK_AGE_SECONDS -> t(R.string.social_wait_old_head, ageText(age))
        else -> null
    }
}

private fun ageText(seconds: Long): String = when {
    seconds >= 2 * 86_400 -> t(R.string.social_age_days, seconds / 86_400)
    seconds >= 2 * 3_600 -> t(R.string.social_age_hours, seconds / 3_600)
    else -> t(R.string.social_age_minutes, seconds / 60)
}

/**
 * The status of the Social tab from the node ([node] null when it does not answer) and the scan: down
 * without the node or its peers; off while the scan is off or a validation runs; behind while the node
 * syncs, the posts are more than [UP_TO_DATE_LAG] blocks behind its head, or the history is not read yet.
 */
fun scanState(node: NodeView?, scanning: Boolean, head: Long?, cache: SocialCache?): BarState {
    if (node == null) return BarState(Health.Bad, t(R.string.social_bar_no_answer))
    if (node.peers == 0) return BarState(Health.Bad, t(R.string.social_bar_no_peers))
    if (node.validation) return BarState(Health.Off, t(R.string.social_bar_validation))
    if (node.syncing) return BarState(Health.Warn, t(R.string.social_bar_node_syncing))
    if (cache == null) return if (scanning) BarState(Health.Warn, t(R.string.social_bar_starting)) else BarState(Health.Off, t(R.string.social_bar_scan_off))
    if (!scanning) return BarState(Health.Off, t(R.string.social_bar_scan_off))
    val behind = (head ?: cache.authorsHeight) - cache.authorsHeight
    if (behind > UP_TO_DATE_LAG) {
        return BarState(Health.Warn, tp(R.plurals.social_bar_blocks_behind, behind.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), blockNumber.format(behind)))
    }
    // v12's tail is read beside the history (readV12Tail): its posts wait for it.
    if (!cache.historyDone || cache.v12TailPending) return BarState(Health.Warn, t(R.string.social_bar_reading_older, (cache.scannedShare * 100).toInt()))
    return BarState(Health.Good, t(R.string.social_bar_up_to_date))
}

/** The Social status in the title row: [state]'s label, then the node's peers while it has some. */
fun socialBarLabel(state: BarState, peers: Int?): String =
    if (peers == null || peers <= 0) state.label else tp(R.plurals.social_bar_peers, peers, state.label, peers)

/** What the scan needs from the node. */
interface SocialSource {
    /** The most blocks [calls] takes at once. */
    fun batchSize(): Long

    /** The node's head block. */
    fun head(): Long

    /** The posts and tips of contract [version] in blocks [from]..[to]; throws if a block is missing. */
    fun calls(from: Long, to: Long, version: SocialVersion = CURRENT_VERSION): BlockCalls

    /** The post authors (contract map "p:") of contract [version] in the node's current state. */
    fun authors(version: SocialVersion = CURRENT_VERSION): Map<Long, String>
}

/**
 * Scans the blocks after the cache up to the node's head, in batches saved as they complete, then reads
 * the post authors at that head. The authors are only taken when the head did not move meanwhile, so
 * that they match the scanned blocks; otherwise it scans the new blocks again, up to 3 times. Without a
 * cache, the scan starts at the head: the older blocks are the history ([scanOlderBlocks]). It stops
 * before a batch when [keepGoing] turns false, keeping the batches done and the previous authors.
 */
fun checkNewBlocks(
    cache: SocialCache?,
    source: SocialSource,
    keepGoing: () -> Boolean = { true },
    save: (SocialCache) -> Unit,
): SocialCache {
    var current = cache
    repeat(3) {
        val head = source.head()
        var next = current ?: SocialCache(low = head + 1, high = head, posts = emptyList(), authors = emptyMap(), authorsHeight = 0)
        while (next.high < head) {
            if (!keepGoing()) return next
            // A batch never spans two versions: a scan left before v7 came reads v12's last blocks first.
            val version = versionAt(next.high + 1) ?: CURRENT_VERSION
            val to = minOf(next.high + source.batchSize(), head, (version.to ?: Long.MAX_VALUE) - 1)
            next = next.plus(source.calls(next.high + 1, to, version)).copy(high = to)
            save(next)
        }
        val authors = source.authors()
        if (source.head() == head) {
            next = next.copy(authors = authors, authorsHeight = head)
            save(next)
            return next
        }
        current = next
    }
    return current!!
}

/**
 * One step of reading contract v12's tail, a background pass beside the history ([SocialCache.v12TailPending]): a
 * batch of its calls after those read for it ([SocialCache.v12High]), saved; once they reach the node's head, its
 * author map at that head, kept when the head did not move meanwhile (else the next step reads the few new blocks and
 * tries again). Older apps still write to v12; its posts and tips after the switch stay hidden ([SocialCache.feed]),
 * they only make its ids count down from its newest post. Its messages there are not read: v12's calls after the switch
 * are hidden, messages included (as the website hides them).
 */
fun readV12Tail(cache: SocialCache, source: SocialSource, save: (SocialCache) -> Unit): SocialCache {
    if (!cache.v12TailPending) return cache
    val head = source.head()
    var next = cache
    if (next.v12High < head) {
        val to = minOf(next.v12High + source.batchSize(), head)
        val found = source.calls(next.v12High + 1, to, V12_VERSION)
        next = next.copy(posts = next.posts + found.posts, tips = next.tips + found.tips, keys = found.keys + next.keys, v12High = to)
        save(next)
        if (to < head) return next
    }
    val authors = source.authors(V12_VERSION)
    if (source.head() != head) return next
    next = next.copy(olderAuthors = next.olderAuthors + (V12_VERSION.name to authors), v12AuthorsHeight = head)
    save(next)
    return next
}

/**
 * Scans one batch of blocks before the cache, down to the first block of the history, with the contract version
 * of those blocks: a batch never spans two versions. An older version's authors are read once, with its first
 * batch.
 */
fun scanOlderBlocks(cache: SocialCache, source: SocialSource, save: (SocialCache) -> Unit): SocialCache {
    if (cache.historyDone) return cache
    val version = versionAt(cache.low - 1) ?: return cache
    val from = maxOf(cache.low - source.batchSize(), version.from)
    val older = source.calls(from, cache.low - 1, version)
    var olderAuthors = cache.olderAuthors
    if (!version.isCurrent && version.name !in olderAuthors) olderAuthors = olderAuthors + (version.name to source.authors(version))
    // The messages of these blocks, when the ones above are read (else the messages' own pass reads them).
    val withMessages = cache.messagesLow <= cache.low
    val next = cache.copy(
        low = from, posts = older.posts + cache.posts, tips = older.tips + cache.tips, olderAuthors = olderAuthors,
        likes = older.likes + cache.likes, deletes = older.deletes + cache.deletes,
        messages = if (withMessages) cache.withMessages(older.messages) else cache.messages,
        messages17 = if (withMessages) cache.withMessages17(older.messages17) else cache.messages17,
        messagesLow = if (withMessages) from else cache.messagesLow,
        keys = older.keys + cache.keys,
    )
    save(next)
    return next
}

/**
 * Reads one batch of the current contract's blocks scanned before the app read messages, for their messages only
 * ([SocialCache.messagesPending]), from the newest down.
 */
fun scanOlderMessages(cache: SocialCache, source: SocialSource, save: (SocialCache) -> Unit): SocialCache {
    if (!cache.messagesPending) return cache
    val bottom = maxOf(cache.low, SocialCache.MESSAGES_FROM, cache.messagesFloor)
    // A batch never spans two versions.
    val version = versionAt(cache.messagesLow - 1) ?: return cache
    val from = maxOf(cache.messagesLow - source.batchSize(), bottom, version.from)
    val read = source.calls(from, cache.messagesLow - 1, version)
    // The rescan of a version 5 scan ends at its bottom (the floor, or the scan's own low when that is above it).
    val floorReached = cache.messagesFloor > 0 && from == bottom
    val next = cache.copy(
        messages = cache.withMessages(read.messages),
        messages17 = cache.withMessages17(read.messages17),
        messagesLow = if (floorReached) cache.messagesResume else from,
        messagesFloor = if (floorReached) 0 else cache.messagesFloor,
        messagesResume = if (floorReached) 0 else cache.messagesResume,
        keys = read.keys + cache.keys,
    )
    save(next)
    return next
}

/** The blocks [readPostMedia] reads in one step. */
private const val MEDIA_BLOCKS = 10

/**
 * One step of reading all the media of the posts whose first one only was kept ([SocialCache.mediaToRead]), the newest
 * blocks first. A block the node cannot give (it answers for its head) is left as it is: the post keeps its first media.
 */
fun readPostMedia(cache: SocialCache, source: SocialSource, save: (SocialCache) -> Unit): SocialCache {
    if (cache.mediaToRead.isEmpty()) return cache
    source.head()
    val heights = cache.mediaToRead.sortedDescending().take(MEDIA_BLOCKS)
    val found = heights.flatMap { height -> runCatching { source.calls(height, height).posts }.getOrDefault(emptyList()) }
        .filter { it.moreMedia.isNotEmpty() }.associateBy { it.hash }
    val next = cache.copy(
        posts = if (found.isEmpty()) cache.posts else cache.posts.map { post ->
            found[post.hash]?.let { post.copy(media = it.media, mediaType = it.mediaType, moreMedia = it.moreMedia) } ?: post
        },
        mediaToRead = cache.mediaToRead - heights.toSet(),
    )
    save(next)
    return next
}
