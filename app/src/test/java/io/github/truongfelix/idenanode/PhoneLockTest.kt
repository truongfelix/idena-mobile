package io.github.truongfelix.idenanode

import android.hardware.biometrics.BiometricPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class PhoneLockTest {
    @Test
    fun theWalletsTransactionsAsk() {
        assertEquals(LockedAction.Send, walletLock(SEND_TX))
        assertEquals(LockedAction.AddStake, walletLock(REPLENISH_STAKE_TX))
        assertEquals(LockedAction.EndInvitation, walletLock(KILL_INVITEE_TX))
        assertEquals("a type not known asks too", LockedAction.Send, walletLock(0x3))
    }

    @Test
    fun aTipAsksWhateverItsAmount() {
        for (amount in listOf("1", "0.00002", "0.000000000000000001", "1000000")) {
            assertEquals(LockedAction.Tip, socialLock(SocialPosting.tip(5, BigDecimal(amount)), null))
        }
    }

    @Test
    fun postsLikesMessagesAndDeletionsDoNotAsk() {
        assertNull(socialLock(SocialPosting.post("{}"), null))
        assertNull(socialLock(SocialPosting.like(5), null))
        assertNull(socialLock(SocialPosting.like(5, like = false), null))
        assertNull(socialLock(SocialPosting.deletePost(5), null))
        assertNull(socialLock(SocialPosting.message17(byteArrayOf(1), isPublic = false), null))
        // A group message carries the website's fixed amount.
        assertNull(socialLock(SocialPosting.message("{}"), null))
        assertNull(socialLock(ProfileCalls.dropName(), null))
    }

    @Test
    fun aMembersExtraAmountDoesNotAskAnyOtherAmountDoes() {
        val extra = MemberExtra("0.5", lapsed = false)
        val call = ProfileCalls.dropName()
        assertNull(socialLock(call.copy(amount = "0.50"), extra))
        assertEquals(LockedAction.Tip, socialLock(call.copy(amount = "5"), extra))
        assertEquals(LockedAction.Tip, socialLock(call.copy(amount = "0.5"), null))
        assertEquals("the extra excuses no tip", LockedAction.Tip, socialLock(SocialPosting.tip(5, BigDecimal("0.5")), extra))
        assertEquals(LockedAction.Tip, socialLock(SocialPosting.message("{}").copy(amount = "3"), null))
        assertEquals(LockedAction.Tip, socialLock(SocialPosting.post("{}").copy(amount = "?"), null))
    }

    @Test
    fun votingsAskWhenTheySendCoins() {
        assertEquals(LockedAction.FundVoting, votingLock(BigDecimal("0.1")))
        assertNull(votingLock(BigDecimal.ZERO))
        assertNull(votingLock(BigDecimal("0.00")))
    }

    @Test
    fun aVoteAsksForItsPaymentOnly() {
        fun plan(payment: String) = VotePlan("0xa", "0xb", 1, "0x", "0x", 5, BigDecimal(payment), BigDecimal("0.1"), BigDecimal("0.2"))
        assertEquals(LockedAction.FundVoting, votingLock(plan("5000").payment))
        assertNull("its fee alone does not ask", votingLock(plan("0").payment))
    }

    @Test
    fun onlyDelegatingAsksAmongTheMiningChanges() {
        assertEquals(LockedAction.Delegate, miningLock(MiningChange.Delegate))
        assertEquals(listOf(null, null, null), (MiningChange.entries - MiningChange.Delegate).map(::miningLock))
    }

    @Test
    fun asksOnlyWithTheSettingAndALockOnThePhone() {
        assertTrue(asksLock(LockedAction.Send, on = true, lockSet = true))
        assertFalse(asksLock(LockedAction.Send, on = false, lockSet = true))
        assertFalse(asksLock(LockedAction.Send, on = true, lockSet = false))
        assertFalse(asksLock(null, on = true, lockSet = true))
        assertTrue("switching the setting off asks", asksLock(LockedAction.TurnOff, on = true, lockSet = true))
    }

    @Test
    fun onlyAPassedLockLetsTheActionGo() {
        assertEquals(LockOutcome.Go, lockOutcome(LockResult.Passed))
        assertEquals(LockOutcome.Wait, lockOutcome(LockResult.NotRecognised))
        for (code in (-1..30) + listOf(Int.MAX_VALUE, null)) assertEquals(LockOutcome.Stop, lockOutcome(LockResult.Error(code, "x")))
    }

    @Test
    fun aCancelledPromptSaysNothingAnErrorIsSaid() {
        assertNull(lockErrorText(LockResult.Error(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "Cancelled")))
        assertNull(lockErrorText(LockResult.Error(BiometricPrompt.BIOMETRIC_ERROR_CANCELED, null)))
        assertEquals("Nothing was done: Too many attempts.", lockErrorText(LockResult.Error(BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT, "Too many attempts.")))
        assertEquals("Nothing was done: the phone's lock could not be checked.", lockErrorText(LockResult.Error(null, " ")))
    }

    @Test
    fun android10WithoutBiometricsUsesTheLockScreensPage() {
        assertEquals(LockWay.Keyguard, lockWay(29, biometrics = false))
        assertEquals(LockWay.CredentialAllowed, lockWay(29, biometrics = true))
        assertEquals(LockWay.Authenticators, lockWay(30, biometrics = false))
        assertEquals(LockWay.Authenticators, lockWay(35, biometrics = true))
    }

    /** A gate whose prompts are answered by the test. */
    private class Phone(var asks: Boolean = true) {
        val answers = ArrayList<(LockResult) -> Unit>()
        var cancelled = 0
        var time = 0L
        val said = ArrayList<String>()
        var done = 0
        var failure: Exception? = null
        val gate = LockGate(
            asks = { asks },
            prompt = { _, answer ->
                failure?.let { throw it }
                answers += answer
                { cancelled++ }
            },
            say = { said += it },
            now = { time },
        )

        fun ask() = gate.ask(LockedAction.Send) { done++ }
    }

    @Test
    fun theActionWaitsForTheLockAndGoesOnce() {
        val phone = Phone()
        phone.ask()
        assertEquals(0, phone.done)
        phone.answers[0](LockResult.NotRecognised)
        assertEquals(0, phone.done)
        phone.answers[0](LockResult.Passed)
        phone.answers[0](LockResult.Passed)
        assertEquals(1, phone.done)
    }

    @Test
    fun withoutALockTheActionGoesAtOnce() {
        val phone = Phone(asks = false)
        phone.ask()
        assertEquals(1, phone.done)
        phone.asks = true
        phone.gate.ask(null) { phone.done++ }
        assertEquals(2, phone.done)
        assertEquals(0, phone.answers.size)
    }

    @Test
    fun anErrorLeavesTheActionUndoneAndAllowsAnotherTry() {
        val phone = Phone()
        phone.ask()
        phone.answers[0](LockResult.Error(BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT, "Locked"))
        phone.answers[0](LockResult.Passed)
        assertEquals(0, phone.done)
        assertEquals(listOf("Nothing was done: Locked"), phone.said)
        phone.ask()
        phone.answers[1](LockResult.Passed)
        assertEquals(1, phone.done)
    }

    @Test
    fun aPromptThatCannotOpenLeavesTheActionUndone() {
        val phone = Phone()
        phone.failure = SecurityException("no")
        phone.ask()
        assertEquals(0, phone.done)
        assertEquals(listOf("Nothing was done: no"), phone.said)
        phone.failure = null
        phone.ask()
        assertEquals("the next tap asks again", 1, phone.answers.size)
    }

    @Test
    fun aDoubleTapAsksOnceALostPromptIsAskedAgain() {
        val phone = Phone()
        phone.ask()
        phone.time = 200
        phone.ask()
        assertEquals(1, phone.answers.size)
        phone.time = LockGate.PROMPT_LOST_MS
        phone.ask()
        assertEquals(2, phone.answers.size)
        assertEquals(1, phone.cancelled)
        phone.answers[0](LockResult.Passed)
        assertEquals("the lost prompt's answer counts no more", 0, phone.done)
        phone.answers[1](LockResult.Passed)
        assertEquals(1, phone.done)
    }

    @Test
    fun aScreenThatGoesLeavesItsActionUndone() {
        val phone = Phone()
        phone.ask()
        phone.gate.close()
        assertEquals(1, phone.cancelled)
        phone.answers[0](LockResult.Passed)
        phone.asks = false
        phone.ask()
        assertEquals(0, phone.done)
        assertEquals(emptyList<String>(), phone.said)
    }

    @Test
    fun twoHoldersDoNotClearEachOthersMark() {
        val marks = ArrayList<Pair<String, Boolean>>()
        val holders = Holders<String> { thing, on -> marks += thing to on }
        holders.hold("activity")
        holders.hold("activity")
        holders.hold("dialog")
        holders.release("activity")
        assertEquals(listOf("activity" to true, "dialog" to true), marks)
        holders.release("dialog")
        holders.release("activity")
        holders.release("activity")
        assertEquals(listOf("activity" to true, "dialog" to true, "dialog" to false, "activity" to false), marks)
        holders.hold("activity")
        assertEquals("activity" to true, marks.last())
    }
}
