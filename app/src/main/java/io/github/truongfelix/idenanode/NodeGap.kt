package io.github.truongfelix.idenanode

/*
 * A node that misses one read is busy, not gone: what the screens show through such a short gap, so that a confirmation
 * open on the wallet or the invitations does not leave under the finger.
 */

/** How long after its last answer a silent node still counts as running: about two reads that time out. */
const val NODE_GAP_MS = 30_000L

/** A read the node missed. */
data class MissedRead(
    val syncEnabled: Boolean,
    val startError: String?,
    /** Whether nothing listens on the node's port: it is stopped, not busy. */
    val refused: Boolean,
    /** How long ago the node last answered a read; null when it never did. */
    val answeredAgoMs: Long?,
    /** How long ago the service started the node; null when unknown. */
    val runningForMs: Long?,
)

/** Whether [missed] is a short gap of a running node: not one switched off, stopped, or started again since its last answer. */
fun isShortGap(missed: MissedRead): Boolean =
    missed.syncEnabled && missed.startError == null && !missed.refused &&
        missed.answeredAgoMs != null && missed.answeredAgoMs <= NODE_GAP_MS &&
        (missed.runningForMs == null || missed.runningForMs > missed.answeredAgoMs)

/**
 * The status to show: the one just [read]; else, through a short [gap], the [last] one, if it is of the phone's key now
 * ([keyAddress]). None with sync off, though a node being stopped may still answer. [expected]: the account just
 * imported, whose node starts again: the answers of the node still running with the key before are not shown.
 */
fun shownStatus(
    read: NodeStatus?,
    last: NodeStatus?,
    gap: Boolean,
    syncEnabled: Boolean,
    keyAddress: String?,
    expected: String?,
): NodeStatus? = when {
    !syncEnabled -> null
    read != null -> read.takeIf { expected == null || it.address.equals(expected, ignoreCase = true) }
    gap -> last?.takeIf { keyAddress != null && it.address.equals(keyAddress, ignoreCase = true) }
    else -> null
}
