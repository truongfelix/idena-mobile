package io.github.truongfelix.idenanode

import android.content.Context
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/*
 * The messages being written and those on their way, kept on the phone so that closing the app loses neither: one file
 * by account, and a file for each picture or video. A media is kept with its encrypted file and key ([ChatMedia.sealed]):
 * a message tried again after a restart then finds its file stored, and does not pay for it twice.
 */

/** What is kept of an account's messages not in its conversations yet: by conversation key its draft, and those on their way. */
data class UnsentMessages(val drafts: Map<String, ChatDraft> = emptyMap(), val outgoing: List<OutgoingMessage> = emptyList())

/** The unsent messages of the account [address] in [dir]. A file that is missing or cannot be read counts as nothing. */
class ChatDraftStore(private val dir: File, address: String) {
    constructor(context: Context, address: String) : this(File(context.filesDir, "social"), address)

    private val file = File(dir, "message_drafts-$address.json")
    private val mediaDir = File(dir, "message_media-$address")

    fun load(): UnsentMessages {
        val json = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return UnsentMessages()
        val drafts = json.optJSONArray("drafts").objects().mapNotNull { o -> runCatching { o.getString("conversation") to draftOf(o) }.getOrNull() }
        val outgoing = json.optJSONArray("outgoing").objects().mapIndexedNotNull { i, o -> runCatching { outgoingOf(i.toLong(), o) }.getOrNull() }
        return UnsentMessages(drafts.filter { (_, draft) -> !draft.isEmpty }.toMap(), outgoing)
    }

    /** Saves [unsent] in place of what was kept; the media no message holds any more go. */
    fun save(unsent: UnsentMessages) {
        val media = (unsent.drafts.values + unsent.outgoing.map { it.draft }).mapNotNull { it.media }.associateBy { it.id }
        if (media.isNotEmpty()) mediaDir.mkdirs()
        // The media first: the list never names one that is not there.
        media.values.forEach { if (!mediaFile(it.id).exists()) writeWhole(mediaFile(it.id)) { file -> writeMedia(file, it) } }
        if (unsent.drafts.isEmpty() && unsent.outgoing.isEmpty()) file.delete()
        else {
            val drafts = JSONArray(unsent.drafts.map { (key, draft) -> json(key, draft) })
            val outgoing = JSONArray(unsent.outgoing.map(::json))
            dir.mkdirs()
            writeWhole(file) { it.writeText(JSONObject().put("drafts", drafts).put("outgoing", outgoing).toString()) }
        }
        mediaDir.listFiles().orEmpty().filter { it.name !in media }.forEach { it.delete() }
        if (media.isEmpty()) mediaDir.delete()
    }

    private fun mediaFile(id: String) = File(mediaDir, id)

    private fun json(conversation: String, draft: ChatDraft) = JSONObject().put("conversation", conversation).put("text", draft.text)
        .also { o -> draft.reply?.let { o.put("reply", it.toJson()) } }
        .also { o -> draft.media?.let { o.put("media", it.id) } }

    private fun json(out: OutgoingMessage) = json(out.conversation, out.draft).put("time", out.time).put("before", JSONArray(out.before.toList()))
        .also { o -> out.hash?.let { o.put("hash", it) } }
        .also { o -> out.failed?.let { o.put("failed", it.reason).put("unsure", it.unsure) } }

    private fun draftOf(o: JSONObject) = ChatDraft(o.optString("text"), o.optJSONObject("reply")?.let(ChatMessage::fromJson), o.optString("media").takeIf { it.isNotEmpty() }?.let(::readMedia))

    /** One whose transaction is not known, and that is not said failed, was with the node when the app ended: it may have gone. */
    private fun outgoingOf(id: Long, o: JSONObject): OutgoingMessage {
        val hash = o.optString("hash").ifEmpty { null }
        val before = o.optJSONArray("before")
        val step = when {
            o.has("failed") -> SendStep.Failed(o.getString("failed"), o.optBoolean("unsure"))
            hash != null -> SendStep.Taken(hash)
            else -> SendStep.Failed(t(R.string.chat_unsure_closed), unsure = true)
        }
        val draft = draftOf(o)
        // What it was sent with counts for a retry: without its picture it would be another message.
        if (o.has("media") && draft.media == null && draft.text.isEmpty()) throw IOException("its media is missing")
        return OutgoingMessage(id, o.getString("conversation"), draft, o.getLong("time"), step, hash, before?.let { a -> (0 until a.length()).mapTo(HashSet()) { a.getString(it) } }.orEmpty())
    }

    private fun writeMedia(file: File, media: ChatMedia) = DataOutputStream(file.outputStream().buffered()).use { out ->
        writeImage(out, media.image)
        val (bytes, key) = media.sealed
        out.writeUTF(key)
        out.writeInt(bytes.size)
        out.write(bytes)
    }

    private fun readMedia(id: String): ChatMedia? = runCatching {
        // The name comes from the list: only one of this folder.
        val file = mediaDir.listFiles().orEmpty().firstOrNull { it.name == id } ?: return null
        DataInputStream(file.inputStream().buffered()).use { input ->
            val image = readImage(input, file.length()) ?: return null
            val key = input.readUTF()
            ChatMedia(image, id, readBytes(input, file.length()) to key)
        }
    }.getOrNull()
}
