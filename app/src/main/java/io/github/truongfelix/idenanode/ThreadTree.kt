package io.github.truongfelix.idenanode

/*
 * The comments under a reply as a tree, as Reddit nests them: idena.social keeps them in one channel per
 * reply ("discuss:<reply id>"), each one naming what it answers (replyTo: the reply or another comment).
 */

/** A comment with the comments that answer it. Not a data class: comparing two long chains would recurse. */
class CommentNode(val comment: SocialPost, val children: List<CommentNode>) {
    /** Every comment under this one, at any depth (counted as the tree is built: no walk down a long chain). */
    val descendants: Int = children.sumOf { 1 + it.descendants }
}

/**
 * The comments of reply [replyId] as a tree, in their order: a comment answering the reply or a comment
 * not among them (unknown, or not read yet) is at the top; the others under the comment they answer.
 */
fun commentTree(replyId: Long, comments: List<SocialPost>): List<CommentNode> {
    val ids = comments.map { it.id }.toSet()
    fun parentOf(comment: SocialPost): Long? =
        comment.call.replyTo.toLongOrNull()?.takeIf { it != replyId && it != comment.id && it in ids }
    val byParent = comments.groupBy(::parentOf)
    // A comment is placed once: no loop even if two comments named each other. No recursion: a chain can be long.
    val placed = LinkedHashMap<Long, SocialPost>()
    val waiting = ArrayDeque(byParent[null].orEmpty())
    while (waiting.isNotEmpty()) {
        val comment = waiting.removeFirst()
        if (placed.putIfAbsent(comment.id, comment) == null) waiting += byParent[comment.id].orEmpty()
    }
    // From the last placed: a comment's answers are built before it.
    val nodes = HashMap<Long, CommentNode>()
    for (comment in placed.values.reversed()) nodes[comment.id] = CommentNode(comment, byParent[comment.id].orEmpty().mapNotNull { nodes[it.id] })
    val roots = byParent[null].orEmpty().mapNotNull { nodes[it.id] }
    // Comments in a loop (none reachable from the top) still show, at the top.
    return roots + comments.filter { it.id !in placed }.map { CommentNode(it, emptyList()) }
}

/** Whether [id] is this comment or one under it, at any depth. */
fun CommentNode.contains(id: Long): Boolean {
    val waiting = ArrayDeque(listOf(this))
    while (waiting.isNotEmpty()) {
        val node = waiting.removeLast()
        if (node.comment.id == id) return true
        waiting += node.children
    }
    return false
}

/**
 * One line of a thread: a reply ([depth] 0) or a comment of reply [replyId], answering [answered] (an address; null for a
 * reply). [rails]: what the rails on its left fold, from the outermost, its own last while it is indented ([indented]).
 * [folded] shows it as one line, for the [hidden] answers under it too.
 */
data class ThreadRow(
    val item: SocialPost,
    val depth: Int,
    val replyId: Long,
    val answered: String?,
    val rails: List<Long>,
    val indented: Boolean,
    val folded: Boolean,
    val hidden: Int,
)

/** The replies of [post], each over the tree of its comments. */
fun replyTrees(post: SocialPost): List<CommentNode> = post.replies.map { CommentNode(it, commentTree(it.id, it.replies)) }

/** The lines of a thread from top to bottom, without what is under a [folded] one; the first [indent] levels are indented. */
fun threadRows(replies: List<CommentNode>, indent: Int, folded: (SocialPost) -> Boolean): List<ThreadRow> {
    class Waiting(val node: CommentNode, val parent: ThreadRow?)
    val rows = ArrayList<ThreadRow>()
    val waiting = ArrayDeque(replies.map { Waiting(it, null) })
    while (waiting.isNotEmpty()) {
        val next = waiting.removeFirst()
        val item = next.node.comment
        val above = next.parent
        val depth = if (above == null) 0 else above.depth + 1
        val rails = above?.rails.orEmpty()
        val row = ThreadRow(
            item, depth, above?.replyId ?: item.id, above?.item?.call?.author,
            rails = if (depth < indent) rails + item.id else rails, indented = depth < indent, folded = folded(item), hidden = next.node.descendants,
        )
        rows += row
        if (!row.folded) next.node.children.asReversed().forEach { waiting.addFirst(Waiting(it, row)) }
    }
    return rows
}

/** The place in [rows] of comment or reply [id], or of what is folded over it; null when it is not in [post]'s thread. */
fun rowOf(rows: List<ThreadRow>, post: SocialPost, id: Long): Int? {
    val reply = post.replies.firstOrNull { reply -> reply.id == id || reply.replies.any { it.id == id } } ?: return null
    val answers = reply.replies.associate { it.id to it.call.replyTo.toLongOrNull() }
    val places = rows.withIndex().associate { (i, row) -> row.item.id to i }
    val seen = HashSet<Long>()
    var at: Long? = id
    while (at != null && seen.add(at)) {
        places[at]?.let { return it }
        at = answers[at]
    }
    return places[reply.id]
}
