package io.github.truongfelix.idenanode

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/*
 * The private messages of the node's account: the scan keeps every sendMessage call still encrypted
 * ([SocialCache.messages]); each new one is tried once with the node's key (social_decrypt), and those for the account
 * are kept on the phone, per account (files/social/messages-<address>.json), with what was read of each conversation.
 */

/**
 * What the phone keeps of an account's messages: the calls tried with the node's key, the messages for it, how far
 * each conversation was read, the groups' keys ([GroupKey]) and the one-part calls tried with all of them, and what
 * is of this phone only: the conversations hidden here, and the names given here to groups and to their members.
 */
data class ChatStore(
    val tried: Set<String> = emptySet(),
    val messages: List<ChatMessage> = emptyList(),
    /** By conversation key: the last message read (its block and index). */
    val seen: Map<String, Pair<Long, Int>> = emptyMap(),
    val groupKeys: List<GroupKey> = emptyList(),
    /** The one-part calls tried with every key of [groupKeys]: a new key tries only itself on them. */
    val groupTried: Set<String> = emptySet(),
    /**
     * The groups' removal notices ([ChatMessage.REMOVED]), apart from [messages]: a build before them reads none of
     * these (it would show an empty message).
     */
    val groupNotices: List<ChatMessage> = emptyList(),
    /**
     * The block time before which every message counts as read, set when the account's messages are first kept on
     * this phone ([READ_ON_FIRST_LOAD] before then): a profile imported here does not show all its past as unread.
     * Null for the files of the builds before it, whose read points stay as they were.
     */
    val readBefore: Long? = null,
    /** The conversations (their keys) hidden on this phone, one-to-one or groups: nobody is told. */
    val hiddenChats: Set<String> = emptySet(),
    /** By conversation key: the group's name on this phone, in place of the one its admin gave. */
    val groupNames: Map<String, String> = emptyMap(),
    /** By conversation key: names given on this phone to the group's members, shown in that group only. */
    val memberNames: Map<String, Map<String, String>> = emptyMap(),
    /** By lowercase address: the public key its owner shared as a message code ([messageCodeFor]: checked against it). */
    val sharedKeys: Map<String, String> = emptyMap(),
    /** The conversations kept at the top of the list on this phone. */
    val pinnedChats: Set<String> = emptySet(),
    /** The conversations that neither notify nor count in the tab's badge on this phone. */
    val mutedChats: Set<String> = emptySet(),
) {
    fun toJson(): JSONObject {
        val seenJson = JSONObject()
        seen.forEach { (key, at) -> seenJson.put(key, JSONArray().put(at.first).put(at.second)) }
        val memberJson = JSONObject()
        memberNames.forEach { (key, names) -> memberJson.put(key, JSONObject(names)) }
        return JSONObject().put("tried", JSONArray(tried.sorted())).put("messages", JSONArray(messages.map { it.toJson() })).put("seen", seenJson)
            .put("groupKeys", JSONArray(groupKeys.map { it.toJson() })).put("groupTried", JSONArray(groupTried.sorted()))
            .put("groupNotices", JSONArray(groupNotices.map { it.toJson() }))
            .put("hiddenChats", JSONArray(hiddenChats.sorted())).put("groupNames", JSONObject(groupNames)).put("memberNames", memberJson)
            .put("sharedKeys", JSONObject(sharedKeys)).put("pinnedChats", JSONArray(pinnedChats.sorted())).put("mutedChats", JSONArray(mutedChats.sorted()))
            .also { json -> readBefore?.let { json.put("readBefore", it) } }
    }

    companion object {
        private fun strings(array: JSONArray?): List<String> = array?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()

        private fun stringMap(json: JSONObject?): Map<String, String> =
            json?.let { o -> o.keys().asSequence().associateWith { o.getString(it) } }.orEmpty()

        fun fromJson(json: JSONObject): ChatStore {
            val messages = json.optJSONArray("messages") ?: JSONArray()
            val seen = json.optJSONObject("seen") ?: JSONObject()
            val keys = json.optJSONArray("groupKeys") ?: JSONArray()
            val members = json.optJSONObject("memberNames") ?: JSONObject()
            val notices = json.optJSONArray("groupNotices")
            val read = (0 until messages.length()).map { ChatMessage.fromJson(messages.getJSONObject(it)) }
            // A store of a version without groups tried their key messages as messages, and failed: tried again.
            val tried = strings(json.optJSONArray("tried")).toSet()
                .let { all -> if (json.has("groupKeys")) all else all.intersect(read.mapTo(HashSet()) { it.hash }) }
            return ChatStore(
                tried = tried,
                messages = read,
                seen = seen.keys().asSequence().associateWith { key -> seen.getJSONArray(key).let { it.getLong(0) to it.getInt(1) } },
                groupKeys = (0 until keys.length()).map { GroupKey.fromJson(keys.getJSONObject(it)) },
                // A store of a build before the removal notices dropped them: its one-part calls are tried again.
                groupTried = if (notices == null) emptySet() else strings(json.optJSONArray("groupTried")).toSet(),
                groupNotices = notices?.let { a -> (0 until a.length()).map { ChatMessage.fromJson(a.getJSONObject(it)) } }.orEmpty(),
                readBefore = if (json.has("readBefore")) json.getLong("readBefore") else null,
                hiddenChats = strings(json.optJSONArray("hiddenChats")).toSet(),
                groupNames = stringMap(json.optJSONObject("groupNames")),
                memberNames = members.keys().asSequence().associateWith { stringMap(members.getJSONObject(it)) },
                sharedKeys = stringMap(json.optJSONObject("sharedKeys")),
                pinnedChats = strings(json.optJSONArray("pinnedChats")).toSet(),
                mutedChats = strings(json.optJSONArray("mutedChats")).toSet(),
            )
        }
    }
}

/** Every line of the conversations: the messages and the groups' removal notices. */
val ChatStore.chatLines: List<ChatMessage>
    get() = messages + groupNotices

/** The unread messages of [conversation] for [me] on this phone ([unreadMessages] with its read point). */
fun ChatStore.unreadMessages(conversation: Conversation, me: String): List<ChatMessage> =
    unreadMessages(conversation, me, seen[conversation.key], readBefore)

/** How many messages of [conversation] are unread for [me] on this phone. */
fun ChatStore.unreadCount(conversation: Conversation, me: String): Int = unreadMessages(conversation, me).size

/** How long before an account's first load on this phone its messages still show as unread: 3 days, in seconds. */
const val READ_ON_FIRST_LOAD = 3L * 24 * 60 * 60

/**
 * The store of an account seen for the first time on this phone, at [now] (seconds): its messages older than
 * [READ_ON_FIRST_LOAD] count as read.
 */
fun firstStore(now: Long): ChatStore = ChatStore(readBefore = now - READ_ON_FIRST_LOAD)

/** The names shown in the conversation of [key]: those given to its members on this phone first, then [names]. */
fun ChatStore.chatNames(key: String, names: Map<String, String>): Map<String, String> = memberNames[key]?.let { names + it } ?: names

/** [conversation]'s title on this phone: a group's ([groupTitle], its name here first), else its people's names. */
fun ChatStore.titleOf(conversation: Conversation, me: String, names: Map<String, String>): String {
    val shown = chatNames(conversation.key, names)
    return conversation.group?.let { groupTitle(it, me, shown, groupNames[conversation.key]) } ?: othersTitle(conversation.others, shown)
}

/** The most messages asked of the node in one request. */
private const val OPEN_BATCH = 40

/** The most encrypted parts asked in one request: the node tries its key on each, in well under a minute. */
private const val OPEN_PARTS = 2_000

/** The most bytes of messages asked in one request: the node refuses one over 2 MB (rpc/http.go). */
const val MAX_REQUEST = 1_500_000

/** The answer for a message the node refused ([nodeOpen]): left to try again later, never taken for "not mine". */
val NODE_REFUSED = JSONObject()

/** The bytes [text] takes in a request at most: org.json writes "/" and the control characters longer. */
fun requestBytes(text: String): Long = text.sumOf { c ->
    when {
        c == '/' || c == '"' || c == '\\' -> 2L
        c < ' ' || c in '\u2000'..'\u20ff' || c in '\u0080'..'\u00a0' -> 6L
        c < '\u0080' -> 1L
        else -> 3L
    }
}

/**
 * [items] in groups of one request each, in their order: at most [OPEN_BATCH] messages, [MAX_REQUEST] bytes ([bytes]
 * of each) and [OPEN_PARTS] encrypted [parts]. One too large by itself is in none: the node would never take it.
 */
fun <T> requestGroups(items: List<T>, bytes: (T) -> Long, parts: (T) -> Int = { 1 }): List<List<T>> {
    val groups = ArrayList<MutableList<T>>()
    var size = 0L
    var tried = 0
    for (item in items) {
        val itemSize = bytes(item)
        if (itemSize > MAX_REQUEST) continue
        if (groups.isEmpty() || groups.last().size == OPEN_BATCH || size + itemSize > MAX_REQUEST || tried + parts(item) > OPEN_PARTS) {
            groups += ArrayList<T>()
            size = 0
            tried = 0
        }
        groups.last() += item
        size += itemSize
        tried += parts(item)
    }
    return groups
}

/**
 * Asks [ask] for each of [groups] and hands its answers to [read]. A group that fails does not keep the next ones from
 * being read, but two in a row do (the node does not answer); the first failure is thrown at the end.
 */
private fun <T> readGroups(groups: List<List<T>>, ask: (List<T>) -> List<JSONObject?>, read: (List<T>, List<JSONObject?>) -> Unit) {
    var failure: Exception? = null
    var inARow = 0
    for (group in groups) {
        val answers = try {
            ask(group).also { inARow = 0 }
        } catch (e: Exception) {
            if (failure == null) failure = e
            if (++inARow == 2) break
            continue
        }
        read(group, answers)
    }
    failure?.let { throw it }
}

/**
 * [store] with the calls of [calls] not tried yet decrypted by [decrypt] (a batch of social_decrypt answers: null, or
 * the indexes opened and the message) and read as [me] reads them ([acceptMessage], or a group's key message,
 * [acceptGroupKey]); a message kept in part by an earlier build ([ChatMessage.incomplete]) is read again; then the one-part calls opened with the groups' keys ([readGroupMessages]).
 * The node is asked by groups ([requestGroups]); [onProgress] gets the store after each, so that a failure later loses
 * nothing of them.
 */
fun readNewMessages(
    store: ChatStore,
    calls: List<MessageCall>,
    me: String,
    decrypt: (List<MessageCall>) -> List<JSONObject?>,
    calls17: List<Message17Call> = emptyList(),
    openKeys: (List<Message17Call>) -> List<JSONObject?> = { emptyList() },
    onProgress: (ChatStore) -> Unit = {},
): ChatStore {
    // Contract v7's messages are another format (SocialMessageFormat.kt), read after the older ones: also when the
    // older ones fail, whose failure is then thrown at the end.
    var last = store
    val older = runCatching { readOlderMessages(store, calls, me, decrypt) { last = it; onProgress(it) } }
    val read = if (calls17.isEmpty()) older.getOrDefault(last) else readV17Messages(older.getOrDefault(last), calls17, me, openKeys, onProgress)
    older.getOrThrow()
    return read
}

/**
 * One request of [method] for some messages: each one's answer, null when it is not for the account, [NODE_REFUSED]
 * when the node refused it. Throws when it refused them all.
 */
private fun nodeOpen(rpc: NodeRpc, method: String, params: List<JSONObject>): List<JSONObject?> {
    val answers = rpc.batchSettled(method, params.map { JSONArray().put(it) })
    if (answers.isNotEmpty() && answers.all { it.isFailure }) answers.first().getOrThrow()
    return answers.map { if (it.isFailure) NODE_REFUSED else it.getOrNull() as? JSONObject }
}

/** The node's social_decrypt of older messages, a batch: for each call null (not for the account) or what it opened ([nodeOpen]). */
fun nodeDecrypt(rpc: NodeRpc): (List<MessageCall>) -> List<JSONObject?> = { group ->
    nodeOpen(rpc, "social_decrypt", group.map { JSONObject().put("parts", JSONArray(it.parts)) })
}

/**
 * The node's social_messageKey of v7 messages, a batch: for each call null (not for the account) or {messageKey,
 * entries} ([nodeOpen]).
 */
fun nodeOpenKeys(rpc: NodeRpc): (List<Message17Call>) -> List<JSONObject?> = { group ->
    nodeOpen(rpc, "social_messageKey", group.map { JSONObject().put("content", it.content) })
}

/** [call]'s message as the store keeps it, from what was read of it ([decoded]). */
fun storedMessage(call: Message17Call, decoded: DecodedMessage): ChatMessage = ChatMessage(
    call.hash, call.height, call.time, call.index, call.from, decoded.participants,
    text = decoded.body.text,
    textPassword = decoded.body.textPassword,
    hasMedia = decoded.body.media.isNotEmpty(),
    media = decoded.body.media,
    mediaType = decoded.body.mediaType,
    mediaPassword = decoded.body.mediaPassword,
    isReply = decoded.body.replyToMessageId.isNotEmpty(),
    replyTo = decoded.body.replyToMessageId,
    format = decoded.kind,
    messageId = call.messageId,
)

/**
 * [store] with the v7 message calls of [calls] not tried yet read as [me] (lowercase) reads them: public ones as they
 * are, clear ones only when they list [me], private ones opened by the node ([openKeys]: a batch of social_messageKey
 * answers, null or {messageKey, entries}; the account's key never leaves it), then checked here. A call is tried once:
 * one that is not for the account, or breaks the format, is never asked again (desktop messages-v17.js), one the node
 * refused ([NODE_REFUSED]) is.
 */
fun readV17Messages(store: ChatStore, calls: List<Message17Call>, me: String, openKeys: (List<Message17Call>) -> List<JSONObject?>): ChatStore =
    readV17Messages(store, calls, me, openKeys) {}

/** The same, [onProgress] as [readNewMessages]. */
private fun readV17Messages(
    store: ChatStore,
    calls: List<Message17Call>,
    me: String,
    openKeys: (List<Message17Call>) -> List<JSONObject?>,
    onProgress: (ChatStore) -> Unit,
): ChatStore {
    val known = store.messages.mapTo(HashSet()) { it.hash }
    val again = store.messages.filter { it.incomplete }.mapTo(HashSet()) { it.hash }
    val todo = calls.filter { it.hash in again || it.hash !in store.tried && it.hash !in known }
    if (todo.isEmpty()) return store
    val found = ArrayList<ChatMessage>()
    val toOpen = ArrayList<Pair<Message17Call, ByteArray>>()
    for (call in todo) {
        val content = runCatching { hexToBytes(call.content) }.getOrNull() ?: continue
        when (messageKind(content)) {
            KIND_PUBLIC -> decodePublicMessage(content, call.from)?.takeIf { me in it.participants }?.let { found += storedMessage(call, it) }
            KIND_PRIVATE -> if (!call.isPublic) toOpen += call to content
            // A clear message lists its participants: no node call for the others.
            KIND_CLEAR -> if (!call.isPublic && clearParticipants(content)?.contains(me) == true) toOpen += call to content
        }
    }
    // What needs no node is read already; one too large for a request counts as tried.
    val groups = requestGroups(toOpen, bytes = { (call, _) -> call.content.length + 200L })
    val waiting = groups.flatten().mapTo(HashSet()) { it.first.hash }
    var read = store.copy(tried = store.tried + todo.map { it.hash }.filter { it !in waiting }, messages = withRead(store.messages, found))
    if (read != store) onProgress(read)
    readGroups(groups, ask = { group -> openKeys(group.map { it.first }) }) { group, answers ->
        val opened = ArrayList<ChatMessage>()
        val tried = HashSet<String>()
        group.forEachIndexed { i, (call, content) ->
            val answer = answers.getOrNull(i)
            if (answer === NODE_REFUSED) return@forEachIndexed
            tried += call.hash
            if (answer == null) return@forEachIndexed
            val key = runCatching { hexToBytes(answer.optString("messageKey")) }.getOrNull() ?: return@forEachIndexed
            val entries = answer.optJSONArray("entries")?.let { a -> (0 until a.length()).map { a.optInt(it, -1) } }.orEmpty()
            openPrivateMessage(content, call.from, me, key, entries)?.let { opened += storedMessage(call, it) }
        }
        read = read.copy(tried = read.tried + tried, messages = withRead(read.messages, opened))
        onProgress(read)
    }
    return read
}

private fun readOlderMessages(
    store: ChatStore,
    calls: List<MessageCall>,
    me: String,
    decrypt: (List<MessageCall>) -> List<JSONObject?>,
    onProgress: (ChatStore) -> Unit,
): ChatStore {
    val again = store.messages.filter { it.incomplete }.mapTo(HashSet()) { it.hash }
    val todo = calls.filter { it.parts.size > 1 && (it.hash in again || it.hash !in store.tried) }
    if (todo.isEmpty()) return readGroupMessages(store, calls, emptyList())
    val known = store.messages.mapTo(HashSet()) { it.hash } - again
    val knownKeys = store.groupKeys.mapTo(HashSet()) { it.hash }
    val groups = requestGroups(todo, bytes = { call -> 200L + call.parts.sumOf { requestBytes(it) + 3 } }, parts = { it.parts.size })
    val waiting = groups.flatten().mapTo(HashSet()) { it.hash }
    var read = store.copy(tried = store.tried + todo.map { it.hash }.filter { it !in waiting })
    readGroups(groups, decrypt) { group, answers ->
        val found = ArrayList<ChatMessage>()
        val newKeys = ArrayList<GroupKey>()
        val tried = HashSet<String>()
        group.forEachIndexed { i, call ->
            val answer = answers.getOrNull(i)
            if (answer === NODE_REFUSED) return@forEachIndexed
            tried += call.hash
            if (answer == null || call.hash in known || call.hash in knownKeys) return@forEachIndexed
            val indexes = answer.optJSONArray("indexes")?.let { a -> (0 until a.length()).map { a.optInt(it, -1) } }.orEmpty()
            val plain = answer.optString("message")
            acceptMessage(call, plain, indexes, me)?.let { found += it }
                ?: acceptGroupKey(call, plain, indexes, me)?.let { newKeys += it }
        }
        read = read.copy(tried = read.tried + tried, messages = withRead(read.messages, found), groupKeys = read.groupKeys + newKeys)
        // The new keys open the one-part calls at once: saved without them, those would never be tried with these keys.
        if (newKeys.isNotEmpty()) read = readGroupMessages(read, calls, newKeys)
        onProgress(read)
    }
    return readGroupMessages(read, calls, emptyList())
}

/**
 * [store] with the one-part calls of [calls] opened by one of its groups' keys ([acceptGroupMessage]): those not
 * tried yet with every key, and those tried before with the keys just read ([newKeys]) only. The removal notices go
 * to [ChatStore.groupNotices].
 */
fun readGroupMessages(store: ChatStore, calls: List<MessageCall>, newKeys: List<GroupKey>): ChatStore {
    if (store.groupKeys.isEmpty()) return store
    val known = store.chatLines.mapTo(HashSet()) { it.hash }
    val single = calls.filter { it.parts.size == 1 && it.hash !in known }
    val (before, todo) = single.partition { it.hash in store.groupTried }
    val found = todo.mapNotNull { call -> store.groupKeys.firstNotNullOfOrNull { acceptGroupMessage(call, it) } } +
        (if (newKeys.isEmpty()) emptyList() else before.mapNotNull { call -> newKeys.firstNotNullOfOrNull { acceptGroupMessage(call, it) } })
    if (found.isEmpty() && todo.isEmpty()) return store
    val (notices, messages) = found.partition { it.kind == ChatMessage.REMOVED }
    return store.copy(
        messages = store.messages + messages,
        groupTried = store.groupTried + todo.map { it.hash },
        groupNotices = store.groupNotices + notices,
    )
}

/** The account's messages for the Social tab: read from the scan's calls with the node's key, kept on the phone. */
class SocialChats(private val context: Context) {
    var store by mutableStateOf(ChatStore())
        private set
    private var account: String? = null

    /** The last block whose calls were read ([update]): a group message waits for the node's last one. */
    @Volatile
    var readThrough = 0L
        private set

    private fun file(address: String) = file(context, address)

    /**
     * Loads [address]'s messages (another account's are not shown). An account with no file yet (imported here, or
     * new) starts with [firstStore], saved at once. Call off the main thread.
     */
    fun load(address: String) {
        if (account == address) return
        val f = file(address)
        val saved = if (f.exists()) runCatching { ChatStore.fromJson(JSONObject(f.readText())) }.getOrDefault(ChatStore()) else null
        // The account and its messages change together: a change meanwhile would write one's messages in the other's file.
        synchronized(lock) {
            account = address
            readThrough = 0L
            if (saved == null) save(address, firstStore(System.currentTimeMillis() / 1000)) else store = saved
        }
    }

    /**
     * Tries the calls not tried yet with the node's key and saves what changed: [calls] are those of the blocks
     * through [high]. Call off the main thread. What was read is merged into the store as it is once the node answered
     * ([withOpened]): a conversation hidden, renamed or read meanwhile stays so. When the node fails, what was read
     * before stays.
     */
    fun update(calls: List<MessageCall>, calls17: List<Message17Call>, high: Long, rpc: NodeRpc) {
        val address = account ?: return
        var read = store
        var savedAt = System.currentTimeMillis()
        fun keep() = change { if (account == address) withOpened(it, read) else it }
        try {
            read = readNewMessages(store, calls, address, nodeDecrypt(rpc), calls17, nodeOpenKeys(rpc)) {
                read = it
                // Many groups are read the first time: the file is written now and then, and at the end.
                if (System.currentTimeMillis() - savedAt > SAVE_EVERY_MS) {
                    keep()
                    savedAt = System.currentTimeMillis()
                }
            }
        } finally {
            keep()
        }
        if (account == address) readThrough = maxOf(readThrough, high)
    }

    /** Marks [conversation] read up to its last message. */
    fun markSeen(conversation: Conversation) {
        val last = conversation.last
        account?.let { ChatNotifications.cancel(context, it, conversation.key) }
        change { it.copy(seen = it.seen + (conversation.key to (last.height to last.index))) }
    }

    /** Keeps [publicKey], [address]'s message code once checked ([messageCodeFor]), to write to it. */
    fun setSharedKey(address: String, publicKey: String) = change { it.copy(sharedKeys = it.sharedKeys + (address.lowercase() to publicKey)) }

    /** Hides the conversation of [key] on this phone, or shows it again ([hidden] false). */
    fun setHidden(key: String, hidden: Boolean) {
        if (hidden) account?.let { ChatNotifications.cancel(context, it, key, gone = true) }
        change { it.copy(hiddenChats = if (hidden) it.hiddenChats + key else it.hiddenChats - key) }
    }

    /** Keeps the conversation of [key] at the top of the list, or no longer. */
    fun setPinned(key: String, pinned: Boolean) = change { it.copy(pinnedChats = if (pinned) it.pinnedChats + key else it.pinnedChats - key) }

    /** Mutes the conversation of [key]: its messages still come, without a notification; or no longer. */
    fun setMuted(key: String, muted: Boolean) {
        if (muted) account?.let { ChatNotifications.cancel(context, it, key) }
        change { it.copy(mutedChats = if (muted) it.mutedChats + key else it.mutedChats - key) }
    }

    /** Names the group of [key] [name] on this phone; blank takes the admin's name back. */
    fun setGroupName(key: String, name: String) = change {
        val trimmed = name.trim().take(MAX_GROUP_NAME)
        it.copy(groupNames = if (trimmed.isEmpty()) it.groupNames - key else it.groupNames + (key to trimmed))
    }

    /** Names [member] [name] in the group of [key] on this phone; blank takes their own name back. */
    fun setMemberName(key: String, member: String, name: String) = change {
        val trimmed = name.trim().take(MAX_GROUP_NAME)
        val names = it.memberNames[key].orEmpty().let { m -> if (trimmed.isEmpty()) m - member else m + (member to trimmed) }
        it.copy(memberNames = if (names.isEmpty()) it.memberNames - key else it.memberNames + (key to names))
    }

    // One change of the store at a time (the reads off the main thread, the user's changes on it): each starts from
    // the last one saved, and one file write at a time.
    private val lock = Any()

    private fun change(transform: (ChatStore) -> ChatStore) = synchronized(lock) {
        val address = account ?: return
        val next = transform(store)
        if (next != store) save(address, next)
    }

    private fun save(address: String, next: ChatStore) {
        store = next
        runCatching {
            val f = file(address)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(next.toJson().toString())
            if (!tmp.renameTo(f)) throw IOException("cannot save the messages")
        }
    }

    companion object {
        private const val SAVE_EVERY_MS = 5_000L

        /** The file of [address]'s messages, also read by the node's service ([ChatNotifications]). */
        fun file(context: Context, address: String) = File(File(context.filesDir, "social").also { it.mkdirs() }, "messages-$address.json")
    }
}
