package io.github.truongfelix.idenanode

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

/*
 * idena.social contract v7, the one website v17 brought (idena.social 6a03e92, deployed at block 11,692,747; the apps
 * name a contract by the website version that brought it: "v17"). Its events hold ids only: a post's id, what it
 * answers and its channel come from the makePost event, its text and media from the call's argument; likes, unlikes
 * and deletions are events of their own; tips are in base units (10^-18 iDNA); messages are raw bytes in the call's
 * second argument (SocialMessageFormat.kt). The rules follow idena.social-ui v17 (src/logic/contract.ts,
 * contractScan.ts), as the desktop app does (renderer/screens/social/v17.js).
 */

/** The bytes of a 0x hex text, or null. */
fun v17Bytes(hex: String?): ByteArray? {
    val clean = hex.orEmpty().removePrefix("0x").removePrefix("0X")
    if (clean.length % 2 != 0 || clean.any { Character.digit(it, 16) < 0 }) return null
    return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

/** An event's 20-byte address as lowercase 0x hex, or null. */
fun v17Address(hex: String?): String? = v17Bytes(hex)?.takeIf { it.size == 20 }?.let(::bytesToHex)

/** An event's 16-byte little-endian id, or null (0, or above 2^53 as the website reads it). */
fun v17Id(hex: String?): Long? {
    val bytes = v17Bytes(hex)?.takeIf { it.size == 16 } ?: return null
    val id = BigInteger(1, bytes.reversedArray())
    return id.takeIf { it.signum() > 0 && it <= MAX_SAFE_ID }?.toLong()
}

private val MAX_SAFE_ID = BigInteger.valueOf((1L shl 53) - 1)

/** An event's UTF-8 text, "" for no bytes, or null when it is no UTF-8. */
fun v17Text(hex: String?): String? {
    val bytes = v17Bytes(hex) ?: return null
    val decoder = Charsets.UTF_8.newDecoder()
    return runCatching { decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrNull()
}

/** An event's big-endian amount in base units (10^-18 iDNA) as iDNA in plain decimal text, or null. */
fun v17Idna(hex: String?): String? {
    val bytes = v17Bytes(hex)?.takeIf { it.size <= 32 } ?: return null
    val units = BigInteger(1, bytes)
    val idna = BigDecimal(units).movePointLeft(18).stripTrailingZeros()
    return if (idna.signum() == 0) "0" else idna.toPlainString()
}

private val REFERENCE = Regex("^[1-9][0-9]{0,15}$")

/** A referenced post id of a makePost event: "" for none, else the id's decimal text; null when malformed. */
private fun v17Reference(hex: String?): String? {
    val value = v17Text(hex) ?: return null
    return if (value.isEmpty() || REFERENCE.matches(value)) value else null
}

/** The largest message content kept (bytes): a larger one is left out. */
const val MAX_MESSAGE_CONTENT = 256 * 1024

/** A like or unlike of a v17 post ([like] false: an unlike), [eventIndex] its order inside its call. */
data class LikeCall(
    val hash: String,
    val height: Long,
    val time: Long,
    val index: Int,
    val eventIndex: Int,
    /** The account, lowercase. */
    val from: String,
    val postId: Long,
    val like: Boolean,
) {
    fun toJson(): JSONObject = JSONObject().put("hash", hash).put("height", height).put("time", time).put("index", index)
        .put("eventIndex", eventIndex).put("from", from).put("postId", postId).put("like", like)

    companion object {
        fun fromJson(json: JSONObject) = LikeCall(
            json.getString("hash"), json.getLong("height"), json.getLong("time"), json.getInt("index"),
            json.optInt("eventIndex"), json.getString("from"), json.getLong("postId"), json.getBoolean("like"),
        )
    }
}

/** A deletePost of a v17 post: it counts when [from] is the post's author ([deletedIds]). */
data class DeleteCall(
    val hash: String,
    val height: Long,
    val time: Long,
    val index: Int,
    val eventIndex: Int,
    val from: String,
    val postId: Long,
) {
    fun toJson(): JSONObject = JSONObject().put("hash", hash).put("height", height).put("time", time).put("index", index)
        .put("eventIndex", eventIndex).put("from", from).put("postId", postId)

    companion object {
        fun fromJson(json: JSONObject) = DeleteCall(
            json.getString("hash"), json.getLong("height"), json.getLong("time"), json.getInt("index"),
            json.optInt("eventIndex"), json.getString("from"), json.getLong("postId"),
        )
    }
}

/** A v17 message (sendMessage or sendPublicMessage), its [content] as 0x hex, opened later (SocialMessageFormat.kt). */
data class Message17Call(
    val hash: String,
    val height: Long,
    val time: Long,
    val index: Int,
    val from: String,
    val messageId: Long,
    val isPublic: Boolean,
    val content: String,
) {
    fun toJson(): JSONObject = JSONObject().put("hash", hash).put("height", height).put("time", time).put("index", index)
        .put("from", from).put("messageId", messageId).put("public", isPublic).put("content", content)

    companion object {
        fun fromJson(json: JSONObject) = Message17Call(
            json.getString("hash"), json.getLong("height"), json.getLong("time"), json.getInt("index"),
            json.getString("from"), json.getLong("messageId"), json.optBoolean("public"), json.getString("content"),
        )
    }
}

/** Thrown when the node returns contract calls without their events: never read as "nothing happened". */
class NoCallEventsException : java.io.IOException("The node does not return the events of contract calls")

/**
 * The activity of contract v7 calls (bcn_contractCalls asked with `events: true`), each from the contract's own events
 * of an accepted call: posts (with their id), tips, likes and unlikes, deletions and messages, and the callers' public
 * keys. A call without its events list comes from a node that does not return them: that throws.
 */
fun v17Activity(calls: JSONArray, version: SocialVersion = CURRENT_VERSION): BlockCalls {
    val posts = ArrayList<PostCall>()
    val tips = ArrayList<TipCall>()
    val likes = ArrayList<LikeCall>()
    val deletes = ArrayList<DeleteCall>()
    val messages = ArrayList<Message17Call>()
    val keys = HashMap<String, String>()
    val own = version.address.lowercase()
    for (i in 0 until calls.length()) {
        val call = calls.getJSONObject(i)
        val from = call.getString("from").lowercase()
        publicKeyHex(call.optString("senderPubKey"))?.let { keys[from] = it }
        val events = call.optJSONArray("events") ?: throw NoCallEventsException()
        if (!call.optBoolean("success", true)) continue
        val hash = call.getString("hash")
        val height = call.getLong("height")
        val time = call.getLong("timestamp")
        val index = call.getInt("index")
        val args = call.optJSONArray("args")
        for (e in 0 until events.length()) {
            val event = events.getJSONObject(e)
            if (event.optString("contract", own).lowercase() != own) continue
            val a = event.optJSONArray("args") ?: JSONArray()
            fun arg(n: Int): String? = if (n < a.length()) a.optString(n) else null
            // The event's caller is the call's sender: a direct call (the contract refuses the others).
            if (v17Address(arg(0)) != from) continue
            when (event.optString("event")) {
                "makePost" -> {
                    val id = v17Id(arg(1)) ?: continue
                    val channel = v17Text(arg(2)) ?: continue
                    val replyTo = v17Reference(arg(3)) ?: continue
                    val post = PostCall.parse(hash, height, time, index, from, args?.optString(0).orEmpty(), version) ?: continue
                    posts += post.copy(id = id, channel = channel, replyTo = replyTo)
                }
                "like", "unlike" -> v17Id(arg(1))?.let {
                    likes += LikeCall(hash, height, time, index, e, from, it, event.optString("event") == "like")
                }
                "deletePost" -> v17Id(arg(1))?.let { deletes += DeleteCall(hash, height, time, index, e, from, it) }
                "sendTip" -> {
                    val postId = v17Id(arg(2)) ?: continue
                    val tipAmount = v17Idna(arg(3)) ?: continue
                    val amount = v17Idna(arg(4)) ?: continue
                    tips += TipCall(hash, height, time, index, from, postId.toString(), tipAmount, amount, atomic = true)
                }
                "sendMessage", "sendPublicMessage" -> {
                    val messageId = v17Id(arg(1)) ?: continue
                    val content = v17Bytes(if (args != null && args.length() > 1) args.optString(1) else null) ?: continue
                    if (content.isEmpty() || content.size > MAX_MESSAGE_CONTENT) continue
                    messages += Message17Call(
                        hash, height, time, index, from, messageId, event.optString("event") == "sendPublicMessage",
                        bytesToHex(content),
                    )
                }
            }
        }
    }
    return BlockCalls(posts, tips, keys = keys, likes = likes, deletes = deletes, messages17 = messages)
}

/**
 * The likes that count, by post id: each account's last like or unlike of a post (in chain order) when it is a like,
 * in chain order.
 */
fun lastLikes(likes: List<LikeCall>): Map<Long, List<LikeCall>> {
    val last = LinkedHashMap<Pair<Long, String>, LikeCall>()
    for (like in likes.sortedWith(compareBy({ it.height }, { it.index }, { it.eventIndex }))) {
        last.remove(like.postId to like.from)
        last[like.postId to like.from] = like
    }
    return last.values.filter { it.like }.groupBy { it.postId }
}

/** The ids of the posts their own author deleted (the contract refuses anyone else; checked again here). */
fun deletedIds(deletes: List<DeleteCall>, posts: List<PostCall>): Set<Long> {
    val authors = posts.filter { it.id > 0 }.associate { it.id to it.author }
    return deletes.filter { authors[it.postId] == it.from }.mapTo(HashSet()) { it.postId }
}

/** The objects of a JSON array; none for no array. */
fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }
