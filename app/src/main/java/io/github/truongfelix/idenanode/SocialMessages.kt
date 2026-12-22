package io.github.truongfelix.idenanode

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * idena.social's private messages (the contract's sendMessage), in its own format so that our apps and the website
 * read each other's (notes/social-messages.md in the workspace). The plain message is a JSON array, encrypted once per
 * participant (the sender first) with the participant's public key; the node encrypts and decrypts them
 * (social_encrypt / social_decrypt), its key never leaving it. On chain the sender, the time, the size and the number
 * of parts are public, the participants are not.
 */

/** A sendMessage call as found in a block: the message's encrypted [parts] (base64, one per participant) and its hash. */
data class MessageCall(
    val hash: String,
    val height: Long,
    val time: Long,
    val index: Int,
    /** The sender, lowercase. */
    val from: String,
    val parts: List<String>,
    /** keccak256 of the plain message, lowercase hex without 0x. */
    val messageHash: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("hash", hash).put("height", height).put("time", time).put("index", index).put("from", from)
        .put("parts", JSONArray(parts)).put("messageHash", messageHash)

    companion object {
        /** Parts larger than this (base64 characters) are not kept: a message with one is left out. */
        const val MAX_PART = 16_000

        /** The most parts kept (the node decrypts at most 256 at once). */
        const val MAX_PARTS = 256

        fun fromJson(json: JSONObject): MessageCall {
            val parts = json.getJSONArray("parts")
            return MessageCall(
                hash = json.getString("hash"),
                height = json.getLong("height"),
                time = json.getLong("time"),
                index = json.getInt("index"),
                from = json.getString("from"),
                parts = (0 until parts.length()).map { parts.getString(it) },
                messageHash = json.getString("messageHash"),
            )
        }

        /**
         * The message of a sendMessage call from its argument ({"message": [...], "messageHash", "encrypted": true});
         * null when it is not encrypted, has no part, or parts too large or too many. The website reads only those of 2
         * parts or more; one part is a group's message ([acceptGroupMessage]).
         */
        fun parse(hash: String, height: Long, time: Long, index: Int, from: String, argHex: String): MessageCall? {
            val text = runCatching { String(hexToBytes(argHex), Charsets.UTF_8) }.getOrNull() ?: return null
            val args = runCatching { JSONObject(text) }.getOrNull() ?: return null
            if (args.opt("encrypted")?.toString() != "true") return null
            val array = args.optJSONArray("message") ?: return null
            if (array.length() < 1 || array.length() > MAX_PARTS) return null
            val parts = (0 until array.length()).map { array.opt(it) as? String ?: return null }
            if (parts.any { it.isEmpty() || it.length > MAX_PART }) return null
            val messageHash = args.optString("messageHash").lowercase().removePrefix("0x")
            if (!HASH.matches(messageHash)) return null
            return MessageCall(hash, height, time, index, from.lowercase(), parts, messageHash)
        }

        private val HASH = Regex("^[0-9a-f]{64}$")
    }
}

/** A message as our apps show it: who sent it, to whom, and its text ("ipfs://<cid>" with [textPassword] when on IPFS). */
data class ChatMessage(
    val hash: String,
    val height: Long,
    val time: Long,
    val index: Int,
    val from: String,
    /** Every participant, lowercase, the sender first. */
    val participants: List<String>,
    val text: String,
    val textPassword: String = "",
    /** Whether it carries a picture or other media. */
    val hasMedia: Boolean = false,
    /** Its media: "ipfs://<cid>" or inline base64; empty without one, or when a build before pictures in chats read it ([lacksMedia]). */
    val media: String = "",
    /** The media's type as the message declares it (image/png, video/mp4...). */
    val mediaType: String = "",
    /** The key (base64) of a media on IPFS encrypted there, as [textPassword] for the text. */
    val mediaPassword: String = "",
    /** Whether it answers another message (a reply or a ❤️). */
    val isReply: Boolean = false,
    /** The id of the message it answers, as the contract numbers them; empty when it answers none. */
    val replyTo: String = "",
    /** The group's conversation ([groupConversationKey]) for a group's line; empty for idena.social's messages. */
    val group: String = "",
    /**
     * What a group's line is: a message (empty), a key message ([KEY]: [text] is the group's name) or its admin's
     * removal notice ([REMOVED]).
     */
    val kind: String = "",
    /** Who a removal notice ([REMOVED]) names. */
    val removed: List<String> = emptyList(),
    /**
     * A message of contract v7: its kind ([KIND_PRIVATE], [KIND_CLEAR], [KIND_PUBLIC]; SocialMessageFormat.kt); empty
     * for the older contracts' messages.
     */
    val format: String = "",
    /** Contract v7: the message's id, from its event. */
    val messageId: Long = 0,
) {
    /**
     * The conversation it belongs to: its group, or its participants sorted and distinct; a v7 message keeps its kind's
     * ([conversationKeyOf]: a private one continues the older conversations).
     */
    val conversation: String
        get() = group.ifEmpty { if (format.isEmpty()) conversationKey(participants) else conversationKeyOf(format, participants) }

    /** Whether it was read by a build that kept no media: its call is read again when the scan still has it. */
    val lacksMedia: Boolean
        get() = hasMedia && media.isEmpty()

    /** Whether an earlier build kept it without its media or, for a v7 answer, without what it answers. */
    val incomplete: Boolean
        get() = lacksMedia || format.isNotEmpty() && isReply && replyTo.isEmpty()

    /** A like of a message, as the website makes and counts them: an answer of [LIKE] alone. */
    val isLike: Boolean
        get() = isReply && text == LIKE && !hasMedia && kind.isEmpty() && group.isEmpty()

    /** Whether it can be liked and answered: only contract v7's messages have an id here. */
    val canAnswer: Boolean
        get() = messageId > 0

    fun toJson(): JSONObject = JSONObject()
        .put("hash", hash).put("height", height).put("time", time).put("index", index).put("from", from)
        .put("participants", JSONArray(participants)).put("text", text).put("textPassword", textPassword)
        .put("hasMedia", hasMedia).put("isReply", isReply).put("group", group).put("kind", kind)
        .also { json -> if (media.isNotEmpty()) json.put("media", media).put("mediaType", mediaType).put("mediaPassword", mediaPassword) }
        .also { json -> if (replyTo.isNotEmpty()) json.put("replyTo", replyTo) }
        .also { json -> if (removed.isNotEmpty()) json.put("removed", JSONArray(removed)) }
        .also { json -> if (format.isNotEmpty()) json.put("format", format).put("messageId", messageId) }

    companion object {
        /** A group's key message ([kind]). */
        const val KEY = "key"

        /** A group's removal notice ([kind]). */
        const val REMOVED = "removed"

        fun fromJson(json: JSONObject): ChatMessage {
            val participants = json.getJSONArray("participants")
            val removed = json.optJSONArray("removed") ?: JSONArray()
            return ChatMessage(
                hash = json.getString("hash"),
                height = json.getLong("height"),
                time = json.getLong("time"),
                index = json.getInt("index"),
                from = json.getString("from"),
                participants = (0 until participants.length()).map { participants.getString(it) },
                text = json.optString("text"),
                textPassword = json.optString("textPassword"),
                hasMedia = json.optBoolean("hasMedia"),
                media = json.optString("media"),
                mediaType = json.optString("mediaType"),
                mediaPassword = json.optString("mediaPassword"),
                isReply = json.optBoolean("isReply"),
                replyTo = json.optString("replyTo"),
                group = json.optString("group"),
                kind = json.optString("kind"),
                removed = (0 until removed.length()).map { removed.getString(it) },
                format = json.optString("format"),
                messageId = json.optLong("messageId"),
            )
        }
    }
}

/** A conversation's key: its participants (lowercase), sorted and distinct, joined by "-". */
fun conversationKey(participants: List<String>): String = participants.map { it.lowercase() }.distinct().sorted().joinToString("-")

private val ADDRESS = Regex("^0x[0-9a-f]{40}$")

/**
 * [call] as [me] (lowercase) reads it, from its decrypted [plain] text and the [indexes] of the parts the node's key
 * opened; null when the website's reader would drop it (asyncUtils.ts:840-945): a hash that does not match, as many
 * participants as parts, the sender first, lowercase addresses, no duplicate in a group, and exactly my parts opened.
 */
fun acceptMessage(call: MessageCall, plain: String, indexes: List<Int>, me: String): ChatMessage? {
    if (keccak256Hex(plain) != call.messageHash) return null
    val array = runCatching { JSONArray(plain) }.getOrNull() ?: return null
    val people = array.optJSONArray(0) ?: return null
    val participants = (0 until people.length()).map { people.opt(it) as? String ?: return null }
    if (participants.size != call.parts.size || participants.any { !ADDRESS.matches(it) }) return null
    if (participants[0] != call.from) return null
    if (participants.size > 2 && participants.distinct().size != participants.size) return null
    val mine = participants.indices.filter { participants[it] == me }
    if (mine.isEmpty() || indexes.sorted() != mine) return null
    // As the website: the first media only, its type and its key (idena.social-ui preV7/scan.ts).
    val media = array.optJSONArray(5)?.opt(0) as? String ?: ""
    return ChatMessage(
        call.hash, call.height, call.time, call.index, call.from, participants,
        text = array.opt(2) as? String ?: "",
        textPassword = array.opt(3) as? String ?: "",
        hasMedia = media.isNotEmpty(),
        media = media,
        mediaType = array.optJSONArray(6)?.opt(0) as? String ?: "",
        mediaPassword = array.opt(7) as? String ?: "",
        isReply = (array.opt(4) as? String).orEmpty().isNotEmpty(),
        replyTo = (array.opt(4) as? String).orEmpty(),
    )
}

/**
 * The plain message our apps send: idena.social's JSON array, as its JSON.stringify writes it: [sender, ...recipients],
 * no channel, the text, no text password, not a reply, no media, no tags.
 */
fun plainMessage(sender: String, recipients: List<String>, text: String): String = buildString {
    append("[[")
    (listOf(sender) + recipients).forEachIndexed { i, address ->
        if (i > 0) append(',')
        append(jsonString(address.lowercase()))
    }
    append("],\"\",").append(jsonString(text)).append(",\"\",\"\",[],[],\"\",[]]")
}

/** The argument of a sendMessage call: the encrypted [parts] in participant order, and the plain message's hash. */
fun sendMessageArgument(parts: List<String>, messageHash: String): String = buildString {
    append("{\"message\":[")
    parts.forEachIndexed { i, part ->
        if (i > 0) append(',')
        append(jsonString(part))
    }
    append("],\"messageHash\":").append(jsonString(messageHash)).append(",\"encrypted\":true}")
}

/**
 * [known] with the messages [found]: those not there yet, and those an earlier build kept in part
 * ([ChatMessage.incomplete]) read again in full.
 */
fun withRead(known: List<ChatMessage>, found: List<ChatMessage>): List<ChatMessage> {
    if (found.isEmpty()) return known
    val byHash = found.associateBy { it.hash }
    val hashes = known.mapTo(HashSet()) { it.hash }
    return known.map { if (it.incomplete) byHash[it.hash] ?: it else it } + found.filter { it.hash !in hashes }
}

/** [bytes] encrypted with a new key as [decryptIpfsFile] opens them, and that key in base64. */
fun encryptIpfsFile(bytes: ByteArray): Pair<ByteArray, String> {
    val random = SecureRandom()
    val key = ByteArray(32).also(random::nextBytes)
    val iv = ByteArray(12).also(random::nextBytes)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
    return iv + cipher.doFinal(bytes) to Base64.getEncoder().encodeToString(key)
}

/** A text the website stored on IPFS ([decryptIpfsFile]). Null when it does not open. */
fun decryptIpfsText(bytes: ByteArray, keyBase64: String): String? = decryptIpfsFile(bytes, keyBase64)?.let { String(it, Charsets.UTF_8) }

/**
 * A file the website encrypted before storing it on IPFS (a private message's text or media): `iv(12) ||
 * ciphertext+tag` (AES-256-GCM), its key in base64. Null when it does not open.
 */
fun decryptIpfsFile(bytes: ByteArray, keyBase64: String): ByteArray? = runCatching {
    val key = Base64.getDecoder().decode(keyBase64)
    if (key.size != 32 || bytes.size < 12 + 16) return null
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, bytes, 0, 12))
    cipher.doFinal(bytes, 12, bytes.size - 12)
}.getOrNull()

/**
 * A conversation: the others in it, its messages (oldest first), and whether it waits in Requests; a group with a
 * shared key has its [group] (its name, admin and members), its key messages and leaves among the messages. The likes
 * of its messages are apart ([likes], by the message's id); one whose message is not known stays among [messages].
 */
data class Conversation(
    val key: String,
    val others: List<String>,
    val messages: List<ChatMessage>,
    val isRequest: Boolean,
    val group: GroupState? = null,
    /** A group whose admin removed the account since the last key it holds: no Send there. */
    val removedMe: Boolean = false,
    val likes: Map<Long, List<ChatMessage>> = emptyMap(),
) {
    private val byId: Map<Long, ChatMessage> by lazy { messagesById(messages) }

    /** The message [message] answers, when it is in this conversation; a private one is never quoted in a public one. */
    fun answered(message: ChatMessage): ChatMessage? = answeredBy(message, byId)

    /** Who liked [message] (lowercase addresses), each once, the first first. */
    fun likedBy(message: ChatMessage): List<String> = if (message.canAnswer) likes[message.messageId].orEmpty().map { it.from }.distinct() else emptyList()

    val last: ChatMessage
        get() = messages.last()

    val isGroup: Boolean
        get() = others.size > 1 || group != null

    /** The kind of its messages ([kindOfConversation]): contract v7's clear and public ones have their own. */
    val kind: String
        get() = kindOfConversation(key)

    /** By message hash: the group's key message before it ([groupEventText] reads a change against it). */
    val previousKeys: Map<String, ChatMessage?> by lazy {
        var last: ChatMessage? = null
        messages.associate { m -> m.hash to last.also { if (m.kind == ChatMessage.KEY) last = m } }
    }
}

/** The messages an answer can name: contract v7's, by their id. */
private fun messagesById(messages: List<ChatMessage>) = messages.filter { it.canAnswer }.associateBy { it.messageId }

/**
 * The message [message] answers among [byId]: an earlier one and not a like, as on the website. The older contracts
 * numbered their messages apart: an answer made there names none of v7's.
 */
private fun answeredBy(message: ChatMessage, byId: Map<Long, ChatMessage>): ChatMessage? =
    if (!message.canAnswer) null
    else message.replyTo.toLongOrNull()?.let { byId[it] }?.takeIf { it.messageId < message.messageId && !it.isLike }

/**
 * The conversations of [messages] for [me], the latest first. One waits in Requests until [me] wrote in it or
 * someone in it is followed or marked to message ([Person.message]): a stranger's first message does not show among
 * the conversations.
 */
fun conversations(
    messages: List<ChatMessage>,
    me: String,
    people: Map<String, Person>,
    groupKeys: List<GroupKey> = emptyList(),
): List<Conversation> =
    (messages.filter { it.group.isEmpty() }.groupBy { it.conversation }
        .map { (key, list) ->
            val sorted = list.sortedWith(compareBy({ it.height }, { it.index }))
            val others = peopleOfConversation(key).split('-').filter { it != me }.ifEmpty { listOf(me) }
            val known = others.any { people[it]?.let { p -> p.following || p.message } == true }
            val byId = messagesById(sorted)
            val likes = sorted.filter { it.isLike }.mapNotNull { like -> answeredBy(like, byId)?.let { it.messageId to like } }
            val counted = likes.mapTo(HashSet()) { it.second.hash }
            Conversation(
                key, others, sorted.filter { it.hash !in counted }, isRequest = !known && sorted.none { it.from == me },
                likes = likes.groupBy({ it.first }, { it.second }),
            )
        } + groupConversations(messages.filter { it.group.isNotEmpty() }, groupKeys, me, people))
        .sortedWith(compareByDescending<Conversation> { it.last.height }.thenByDescending { it.last.index })

/**
 * The unread messages of [conversation] for [me]: those from others (a group's key messages too) after [seen] (a
 * height and index), after [me]'s own last message (answering is reading), and from [readBefore] on (a block time;
 * null: no such limit). A like is never unread: it counts on its message.
 */
fun unreadMessages(conversation: Conversation, me: String, seen: Pair<Long, Int>?, readBefore: Long? = null): List<ChatMessage> {
    val mine = conversation.messages.lastOrNull { it.from == me }
    val after = listOfNotNull(seen, mine?.let { it.height to it.index }).maxWithOrNull(compareBy({ it.first }, { it.second }))
    return conversation.messages.filter {
        it.from != me && !it.isLike && (after == null || it.height > after.first || it.height == after.first && it.index > after.second) &&
            (readBefore == null || it.time >= readBefore)
    }
}

/** How many messages of [conversation] are unread for [me] ([unreadMessages]). */
fun unreadCount(conversation: Conversation, me: String, seen: Pair<Long, Int>?, readBefore: Long? = null): Int =
    unreadMessages(conversation, me, seen, readBefore).size

/** A public key as the node writes it ("0x" optional), in lowercase hex without 0x; null when it is not one (33, 64 or 65 bytes). */
fun publicKeyHex(text: String): String? {
    val hex = text.removePrefix("0x").lowercase()
    return hex.takeIf { it.length in setOf(66, 128, 130) && it.all { c -> c in "0123456789abcdef" } }
}

/** The blocks asked again for a key at most (the newest calls of the address first). */
const val KEY_LOOKUP_BLOCKS = 3

/**
 * The public key to encrypt a message for [address] (lowercase), or null when none is known: the one of its identity
 * ([identityKey]: an address that activated an invitation), else one the scan kept from its calls ([scannedKeys]), else
 * one read again from a block where it called the contract ([callHeights], newest first; [keysAt] asks the node for a
 * block's calls and their keys). An address that never signed anything has none: no message can be encrypted for it.
 */
fun findPublicKey(
    address: String,
    identityKey: (String) -> String,
    scannedKeys: Map<String, String>,
    callHeights: List<Long>,
    keysAt: (Long) -> Map<String, String>,
): String? {
    publicKeyHex(identityKey(address))?.let { return it }
    scannedKeys[address]?.let(::publicKeyHex)?.let { return it }
    for (height in callHeights.take(KEY_LOOKUP_BLOCKS)) {
        keysAt(height)[address]?.let(::publicKeyHex)?.let { return it }
    }
    return null
}
