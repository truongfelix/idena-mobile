package io.github.truongfelix.idenanode

import org.json.JSONArray
import org.json.JSONObject

/*
 * Invitations, with the node's rules (blockchain/validation/validation.go, blockchain.go):
 * - sending (dna_sendInvite, InviteTx, no fee): a Verified or Human identity with invites left, before the
 *   flip lottery, to an address without an identity. Without an address the node makes a new key and
 *   returns it: its private key is the invitation code, which the node does not keep.
 * - activating a code (dna_activateInvite with the key, ActivationTx, no fee): the code's address is
 *   Invite; the node's address, without an identity, becomes a Candidate and the code's address Killed.
 * - cancelling (KillInviteeTx, a fee): the inviter takes back an invitee still Invite or Candidate, before
 *   the flip lottery. The invite is used up either way.
 * - spoiling a public code (dna_activateInviteToRandAddr, no fee): the code is activated to a new random
 *   address, so that nobody else can use it.
 * The inviter's invitees (dna_identity) list an invitee only once activated, with the invite transaction
 * and the activated address; before that the invitation is followed through its receiver's state.
 */

/**
 * An invitation this phone sent in [epoch]: to [receiver], a new address whose private key is [code], or
 * an address given by the user ([code] null). [name] is a private label, never published. [inviter] is the
 * identity that sent it (lowercase), null for one saved by an older app version. [codeLost]: it had a code, lost with the
 * node's answer. [account]: the account of who took it, once known: the person then stays a contact after the epoch.
 */
data class SentInvite(
    val name: String,
    val receiver: String,
    val code: String?,
    val txHash: String,
    val epoch: Int,
    val sentAt: Long,
    val inviter: String? = null,
    val codeLost: Boolean = false,
    val account: String? = null,
) {
    /** Whether [address] sent it; one saved without its inviter counts for any address. */
    fun sentBy(address: String): Boolean = inviter == null || inviter == address.lowercase()

    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("receiver", receiver).put("code", code ?: "").put("txHash", txHash)
        .put("epoch", epoch).put("sentAt", sentAt).put("inviter", inviter ?: "").put("codeLost", codeLost)
        .put("account", account ?: "")

    companion object {
        fun fromJson(json: JSONObject): SentInvite? = runCatching {
            SentInvite(
                cleanName(json.optString("name")),
                json.getString("receiver").lowercase(),
                json.optString("code").takeIf { it.isNotEmpty() },
                json.getString("txHash").lowercase(),
                json.getInt("epoch"),
                json.getLong("sentAt"),
                json.optString("inviter").lowercase().takeIf { it.isNotEmpty() },
                json.optBoolean("codeLost"),
                json.optString("account").lowercase().takeIf { it.isNotEmpty() },
            )
        }.getOrNull()
    }
}

/** Every invitation of [json] (files/invites.json). */
fun parseAllInvites(json: String): List<SentInvite> = runCatching {
    val array = JSONArray(json)
    (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(SentInvite::fromJson) }
}.getOrDefault(emptyList())

/**
 * The invitations of [json] (files/invites.json) sent in [epoch], and of the older ones those someone took, without
 * their codes: the others are over, their codes useless.
 */
fun parseSentInvites(json: String, epoch: Int): List<SentInvite> = parseAllInvites(json).mapNotNull {
    when {
        it.epoch == epoch -> it
        it.epoch < epoch && it.account != null -> it.copy(code = null)
        else -> null
    }
}

fun sentInvitesJson(invites: List<SentInvite>): String = JSONArray().apply { invites.forEach { put(it.toJson()) } }.toString()

/** [invites] with [invite], unless its transaction is there already. */
fun withInvite(invites: List<SentInvite>, invite: SentInvite): List<SentInvite> =
    if (invites.any { it.txHash == invite.txHash }) invites else invites + invite

/** What is said of an invitation that failed with [error]; [withCode]: one to a new key, whose code only the node's answer gives. */
fun inviteFailureText(error: Throwable, withCode: Boolean): String {
    val text = sendFailureText(error) { t(R.string.wallet_invite_refused, it) }
    return when {
        !withCode -> text
        error is SendUnsure -> t(R.string.wallet_send_unsure) + " " + t(R.string.wallet_invite_unsure_code)
        error is SendHeld -> text + " " + t(R.string.wallet_invite_unsure_code)
        else -> text
    }
}

/** An invitee of the identity (dna_identity invitees): the invite transaction and the activated address. */
data class Invitee(val txHash: String, val address: String)

/**
 * An invitation code as the node takes it (the invitation's private key, 64 hex digits), from what the
 * user pasted (spaces and a "0x" allowed); null when it is not one.
 */
fun parseInvitationCode(text: String): String? {
    val hex = text.filter { !it.isWhitespace() }.removePrefix("0x").lowercase()
    if (hex.length != 64 || !hex.all { it in '0'..'9' || it in 'a'..'f' } || hex.all { it == '0' }) return null
    return hex
}

/** Whether the node would send an invitation now: invites left, outside the validation. */
fun canSendInvite(invites: Int, period: String): Boolean = invites > 0 && period == "None"

/** Whether the node would activate a code for an identity in [state] now: no identity yet, outside the validation. */
fun canActivateCode(state: String, period: String): Boolean = state == "Undefined" && period == "None"

/**
 * Whether the Identity page shows the Invitations: for identities that receive invitations (Verified,
 * Human, and those that may become so), or with invites or invitees.
 */
fun showInvitations(status: NodeStatus): Boolean =
    status.invites > 0 || status.invitees.isNotEmpty() || status.identityState in validatedStates + setOf("Suspended", "Zombie")

/** Whether the inviter may cancel an invitee in [state] now. */
fun canCancelInvite(state: String?, period: String): Boolean = state in setOf("Invite", "Candidate") && period == "None"

/**
 * An invitation as the list shows it: [address] the one to follow and cancel (the receiver until it is
 * activated, then the activated address), [state] its identity state, [pending] while its transaction
 * is not in a block. [sent] is null for an invitation sent from another app. [past]: of an epoch before.
 */
data class InviteRow(val sent: SentInvite?, val address: String, val state: String?, val pending: Boolean, val past: Boolean = false) {
    /**
     * The person's account, once the invitation is accepted; null before: the address is then the invitation's own,
     * which nobody keeps, or one that may be wrong.
     */
    val account: String?
        get() = when {
            sent == null -> address
            sent.account != null -> sent.account
            address != sent.receiver -> address
            sent.code == null && !sent.codeLost && !pending && state !in setOf(null, "Undefined", "Invite", "Killed") -> address
            else -> null
        }
}

/** The private name of a contact: the one given in Social ([people]), else the invitation's; "" without any. */
fun givenName(row: InviteRow, people: Map<String, Person>): String =
    people[row.address]?.name.orEmpty().ifEmpty { row.sent?.name.orEmpty() }

/**
 * The names of the invitations moved to Social's list, the one place an account's private name is kept: [people] with
 * them, and the transactions of the invitations whose name is there now. A name already given in Social stays.
 */
fun namesToSocial(rows: List<InviteRow>, people: Map<String, Person>): Pair<Map<String, Person>, Set<String>> {
    var next = people
    val moved = LinkedHashSet<String>()
    for (row in rows) {
        val sent = row.sent?.takeIf { it.name.isNotEmpty() } ?: continue
        val account = row.account ?: continue
        val current = next[account] ?: Person(account)
        if (current.name.isEmpty()) next = next.with(current.copy(name = sent.name))
        moved += sent.txHash
    }
    return next to moved
}

/**
 * The invitations list: the ones this phone sent this epoch, newest first, then the invitees sent from
 * another app, then the people invited in the epochs before [epoch]. [states] gives the identity state per address (lowercase), [mined] the transactions in a
 * block.
 */
fun inviteRows(sent: List<SentInvite>, invitees: List<Invitee>, states: Map<String, String>, mined: Set<String>, epoch: Int? = null): List<InviteRow> {
    val (before, now) = sent.partition { epoch != null && it.epoch < epoch }
    val byTx = invitees.associateBy { it.txHash.lowercase() }
    val own = now.sortedByDescending { it.sentAt }.map { invite ->
        val activated = byTx[invite.txHash]?.address?.lowercase()
        // Cancelled once accepted, it is no invitee any more: still the account's, not the code's own address.
        val address = activated ?: invite.account ?: invite.receiver
        // Its account may hold a newer invitation, whose state and Cancel are not this one's.
        val cancelled = activated == null && invite.account != null
        InviteRow(invite, address, if (cancelled) null else states[address], pending = activated == null && !cancelled && invite.txHash !in mined)
    }
    // The node keeps an invitee until it is Verified: also one this phone invited in an epoch before.
    val ownTx = (now + before.filter { it.account != null }).map { it.txHash }.toSet()
    val others = invitees.filter { it.txHash.lowercase() !in ownTx }.map {
        val address = it.address.lowercase()
        InviteRow(null, address, states[address], pending = false)
    }
    val shown = (own + others).mapTo(HashSet()) { it.address }
    val past = before.sortedByDescending { it.sentAt }.mapNotNull { invite ->
        invite.account?.takeIf(shown::add)?.let { InviteRow(invite, it, states[it], pending = false, past = true) }
    }
    return own + others + past
}

/** What became of an invitation, in words. */
fun inviteStatus(row: InviteRow): String = when {
    row.past -> when (row.state) {
        null -> ""
        "Undefined", "Killed" -> t(R.string.contact_no_identity)
        else -> identityStateText(row.state)
    }
    row.pending -> t(R.string.wallet_invite_status_pending)
    row.state == "Invite" && row.sent?.codeLost == true -> t(R.string.wallet_invite_status_code_lost)
    row.state == "Invite" ->
        t(if (row.sent?.code != null) R.string.wallet_invite_status_give_code else R.string.wallet_invite_status_not_accepted)
    row.state == "Candidate" -> t(R.string.wallet_invite_status_candidate)
    row.state in validatedStates -> t(R.string.wallet_invite_status_validated, identityStateText(row.state.orEmpty()))
    row.state == null || row.state == "Undefined" || row.state == "Killed" -> t(R.string.wallet_invite_status_cancelled)
    else -> identityStateText(row.state)
}
