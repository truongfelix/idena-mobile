package io.github.truongfelix.idenanode

/* Finding a message by its words, on the phone: nothing is asked of the node, and nothing leaves the phone. */

/** The letters typed before the messages are searched. */
const val MIN_MESSAGE_SEARCH = 2

/** The messages shown at most (the newest). */
private const val MAX_FOUND = 50

/** How much of a message is shown before the words found in it. */
private const val BEFORE_FOUND = 24

/** A message found: the conversation it is in, and its text from a little before the words. */
data class FoundMessage(val conversation: Conversation, val message: ChatMessage, val line: String)

/**
 * The messages of [conversations] whose text holds [query], capitals and accents ignored, the newest first. A text on
 * IPFS is not searched: it is not on the phone before it is opened.
 */
fun findMessages(conversations: List<Conversation>, query: String): List<FoundMessage> {
    val words = matchForm(query.trim())
    if (words.length < MIN_MESSAGE_SEARCH) return emptyList()
    return conversations
        .flatMap { c -> c.messages.filter { it.kind.isEmpty() && !it.isLike && !it.text.startsWith("ipfs://") && words in matchForm(it.text) }.map { c to it } }
        .sortedWith(compareByDescending<Pair<Conversation, ChatMessage>> { it.second.height }.thenByDescending { it.second.index })
        .take(MAX_FOUND)
        .map { (conversation, message) -> FoundMessage(conversation, message, lineAround(message.text, query.trim())) }
}

/** [text] on one line, from a word a little before [query] when it comes late in it; from its start when not found as typed. */
fun lineAround(text: String, query: String): String {
    val line = text.trim().replace(Regex("\\s+"), " ")
    val at = line.indexOf(query, ignoreCase = true)
    if (at <= BEFORE_FOUND) return line
    val from = line.indexOf(' ', at - BEFORE_FOUND).let { if (it < 0 || it >= at) at else it + 1 }
    return "…" + line.substring(from)
}

/** [conversations] with those [pinned] first, each part in the order it had. */
fun pinnedFirst(conversations: List<Conversation>, pinned: Set<String>): List<Conversation> =
    if (pinned.isEmpty()) conversations else conversations.sortedByDescending { it.key in pinned }
