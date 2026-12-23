package io.github.truongfelix.idenanode

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * The messages of contract v7 (SocialV17.kt) in the website's format, byte for byte: idena.social-ui v17
 * src/logic/messageFormat.ts, version byte 1, as the desktop reads and writes them (message-format.js; workspace
 * notes/social-v7-mod-v3.md, section 4). The contract never reads a message: the second argument of sendMessage /
 * sendPublicMessage is these bytes.
 *
 * Public: [1][0][the body as UTF-8 JSON, participants included].
 * Private ([1][1], recipients hidden by 2-byte view tags) and clear ([1][2], their addresses in the header):
 *   [1][kind][throwaway public key, 33][count, 1][clear: count x address, 20]
 *   count x ([private: view tag, 2][wrapped message key, 48])[key commitment, 32][nonce, 12][AES-256-GCM body]
 * The node opens the message key with the account's key (social_messageKey), which never leaves it; the body is
 * opened here. Encrypting needs secp256k1, which Android lacks: the node library does it (go/mobile/message.go).
 */

const val MESSAGE_FORMAT_VERSION = 1

/** The kinds of contract v7's messages, as the store and the conversation keys name them. */
const val KIND_PUBLIC = "public"
const val KIND_PRIVATE = "private"
const val KIND_CLEAR = "clear"

private val KIND_BYTES = mapOf(KIND_PUBLIC to 0, KIND_PRIVATE to 1, KIND_CLEAR to 2)

const val MAX_PRIVATE_PARTICIPANTS = 100
const val MAX_PUBLIC_PARTICIPANTS = 20

private const val PUBLIC_KEY_BYTES = 33
private const val ADDRESS_BYTES = 20
private const val VIEW_TAG_BYTES = 2
private const val MESSAGE_KEY_BYTES = 32
private const val WRAPPED_KEY_BYTES = MESSAGE_KEY_BYTES + 16
private const val COMMITMENT_BYTES = 32
private const val NONCE_BYTES = 12

private val LOWER_ADDRESS = Regex("^0x[0-9a-f]{40}$")
private val MESSAGE_ID = Regex("^[1-9][0-9]{0,18}$")

/** A message's body: its text, and what the website may add (a text or media on IPFS with its password, a reply). */
data class MessageBody(
    val text: String,
    val textPassword: String = "",
    val replyToMessageId: String = "",
    val media: String = "",
    val mediaType: String = "",
    val mediaPassword: String = "",
)

/** A v7 message read: its kind, its participants (the sender first, lowercase) and its body. */
data class DecodedMessage(val kind: String, val participants: List<String>, val body: MessageBody)

private fun label(name: String): ByteArray = "idena.social message v$MESSAGE_FORMAT_VERSION $name".toByteArray(Charsets.UTF_8)

/** HKDF-SHA256 with no salt (a hash length of zeros, RFC 5869), as the website, the desktop and the node use it. */
fun hkdfSha256(secret: ByteArray, info: ByteArray, length: Int): ByteArray {
    val extract = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(ByteArray(32), "HmacSHA256")) }.doFinal(secret)
    val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(extract, "HmacSHA256")) }
    val out = java.io.ByteArrayOutputStream()
    var block = ByteArray(0)
    var counter = 1
    while (out.size() < length) {
        mac.update(block)
        mac.update(info)
        mac.update(counter.toByte())
        block = mac.doFinal()
        out.write(block)
        counter++
    }
    return out.toByteArray().copyOf(length)
}

private fun commitmentOf(messageKey: ByteArray) = hkdfSha256(messageKey, label("key commitment"), COMMITMENT_BYTES)

private fun contentKey(messageKey: ByteArray) = hkdfSha256(messageKey, label("content key"), MESSAGE_KEY_BYTES)

/** The kind a content says it is ([KIND_PUBLIC], [KIND_PRIVATE], [KIND_CLEAR]), or null for no format read here. */
fun messageKind(content: ByteArray): String? {
    if (content.size < 2 || content[0].toInt() != MESSAGE_FORMAT_VERSION) return null
    return KIND_BYTES.entries.firstOrNull { it.value == content[1].toInt() }?.key
}

/** Participants: the sender first, then each other once; a message to oneself has the sender twice and no one else. */
fun checkParticipants(participants: List<String>?, sender: String, max: Int): Boolean {
    if (participants == null || participants.size < 2 || participants.size > max) return false
    if (!participants.all { LOWER_ADDRESS.matches(it) } || participants[0] != sender) return false
    val toSelf = participants.size == 2 && participants[1] == sender
    return toSelf || participants.toSet().size == participants.size
}

/** The strings of a JSON array (null when it is not one, or holds anything else). */
private fun stringList(value: Any?): List<String>? {
    val array = value as? JSONArray ?: return null
    return (0 until array.length()).map { array.opt(it) as? String ?: return null }
}

/** The body's fields of the right types, text or media; null otherwise (message-format.js readBody). */
private fun readBody(parsed: JSONObject, kind: String): MessageBody? {
    val text = parsed.opt("text") as? String ?: return null
    val optional = listOf("textPassword", "replyToMessageId", "media", "mediaType", "mediaPassword").map { key ->
        val value = parsed.opt(key)
        if (value != null && value !is String) return null
        (value as String?).orEmpty()
    }
    val (textPassword, replyTo, media, mediaType, mediaPassword) = optional
    if (kind == KIND_PUBLIC && (textPassword.isNotEmpty() || mediaPassword.isNotEmpty())) return null
    if (replyTo.isNotEmpty() && !MESSAGE_ID.matches(replyTo)) return null
    if ((media.isNotEmpty() && mediaType.isEmpty()) || (text.isEmpty() && media.isEmpty())) return null
    return MessageBody(
        text, textPassword, replyTo,
        media = media, mediaType = if (media.isNotEmpty()) mediaType else "",
        mediaPassword = if (media.isNotEmpty()) mediaPassword else "",
    )
}

/**
 * The body as UTF-8 JSON, its keys in the website's order and the empty ones left out, as JSON.stringify writes it;
 * [participants] first when given (a public or private message's, not a clear one's).
 */
fun bodyJson(body: MessageBody, participants: List<String>?): String = buildString {
    append('{')
    participants?.let { list -> append("\"participants\":[").append(list.joinToString(",") { jsonString(it) }).append("],") }
    append("\"text\":").append(jsonString(body.text))
    if (body.textPassword.isNotEmpty()) append(",\"textPassword\":").append(jsonString(body.textPassword))
    if (body.replyToMessageId.isNotEmpty()) append(",\"replyToMessageId\":").append(jsonString(body.replyToMessageId))
    if (body.media.isNotEmpty()) {
        append(",\"media\":").append(jsonString(body.media)).append(",\"mediaType\":").append(jsonString(body.mediaType))
        if (body.mediaPassword.isNotEmpty()) append(",\"mediaPassword\":").append(jsonString(body.mediaPassword))
    }
    append('}')
}

/** [bytes] as a JSON object, from strict UTF-8; null for anything else. */
private fun parseObject(bytes: ByteArray, from: Int = 0): JSONObject? = runCatching {
    val text = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes, from, bytes.size - from)).toString()
    JSONObject(text)
}.getOrNull()

/** A public message's content: [participants] (the sender first, 1 to 19 others), [body] (no password: not encrypted). */
fun encodePublicMessage(participants: List<String>, body: MessageBody): ByteArray {
    require(checkParticipants(participants, participants.firstOrNull().orEmpty(), MAX_PUBLIC_PARTICIPANTS)) {
        "a public message names 1 to 19 other accounts, each once"
    }
    require(body.textPassword.isEmpty() && body.mediaPassword.isEmpty()) { "a public message is not encrypted" }
    return byteArrayOf(MESSAGE_FORMAT_VERSION.toByte(), 0) + bodyJson(body, participants).toByteArray(Charsets.UTF_8)
}

/** A public message sent by [sender] (lowercase), or null when it breaks the format. */
fun decodePublicMessage(content: ByteArray, sender: String): DecodedMessage? {
    if (messageKind(content) != KIND_PUBLIC) return null
    val parsed = parseObject(content, 2) ?: return null
    val participants = stringList(parsed.opt("participants"))
    if (!checkParticipants(participants, sender, MAX_PUBLIC_PARTICIPANTS)) return null
    val body = readBody(parsed, KIND_PUBLIC) ?: return null
    return DecodedMessage(KIND_PUBLIC, participants!!, body)
}

/** A private or clear message's header: its kind, count, the participants it lists (clear), and where its parts are. */
class PrivateHeader(val kind: String, val count: Int, val participants: List<String>?, val headerSize: Int) {
    val nonceAt: Int
        get() = headerSize - NONCE_BYTES
    val commitmentAt: Int
        get() = nonceAt - COMMITMENT_BYTES
}

/** [content]'s header when it is a private or clear message of the format; null otherwise. */
fun readPrivateHeader(content: ByteArray): PrivateHeader? {
    val kind = messageKind(content)
    if (kind != KIND_PRIVATE && kind != KIND_CLEAR) return null
    var offset = 2
    fun take(length: Int): Int? = offset.takeIf { it + length <= content.size }?.also { offset += length }
    take(PUBLIC_KEY_BYTES) ?: return null
    val countAt = take(1) ?: return null
    val count = content[countAt].toInt() and 0xff
    if (count < 2 || count > MAX_PRIVATE_PARTICIPANTS) return null
    val participants = if (kind == KIND_CLEAR) {
        (0 until count).map { take(ADDRESS_BYTES)?.let { at -> bytesToHex(content.copyOfRange(at, at + ADDRESS_BYTES)) } ?: return null }
    } else null
    repeat(count) {
        if (kind == KIND_PRIVATE) take(VIEW_TAG_BYTES) ?: return null
        take(WRAPPED_KEY_BYTES) ?: return null
    }
    take(COMMITMENT_BYTES) ?: return null
    take(NONCE_BYTES) ?: return null
    // The body's 16 bytes of authentication tag, then at least its braces.
    if (content.size - offset < 18) return null
    return PrivateHeader(kind, count, participants, offset)
}

/** The participants a clear message lists (readable without any key), or null for another message. */
fun clearParticipants(content: ByteArray): List<String>? = readPrivateHeader(content)?.participants

/**
 * A private or clear message sent by [sender], opened for [reader] (lowercase) with what the node's social_messageKey
 * gave: the [messageKey] and the [entries] it opened. Null when it breaks any rule of the format: a reader never sees a
 * message other participants would read differently.
 */
fun openPrivateMessage(content: ByteArray, sender: String, reader: String, messageKey: ByteArray, entries: List<Int>): DecodedMessage? {
    val header = readPrivateHeader(content) ?: return null
    if (!LOWER_ADDRESS.matches(sender) || !LOWER_ADDRESS.matches(reader) || messageKey.size != MESSAGE_KEY_BYTES) return null
    // The node checked the commitment; checked again, it costs one hash.
    if (!commitmentOf(messageKey).contentEquals(content.copyOfRange(header.commitmentAt, header.commitmentAt + COMMITMENT_BYTES))) return null
    val plain = runCatching {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(contentKey(messageKey), "AES"), GCMParameterSpec(128, content, header.nonceAt, NONCE_BYTES))
        cipher.updateAAD(hexToBytes(sender))
        cipher.updateAAD(content, 0, header.headerSize)
        cipher.doFinal(content, header.headerSize, content.size - header.headerSize)
    }.getOrNull() ?: return null
    val parsed = parseObject(plain) ?: return null
    val participants = header.participants ?: stringList(parsed.opt("participants"))
    if (!checkParticipants(participants, sender, MAX_PRIVATE_PARTICIPANTS) || participants!!.size != header.count) return null
    // The reader opened exactly the entries at their places in the list (the sender's own is the first).
    val places = participants.indices.filter { participants[it] == reader }
    if (places.isEmpty() || places.size != entries.size || !entries.all { it in participants.indices && participants[it] == reader }) return null
    val body = readBody(parsed, header.kind) ?: return null
    return DecodedMessage(header.kind, participants, body)
}

/**
 * The conversation a v7 message belongs to ([conversationKey]: the participants sorted and distinct, joined by "-"): a
 * private one keeps the key of the conversations before contract v7, so they carry on, as on the website; clear and
 * public ones have their own ("clear:…", "public:…"), so a conversation never mixes kinds.
 */
fun conversationKeyOf(kind: String, participants: List<String>): String {
    val key = conversationKey(participants)
    return if (kind == KIND_PRIVATE) key else "$kind:$key"
}

/** The kind of the conversation of [key] ([conversationKeyOf]): [KIND_CLEAR] or [KIND_PUBLIC] by its prefix, else private. */
fun kindOfConversation(key: String): String = when {
    key.startsWith("$KIND_CLEAR:") -> KIND_CLEAR
    key.startsWith("$KIND_PUBLIC:") -> KIND_PUBLIC
    else -> KIND_PRIVATE
}

/** The people's part of a conversation key, its kind's prefix left out. */
fun peopleOfConversation(key: String): String = key.removePrefix("$KIND_CLEAR:").removePrefix("$KIND_PUBLIC:")

/** Whether the conversation of [key] may be one of [me]'s: a group's key does not say who is in it, another one names its people. */
fun isChatOf(key: String, me: String): Boolean = isGroupKey(key) || me.lowercase() in peopleOfConversation(key).split("-")

/** The kind's byte of [kind], as the node library's EncryptMessage takes it (1 private, 2 clear). */
fun kindByte(kind: String): Int = KIND_BYTES.getValue(kind)
