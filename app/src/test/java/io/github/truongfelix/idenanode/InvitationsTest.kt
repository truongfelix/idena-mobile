package io.github.truongfelix.idenanode

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InvitationsTest {
    private val code = "3f9a" + "0".repeat(56) + "0c21"

    @Test
    fun codesAreTheInvitationKey() {
        assertEquals(code, parseInvitationCode(code))
        assertEquals("pasted with 0x, spaces and upper case", code, parseInvitationCode("  0x" + code.uppercase().chunked(16).joinToString(" ") + "\n"))
        assertNull("too short", parseInvitationCode(code.drop(2)))
        assertNull("not hex", parseInvitationCode(code.dropLast(1) + "g"))
        assertNull("the zero key", parseInvitationCode("0".repeat(64)))
        assertNull(parseInvitationCode(""))
    }

    @Test
    fun theNodesRules() {
        assertTrue(canSendInvite(2, "None"))
        assertFalse("none left", canSendInvite(0, "None"))
        assertFalse("from the flip lottery on", canSendInvite(2, "FlipLottery"))
        assertTrue(canActivateCode("Undefined", "None"))
        assertFalse("already an identity", canActivateCode("Candidate", "None"))
        assertFalse("a killed address cannot be activated", canActivateCode("Killed", "None"))
        assertFalse(canActivateCode("Undefined", "ShortSession"))
        assertTrue(canCancelInvite("Invite", "None"))
        assertTrue(canCancelInvite("Candidate", "None"))
        assertFalse("validated: too late", canCancelInvite("Newbie", "None"))
        assertFalse(canCancelInvite("Invite", "FlipLottery"))
        assertFalse(canCancelInvite(null, "None"))
    }

    @Test
    fun invitationsAreFollowedThroughTheChain() {
        val toCode = SentInvite("Alice", "0xaaaa000000000000000000000000000000000001", code, "0xt1", 230, sentAt = 1)
        val toAddress = SentInvite("Bob", "0xbbbb000000000000000000000000000000000002", null, "0xt2", 230, sentAt = 2)
        val waiting = SentInvite("", "0xcccc000000000000000000000000000000000003", code, "0xt3", 230, sentAt = 3)
        val activated = "0xdddd000000000000000000000000000000000004"
        val desktop = Invitee("0xt9", "0xeeee000000000000000000000000000000000005")
        // Alice's code was activated: the invitee points to the new address; the code's address is Killed.
        val states = mapOf(
            toCode.receiver to "Killed",
            activated to "Candidate",
            toAddress.receiver to "Invite",
            desktop.address to "Newbie",
        )
        val rows = inviteRows(listOf(toCode, toAddress, waiting), listOf(Invitee("0xt1", activated), desktop), states, mined = setOf("0xt1", "0xt2"))
        assertEquals("newest first, then those of another app", listOf("0xt3", "0xt2", "0xt1", null), rows.map { it.sent?.txHash })
        val (third, bob, alice, other) = rows
        assertTrue(third.pending)
        assertEquals("Sent, waiting for a block", inviteStatus(third))
        assertEquals(toAddress.receiver, bob.address)
        assertEquals("Not accepted yet", inviteStatus(bob))
        assertEquals("the activated address, to follow and cancel", activated, alice.address)
        assertEquals("Activated: candidate for the next validation", inviteStatus(alice))
        assertEquals(desktop.address, other.address)
        assertEquals("Validated: Newbie", inviteStatus(other))
        val unused = inviteRows(listOf(toCode), emptyList(), mapOf(toCode.receiver to "Invite"), setOf("0xt1")).single()
        assertEquals("Not activated yet: give the code", inviteStatus(unused))
        val cancelled = inviteRows(listOf(toCode), emptyList(), mapOf(toCode.receiver to "Killed"), setOf("0xt1")).single()
        assertEquals("Cancelled or spoiled", inviteStatus(cancelled))
    }

    @Test
    fun onlyThisEpochsInvitationsAreKept() {
        val now = SentInvite("Alice", "0xaaaa000000000000000000000000000000000001", code, "0xt1", 230, 1)
        val old = now.copy(txHash = "0xt0", epoch = 229)
        val json = sentInvitesJson(listOf(old, now))
        assertEquals(listOf(now), parseSentInvites(json, 230))
        assertEquals(emptyList<SentInvite>(), parseSentInvites("not json", 230))
        val toAddress = now.copy(code = null)
        assertEquals(listOf(toAddress), parseSentInvites(sentInvitesJson(listOf(toAddress)), 230))
    }

    @Test
    fun eachKeyImportedListsItsOwnInvitations() {
        val a = "0xa000000000000000000000000000000000000001"
        val b = "0xb000000000000000000000000000000000000002"
        val fromA = SentInvite("Alice", "0xaaaa000000000000000000000000000000000001", code, "0xt1", 230, 1, inviter = a)
        val fromB = fromA.copy(txHash = "0xt2", inviter = b)
        // Saved by an older version, without its inviter: shown for any key.
        val older = fromA.copy(txHash = "0xt3", inviter = null)
        val kept = parseSentInvites(sentInvitesJson(listOf(fromA, fromB, older)), 230)
        assertEquals(listOf(fromA, fromB, older), kept)
        assertEquals(listOf(fromA, older), kept.filter { it.sentBy(a.uppercase().replace("0X", "0x")) })
        assertEquals(listOf(fromB, older), kept.filter { it.sentBy(b) })
        val savedBefore = """[{"name":"Alice","receiver":"0xaaaa000000000000000000000000000000000001","code":"","txHash":"0xt1","epoch":230,"sentAt":1}]"""
        assertEquals(null, parseSentInvites(savedBefore, 230).single().inviter)
    }

    @Test
    fun inviteesAsTheNodeGivesThem() {
        val array = JSONArray()
            .put(JSONObject().put("TxHash", "0xAB").put("Address", "0xDDDD000000000000000000000000000000000004"))
            .put(JSONObject().put("TxHash", "0xcd").put("Address", "not an address"))
        assertEquals(listOf(Invitee("0xab", "0xdddd000000000000000000000000000000000004")), parseInvitees(array))
        assertEquals(emptyList<Invitee>(), parseInvitees(null))
    }

    @Test
    fun anInvitationWithoutItsCodeSaysSo() {
        val lost = SentInvite("", "0xaaaa000000000000000000000000000000000001", null, "0xt1", 230, 1, codeLost = true)
        assertEquals(listOf(lost), parseSentInvites(sentInvitesJson(listOf(lost)), 230))
        val row = inviteRows(listOf(lost), emptyList(), mapOf(lost.receiver to "Invite"), setOf("0xt1")).single()
        assertEquals("Its code is lost: nobody can use it. You can cancel it.", inviteStatus(row))
        // Found again after it was listed: once in the list, with its code if it is there.
        val listed = lost.copy(code = code, codeLost = false)
        assertEquals(listOf(listed), withInvite(listOf(listed), lost))
        assertEquals(listOf(listed, lost.copy(txHash = "0xt2")), withInvite(listOf(listed), lost.copy(txHash = "0xt2")))
    }

    @Test
    fun anUncertainInvitationSaysItsCodeWouldBeLost() {
        val lost = "If the invitation was sent, its code is lost and nobody can use it: it will then be listed here, where you can cancel it."
        assertEquals("The node did not confirm: it may have been sent. $lost", inviteFailureText(SendUnsure(), withCode = true))
        assertTrue(inviteFailureText(SendHeld(), withCode = true).endsWith("Wait a few minutes. $lost"))
        // One to an address has no code to lose.
        assertEquals(SendUnsure().message, inviteFailureText(SendUnsure(), withCode = false))
        assertEquals("The node refused the invitation: no invites", inviteFailureText(RpcError("no invites"), withCode = true))
        assertEquals(SendNotMade().message, inviteFailureText(SendNotMade(), withCode = true))
    }

    @Test
    fun whoJoinedStaysAContactAfterTheEpoch() {
        val a = "0xaaaa000000000000000000000000000000000001"
        val b = "0xbbbb000000000000000000000000000000000002"
        val joined = SentInvite("", "0x1111000000000000000000000000000000000003", code, "0xt1", 229, 1, account = a)
        val again = joined.copy(txHash = "0xt0", epoch = 228, sentAt = 0)
        val never = SentInvite("Eve", "0x2222000000000000000000000000000000000004", code, "0xt2", 229, 2)
        val now = SentInvite("Bob", b, null, "0xt3", 230, 3)
        val kept = parseSentInvites(sentInvitesJson(listOf(again, joined, never, now)), 230)
        assertEquals("the code of an epoch before is of no use", listOf(again.copy(code = null), joined.copy(code = null), now), kept)
        val rows = inviteRows(kept, emptyList(), mapOf(a to "Newbie", b to "Invite"), setOf("0xt3"), 230)
        assertEquals("each person once", listOf(b, a), rows.map { it.address })
        assertEquals(listOf(false, true), rows.map { it.past })
        assertEquals(identityStateText("Newbie"), inviteStatus(rows[1]))
        assertEquals("No identity now", inviteStatus(rows[1].copy(state = "Undefined")))
    }

    @Test
    fun aNameMovesToSocialOnceThePersonHasAnAccount() {
        val a = "0xaaaa000000000000000000000000000000000001"
        val b = "0xbbbb000000000000000000000000000000000002"
        val receiver = "0x1111000000000000000000000000000000000003"
        val byCode = SentInvite("Alice", receiver, code, "0xt1", 230, 1)
        val byAddress = SentInvite("Bob", b, null, "0xt2", 230, 2)
        val waiting = InviteRow(byCode, receiver, "Invite", pending = false)
        val accepted = InviteRow(byCode, a, "Candidate", pending = false)
        assertEquals(null, waiting.account)
        assertEquals("a code taken back is nobody's account", null, waiting.copy(state = "Killed").account)
        assertEquals(a, accepted.account)
        assertEquals(null, InviteRow(byAddress, b, "Invite", pending = false).account)
        assertEquals(b, InviteRow(byAddress, b, "Candidate", pending = false).account)

        assertEquals(emptyMap<String, Person>() to emptySet<String>(), namesToSocial(listOf(waiting), emptyMap()))
        val (people, moved) = namesToSocial(listOf(accepted, InviteRow(byAddress, b, "Newbie", pending = false)), mapOf(b to Person(b, "Robert", following = true)))
        assertEquals(mapOf(a to Person(a, "Alice"), b to Person(b, "Robert", following = true)), people)
        assertEquals("also the one named in Social: that name stays", setOf("0xt1", "0xt2"), moved)
        assertEquals("Alice", givenName(waiting, emptyMap()))
        assertEquals("Robert", givenName(InviteRow(byAddress, b, "Newbie", pending = false), people))
    }

    @Test
    fun anInviteeOfAnEpochBeforeIsStillThisPhonesContact() {
        val a = "0xaaaa000000000000000000000000000000000001"
        val joined = SentInvite("", "0x1111000000000000000000000000000000000003", null, "0xt1", 229, 1, account = a)
        // The node keeps an invitee until it is Verified.
        val row = inviteRows(listOf(joined), listOf(Invitee("0xt1", a)), mapOf(a to "Newbie"), emptySet(), 230).single()
        assertEquals(joined, row.sent)
        assertTrue(row.past)
    }

    @Test
    fun anAcceptedInvitationThenCancelledKeepsItsAccount() {
        val a = "0xaaaa000000000000000000000000000000000001"
        val taken = SentInvite("", "0x1111000000000000000000000000000000000003", code, "0xt1", 230, 1, account = a)
        val row = inviteRows(listOf(taken), emptyList(), mapOf(a to "Undefined"), setOf("0xt1"), 230).single()
        assertEquals(a to a, row.address to row.account)
        // Invited again: the first row has neither the state nor the Cancel of the second.
        val again = taken.copy(txHash = "0xt2", sentAt = 2)
        val rows = inviteRows(listOf(taken, again), listOf(Invitee("0xt2", a)), mapOf(a to "Candidate"), setOf("0xt1", "0xt2"), 230)
        assertEquals(listOf("0xt2" to "Candidate", "0xt1" to null), rows.map { it.sent?.txHash to it.state })
        assertEquals(listOf(true, false), rows.map { canCancelInvite(it.state, "None") })
        assertEquals("cancelled", t(R.string.wallet_invite_status_cancelled), inviteStatus(rows[1]))
    }
}
