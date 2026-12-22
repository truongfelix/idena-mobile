package io.github.truongfelix.idenanode

import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import androidx.annotation.StringRes
import java.math.BigDecimal

/*
 * Asking for the phone's own lock (fingerprint, face, PIN, pattern or password) before iDNA leaves the wallet at the
 * user's request and before the key is backed up: which actions ask, and what each answer means. Posts, comments,
 * likes, messages, flips, free votes and the validation never ask. The prompt itself: PhoneLockPrompt.kt.
 */

/** What asks for the phone's lock; [text] says it on the prompt. */
enum class LockedAction(@StringRes private val textId: Int) {
    Send(R.string.wallet_lock_send),
    AddStake(R.string.wallet_lock_stake),
    Tip(R.string.wallet_lock_tip),

    /** Publishing a voting (its stake and rewards), launching it with funds, adding some, or a vote with a payment. */
    FundVoting(R.string.wallet_lock_voting),

    /** The review of an ad (its fee, deposit and stake), and burning coins to show it. */
    PayAd(R.string.wallet_lock_ad),

    /** KillInviteeTx: the invited identity loses its invitation, for good. */
    EndInvitation(R.string.wallet_lock_end_invitation),

    /** Delegation gives the mining rewards, and some rights on the identity, to the pool's owner. */
    Delegate(R.string.wallet_lock_delegate),
    BackUpKey(R.string.wallet_lock_back_up),
    TurnOff(R.string.wallet_lock_turn_off),
    ;

    val text: String get() = t(textId)
}

/** The lock of a wallet transaction of [type]; one not known here asks as a transfer. */
fun walletLock(type: Int): LockedAction = when (type) {
    REPLENISH_STAKE_TX -> LockedAction.AddStake
    KILL_INVITEE_TX -> LockedAction.EndInvitation
    else -> LockedAction.Send
}

/**
 * The lock of a paid action of Social, by the coins it sends: none for one that costs its fees only, for the fixed
 * [SocialPosting.MESSAGE_AMOUNT] of a group message and for the contract's own [memberExtra]. Any other amount is one the
 * user typed, a tip; an amount that cannot be read asks too.
 */
fun socialLock(call: SocialCall, memberExtra: MemberExtra?): LockedAction? {
    val amount = call.amount.toBigDecimalOrNull() ?: return LockedAction.Tip
    val fixed = when {
        call.contract == SOCIAL_CONTRACT && call.method == "sendMessage" -> BigDecimal(SocialPosting.MESSAGE_AMOUNT)
        call.contract == PROFILE_CONTRACT && memberExtra != null -> memberExtra.amount.toBigDecimalOrNull()
        else -> null
    }
    return LockedAction.Tip.takeUnless { amount.signum() == 0 || fixed != null && amount.compareTo(fixed) == 0 }
}

/** The lock of a voting's action, or of a vote, that sends it [amount] iDNA: none without coins. */
fun votingLock(amount: BigDecimal): LockedAction? = LockedAction.FundVoting.takeIf { amount.signum() != 0 }

/** The lock of a mining change: delegating only. */
fun miningLock(change: MiningChange): LockedAction? = LockedAction.Delegate.takeIf { change == MiningChange.Delegate }

/** Whether [action] waits for the phone's lock: the setting is [on] and the phone has a lock ([lockSet]). */
fun asksLock(action: LockedAction?, on: Boolean, lockSet: Boolean): Boolean = action != null && on && lockSet

/** What the phone said of one try. */
sealed interface LockResult {
    data object Passed : LockResult

    /** A finger or a face not recognised: the prompt stays open for another try. */
    data object NotRecognised : LockResult

    /** The prompt closed without the lock opened: BiometricPrompt's error [code] (null: another failure) and its [text]. */
    data class Error(val code: Int?, val text: String?) : LockResult
}

/** What follows a [LockResult]: the action goes, the prompt goes on, or the action is left undone. */
enum class LockOutcome { Go, Wait, Stop }

/** Only [LockResult.Passed] lets the action go: an error, whatever it is, never does. */
fun lockOutcome(result: LockResult): LockOutcome = when (result) {
    LockResult.Passed -> LockOutcome.Go
    LockResult.NotRecognised -> LockOutcome.Wait
    is LockResult.Error -> LockOutcome.Stop
}

/** What the screen says of [error]; null when the user closed the prompt or Android did (another app came in front). */
fun lockErrorText(error: LockResult.Error): String? = when (error.code) {
    BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, BiometricPrompt.BIOMETRIC_ERROR_CANCELED -> null
    else -> error.text?.takeIf { it.isNotBlank() }?.let { t(R.string.wallet_lock_error, it) } ?: t(R.string.wallet_lock_error_plain)
}

/** The ways to ask for the lock, by Android's version. */
enum class LockWay { Authenticators, CredentialAllowed, Keyguard }

/**
 * How a phone of Android [sdk] asks: from 11 (30) on the prompt takes biometrics or the PIN; on 10 it takes the PIN as a
 * way round the biometrics only, so that a phone without any enrolled ([biometrics] false) needs the lock screen's own
 * page.
 */
fun lockWay(sdk: Int, biometrics: Boolean): LockWay = when {
    sdk >= Build.VERSION_CODES.R -> LockWay.Authenticators
    biometrics -> LockWay.CredentialAllowed
    else -> LockWay.Keyguard
}

/**
 * One screen's requests for the lock, one at a time. [asks] is [asksLock] now; [prompt] shows the prompt for an action,
 * gives its results and returns what closes it; [say] shows an error. An action runs at most once, and only for a
 * result of its own prompt while this screen is there ([close]).
 */
class LockGate(
    private val asks: (LockedAction?) -> Boolean,
    private val prompt: (LockedAction, (LockResult) -> Unit) -> () -> Unit,
    private val say: (String) -> Unit,
    private val now: () -> Long,
) {
    private class Request(val askedAt: Long) {
        var cancel: () -> Unit = {}
    }

    private var current: Request? = null
    private var closed = false

    /** Runs [run] once the lock is opened for [action], or at once when it needs none (null: never). */
    fun ask(action: LockedAction?, run: () -> Unit) {
        if (closed) return
        if (action == null || !asks(action)) return run()
        current?.let {
            // A double tap. A tap long after can only come from a screen no prompt covers: it was lost, ask again.
            if (now() - it.askedAt < PROMPT_LOST_MS) return
            drop()
        }
        val request = Request(now())
        current = request
        fun answer(result: LockResult) {
            if (current !== request) return
            val outcome = lockOutcome(result)
            if (outcome == LockOutcome.Wait) return
            current = null
            if (outcome == LockOutcome.Go) run() else (result as? LockResult.Error)?.let(::lockErrorText)?.let(say)
        }
        val cancel = try {
            prompt(action, ::answer)
        } catch (e: Exception) {
            return answer(LockResult.Error(null, e.message))
        }
        request.cancel = cancel
    }

    /** The screen goes: its prompt closes and its action is left undone. */
    fun close() {
        closed = true
        drop()
    }

    private fun drop() {
        val request = current ?: return
        current = null
        request.cancel()
    }

    companion object {
        const val PROMPT_LOST_MS = 3_000L
    }
}
