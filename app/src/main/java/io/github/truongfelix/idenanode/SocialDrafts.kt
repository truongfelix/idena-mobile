package io.github.truongfelix.idenanode

import android.content.Context
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import org.json.JSONObject

/*
 * The editor's draft kept on the phone, so that closing the app loses nothing: one for posts and answers, as on the
 * desktop app (draft-storage.js). Its text and choices are written as they are typed; its media apart (it can be
 * megabytes), only when it changes.
 */

/** The draft's two files in [dir]. A file that is missing or cannot be read counts as nothing. */
class DraftStore(private val dir: File) {
    constructor(context: Context) : this(File(context.filesDir, "social").also { it.mkdirs() })

    private val textFile get() = File(dir, "draft.json")
    private val mediaFile get() = File(dir, "draft_media")

    fun load(): EditorContent {
        val json = runCatching { JSONObject(textFile.readText()) }.getOrDefault(JSONObject())
        return EditorContent(json.optString("text"), loadMedia(), json.optBoolean("textOnIpfs"), json.optString("topic"))
    }

    /** Saves all of [content] but its media ([saveMedia]). */
    fun saveText(content: EditorContent) {
        if (content.text.isEmpty() && content.topic.isEmpty() && !content.textOnIpfs) {
            textFile.delete()
            return
        }
        val json = JSONObject().put("text", content.text).put("topic", content.topic).put("textOnIpfs", content.textOnIpfs)
        replace(textFile) { it.writeText(json.toString()) }
    }

    fun saveMedia(image: ImageDraft?) {
        if (image == null) {
            mediaFile.delete()
            return
        }
        replace(mediaFile) { file ->
            DataOutputStream(file.outputStream().buffered()).use { out ->
                out.writeUTF(image.type)
                out.writeInt(image.chosen)
                out.writeInt(image.sizes.size)
                for ((size, bytes) in image.sizes) {
                    out.writeInt(size)
                    out.writeInt(bytes.size)
                    out.write(bytes)
                }
            }
        }
    }

    private fun loadMedia(): ImageDraft? = runCatching {
        val file = mediaFile.takeIf { it.exists() } ?: return null
        DataInputStream(file.inputStream().buffered()).use { input ->
            val type = input.readUTF()
            val chosen = input.readInt()
            val sizes = LinkedHashMap<Int, ByteArray>()
            repeat(input.readInt()) {
                val size = input.readInt()
                val length = input.readInt()
                if (length !in 1..file.length()) throw IOException("not a draft")
                sizes[size] = ByteArray(length).also(input::readFully)
            }
            ImageDraft(sizes, chosen, type).takeIf { chosen in sizes }
        }
    }.getOrNull()

    /** Writes a new file and renames it over [file], so a stop mid-write keeps the previous one. */
    private fun replace(file: File, write: (File) -> Unit) {
        val tmp = File(dir, file.name + ".tmp")
        try {
            write(tmp)
            if (!tmp.renameTo(file)) throw IOException("cannot write ${file.name}")
        } finally {
            tmp.delete()
        }
    }
}

/**
 * "This is your unfinished draft." with Discard, when the editor or a reply bar opens ([key]) on something left in it,
 * before the app was closed or since. [enabled]: not while a media is being prepared.
 */
@Composable
fun UnfinishedDraft(sending: SocialSending, key: Any?, enabled: Boolean) {
    var kept by remember(key) { mutableStateOf(sending.hasDraft) }
    // Sent or emptied: what is written next is new.
    LaunchedEffect(sending.hasDraft) { if (!sending.hasDraft) kept = false }
    if (!kept || !sending.hasDraft) return
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            t(R.string.social_draft_unfinished), Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = sending::discardDraft, enabled = enabled) { Text(t(R.string.social_draft_discard)) }
    }
}
