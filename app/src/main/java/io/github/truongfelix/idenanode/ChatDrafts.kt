package io.github.truongfelix.idenanode

import androidx.compose.runtime.mutableStateMapOf

/** What a conversation's field holds: its [text], the message it answers and the picture or video it carries. */
class ChatDraft(val text: String, val reply: ChatMessage? = null, val media: ChatMedia? = null) {
    /** Whether there is nothing to keep: a message picked to answer is chosen again in a tap. */
    val isEmpty: Boolean
        get() = text.isBlank() && media == null
}

/** The messages being written, by conversation key; [ChatDraftStore] keeps them on the phone. */
class ChatDrafts {
    /** Each conversation's text not sent yet. */
    val texts = mutableStateMapOf<String, String>()

    /** The message the text being written answers (contract v7). */
    val replies = mutableStateMapOf<String, ChatMessage>()

    /** The picture or video the message being written carries. */
    val media = mutableStateMapOf<String, ChatMedia>()

    /** What [key]'s message is sent with, its [text] without the spaces around it. */
    fun of(key: String, text: String) = ChatDraft(text, replies[key], media[key])

    /** Every draft that holds something. */
    fun all(): Map<String, ChatDraft> = (texts.keys + media.keys).associateWith { of(it, texts[it].orEmpty()) }.filterValues { !it.isEmpty }

    /** Puts back the drafts [kept] on the phone, each where nothing was written since. */
    fun restore(kept: Map<String, ChatDraft>) = kept.forEach { (key, draft) -> if (of(key, texts[key].orEmpty()).isEmpty) putBack(key, draft) }

    fun clear() {
        texts.clear()
        replies.clear()
        media.clear()
    }

    /** The node took [sent]: it leaves the field, what was written or chosen since stays. */
    fun sent(key: String, sent: ChatDraft) {
        if (texts[key]?.trim() == sent.text) texts.remove(key)
        if (replies[key] == sent.reply) replies.remove(key)
        if (media[key] === sent.media) media.remove(key)
    }

    /** Puts [failed] back in [key]'s field, whole, when it holds no text and no media by then; whether it did. */
    fun putBack(key: String, failed: ChatDraft): Boolean {
        if (!texts[key].isNullOrBlank() || key in media) return false
        texts[key] = failed.text
        failed.media?.let { media[key] = it }
        // It answers what it answered: a message picked since was for another text.
        if (failed.reply == null) replies.remove(key) else replies[key] = failed.reply
        return true
    }

    /**
     * Takes what is written for [from] to [to], the same people with another privacy; the message it answers stays in its
     * conversation. Nothing moves over a message being written in [to].
     */
    fun move(from: String, to: String) {
        if (from == to || !texts[to].isNullOrBlank() || to in media) return
        texts.remove(from)?.let { texts[to] = it }
        media.remove(from)?.let { media[to] = it }
    }
}
