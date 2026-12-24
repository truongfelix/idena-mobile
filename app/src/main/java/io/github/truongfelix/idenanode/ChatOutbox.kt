package io.github.truongfelix.idenanode

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/*
 * The messages on their way: each shows in its conversation from the moment its fee is accepted until it is read in a
 * block, or until the person decides what to do with one that did not go. Kept on the phone, as the drafts ([ChatDraftStore]).
 */

/** Where a paid action stands once confirmed ([SocialSending.send]). */
sealed interface SendStep {
    /** The node is being asked to take it. */
    data object Started : SendStep

    /** The node took it, as transaction [hash]: it waits for its block. */
    data class Taken(val hash: String) : SendStep

    /** It is in a block. */
    data object InBlock : SendStep

    /** It did not go, for [reason]; [unsure]: the node may have taken it, its answer never came. */
    data class Failed(val reason: String, val unsure: Boolean) : SendStep
}

/** A message on its way in [conversation]: what it was sent with, when (seconds), its transaction once known, and where it stands. */
data class OutgoingMessage(
    val id: Long,
    val conversation: String,
    val draft: ChatDraft,
    val time: Long,
    val step: SendStep = SendStep.Started,
    val hash: String? = null,
    /** The account's messages the conversation had when it was sent: one read later with its text may be it ([ChatOutbox.shown]). */
    val before: Set<String> = emptySet(),
    /** One of its tries may have gone: a later try that did not go does not say that it did not ([SendStep.Failed.unsure]). */
    val maySent: Boolean = (step as? SendStep.Failed)?.unsure == true,
) {
    val failed: SendStep.Failed?
        get() = step as? SendStep.Failed

    /** It as the conversation's bubbles show a message, from [me]. */
    fun asMessage(me: String): ChatMessage = ChatMessage(
        "out:$id", Long.MAX_VALUE, time, 0, me,
        listOf(me) + peopleOfConversation(conversation).split('-').filter { it != me },
        text = draft.text,
        hasMedia = draft.media != null,
        mediaType = draft.media?.image?.type.orEmpty(),
        isReply = draft.reply != null,
        replyTo = draft.reply?.messageId?.toString().orEmpty(),
        format = kindOfConversation(conversation),
    )
}

private fun hashKey(hash: String) = hash.lowercase().removePrefix("0x")

class ChatOutbox {
    var items by mutableStateOf<List<OutgoingMessage>>(emptyList())
        private set
    private var lastId = 0L

    /** [draft] leaves for [conversation] at [now] (seconds), after the account's messages [before] there; the id it has here. */
    fun start(conversation: String, draft: ChatDraft, now: Long, before: Set<String>): Long {
        val id = ++lastId
        items = items + OutgoingMessage(id, conversation, draft, now, before = before)
        return id
    }

    /**
     * The message [id], which did not go, is tried again at [now] (seconds). It keeps what was there at its first try: that
     * try may be the one that comes. False when it came meanwhile ([settle]): it is not to be sent again.
     */
    fun startAgain(id: Long, now: Long): Boolean {
        val first = items.firstOrNull { it.id == id } ?: return false
        items = items.filter { it.id != id } + first.copy(time = now, step = SendStep.Started, hash = null)
        return true
    }

    fun step(id: Long, step: SendStep) {
        items = items.map { if (it.id == id) it.after(step) else it }
    }

    private fun OutgoingMessage.after(step: SendStep): OutgoingMessage = when (step) {
        // Its transaction is known: what becomes of it is no longer uncertain.
        is SendStep.Taken -> copy(step = step, hash = step.hash, maySent = false)
        is SendStep.Failed -> (maySent || step.unsure).let { copy(step = step.copy(unsure = it), maySent = it) }
        else -> copy(step = step)
    }

    fun remove(id: Long) {
        items = items.filter { it.id != id }
    }

    /** Puts back [kept], from before the app was closed, ahead of those sent since; the ids they have now. */
    fun restore(kept: List<OutgoingMessage>): List<OutgoingMessage> {
        val restored = kept.map { it.copy(id = ++lastId) }
        items = restored + items
        return restored
    }

    fun clear() {
        items = emptyList()
    }

    /**
     * Lets go of the pictures and videos of those now among [messages] (the account's, [me]); which transactions were theirs
     * stays known. One said uncertain that came ([arrived]) leaves, and what came is not taken for another.
     */
    fun settle(messages: List<ChatMessage>, me: String) {
        for ((conversation, here) in items.groupBy { it.conversation }) {
            if (here.none { it.failed?.unsure == true }) continue
            val came = arrived(here, messages.filter { it.conversation == conversation }, me)
            if (came.isEmpty()) continue
            items = items.filter { it.id !in came }.map { if (it.conversation == conversation) it.copy(before = it.before + came.values) else it }
        }
        if (items.none { it.hash != null && it.draft.media != null }) return
        val read = messages.mapTo(HashSet()) { hashKey(it.hash) }
        items = items.map { if (it.hash != null && hashKey(it.hash) in read) it.copy(draft = ChatDraft(it.draft.text)) else it }
    }

    /**
     * Those of [conversation] its [messages] (all those read) do not hold yet, the first sent first. One said uncertain
     * leaves once a message of [me] read since says the same ([arrived]).
     */
    fun shown(conversation: String, messages: List<ChatMessage>, me: String): List<OutgoingMessage> {
        val here = items.filter { it.conversation == conversation }
        if (here.isEmpty()) return here
        val read = messages.mapTo(HashSet()) { hashKey(it.hash) }
        val came = arrived(here, messages, me)
        // Its transaction read: it went, whatever was said of it.
        return here.filterNot { out -> out.hash != null && hashKey(out.hash) in read || out.id in came }
    }
}

/**
 * Of [here], a conversation's messages on their way, those said uncertain that came: their ids, each with the hash of the
 * one of its [messages] that is it, from [me], read since and saying the same. One read is one of them only, the first sent first.
 */
private fun arrived(here: List<OutgoingMessage>, messages: List<ChatMessage>, me: String): Map<Long, String> {
    val unsure = here.filter { it.failed?.unsure == true }
    if (unsure.isEmpty()) return emptyMap()
    val own = here.mapNotNullTo(HashSet()) { out -> out.hash?.let(::hashKey) }
    val left = messages.filterTo(ArrayList()) { it.from == me && hashKey(it.hash) !in own }
    val came = HashMap<Long, String>()
    for (out in unsure) {
        val at = left.indexOfFirst { it.hash !in out.before && it.text == out.draft.text && it.hasMedia == (out.draft.media != null) }
        if (at >= 0) came[out.id] = left.removeAt(at).hash
    }
    return came
}

/** Which messages were seen leaving a conversation, from those there when it was opened ([here]): each brings the list to its end once. */
class SeenLeaving(here: List<OutgoingMessage>) {
    private val seen = here.mapTo(HashSet()) { it.id to it.time }

    /** Whether [last], the last one on its way now, has just left, or left again: not one that was there, nor one that failed. */
    fun leaves(last: OutgoingMessage?): Boolean = last != null && seen.add(last.id to last.time) && last.failed == null
}

/**
 * Those of [sent] still worth keeping on the phone, given the account's [messages]: not those read. One read stays while
 * its conversation has one that may have gone, which could else be taken for it ([ChatOutbox.shown]).
 */
fun unsentToKeep(sent: List<OutgoingMessage>, messages: List<ChatMessage>): List<OutgoingMessage> {
    if (sent.isEmpty()) return sent
    val read = messages.mapTo(HashSet()) { hashKey(it.hash) }
    val open = sent.filter { it.step == SendStep.Started || it.failed?.unsure == true }.mapTo(HashSet()) { it.conversation }
    return sent.filter { it.hash == null || hashKey(it.hash) !in read || it.conversation in open }
}

/** What a conversation's row says under its name, and how: something to finish or that did not go stands out. */
data class RowLine(val text: String, val kind: Kind = Kind.Message) {
    enum class Kind { Message, Draft, NotSent }
}

/** What is being written, or was sent with [text] and [media], in one line. */
private fun draftLine(text: String, media: ChatMedia?): String =
    messagePreview(ChatMessage("", 0, 0, 0, "", emptyList(), text.trim(), hasMedia = media != null, mediaType = media?.image?.type.orEmpty()))

/**
 * The line of a conversation's row: its message that did not go, else the one being written ([draft], [media]), else the
 * last of [outgoing], else its [last] message, with who wrote it when it is the account ([me]) or in a [group].
 */
fun rowLine(last: ChatMessage?, group: Boolean, me: String, names: Map<String, String>, draft: String = "", media: ChatMedia? = null, outgoing: List<OutgoingMessage> = emptyList()): RowLine {
    val failed = outgoing.lastOrNull { it.failed != null }
    val sent = outgoing.lastOrNull()
    return when {
        failed != null -> RowLine(t(if (failed.failed?.unsure == true) R.string.chat_row_unsure else R.string.chat_row_not_sent, draftLine(failed.draft.text, failed.draft.media)), RowLine.Kind.NotSent)
        draft.isNotBlank() || media != null -> RowLine(t(R.string.chat_row_draft, draftLine(draft, media)), RowLine.Kind.Draft)
        sent != null -> RowLine(t(R.string.chat_row_from, t(R.string.chat_you), draftLine(sent.draft.text, sent.draft.media)))
        last == null -> RowLine("")
        last.from == me -> RowLine(t(R.string.chat_row_from, t(R.string.chat_you), messagePreview(last)))
        group -> RowLine(t(R.string.chat_row_from, displayName(last.from, names), messagePreview(last)))
        else -> RowLine(messagePreview(last))
    }
}
