package io.github.truongfelix.idenanode

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import java.math.BigDecimal

/** What names an ad on this phone: its draft, else its content. */
val MyAd.key: String get() = draft?.id ?: cid

/** Whether something is being sent for the ad: its review, or one of [AdSends]. */
fun MyAd.sending(): Boolean = Publications.of(key)?.let { it.outcome == null } == true

/**
 * The sends of the ads' dialogs (a burn, the start of a review, a removal). As a review's ([Publications], which runs
 * them), they go on whatever is shown: the dialog closes, the ad's card follows its send, and My ads tells its result
 * once, also when the list was read again or the screen made anew meanwhile.
 */
object AdSends {
    /** One runs: no other may start, as a profile planned before its end would undo it. */
    var running by mutableStateOf(false)
        private set

    /** Runs [send] for [ad], with [status] on its card; its text is what My ads says of it. False when something is being sent: [send] is then not run. */
    fun start(ad: MyAd, status: String, send: suspend () -> String): Boolean {
        if (running || ad.sending()) return false
        running = true
        Publications.start(ad.key, status) {
            try {
                PublishOutcome(null, send())
            } finally {
                running = false
            }
        }
        return true
    }
}

/** [said] with [more] under it, one line each; null when there is nothing to say. */
fun withLines(said: String?, more: List<String?>): String? = (listOf(said) + more).filterNotNull().joinToString("\n").ifEmpty { null }

/** What [MyAdsNode.sendShow] sent: the profile's change, when there was one to make, then the [burn] or why it did not go. */
class ShowSent(val change: String?, val burn: Result<String>)

/**
 * Follows [sent] to its end and says what became of it. When the burn did not come through, the profile's change is
 * waited for too: another profile planned before its block would undo it. [inBlock]: [waitForBlock] for a transaction.
 */
suspend fun showResult(title: String, amount: BigDecimal, sent: ShowSent, inBlock: suspend (String) -> InBlock?): String {
    if (sent.burn.getOrNull()?.let { inBlock(it) } != null) return t(R.string.ads_shown_for_day, title, idna(amount.toPlainString()))
    val changed = sent.change?.let { inBlock(it) } != null
    val error = sent.burn.exceptionOrNull()
    val why = if (error == null) t(R.string.ads_not_burnt, NOT_SENT) else sendFailureText(error) { t(R.string.ads_not_sent, it) }
    return when {
        !changed -> why
        (error as? SendFailure)?.maySend == true -> t(R.string.ads_audience_set_burn_unsure, title, why)
        else -> t(R.string.ads_audience_set_not_burnt, title, why)
    }
}

/**
 * What is written in the one dialog that is open on My ads, by field; a field not written is missing. Kept by the page
 * beside which dialog it is, and emptied with it: a dialog never opens with what was written for another ad, nor with an
 * amount that was sent.
 */
class AdDialogForm(written: Map<String, String> = emptyMap()) {
    private val fields = mutableStateMapOf<String, String>().apply { putAll(written) }

    operator fun get(field: String): String? = fields[field]

    operator fun set(field: String, text: String) {
        fields[field] = text
    }

    fun clear() = fields.clear()

    companion object {
        val Saver = Saver<AdDialogForm, HashMap<String, String>>(save = { HashMap(it.fields) }, restore = { AdDialogForm(it) })
    }
}
