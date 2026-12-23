package io.github.truongfelix.idenanode

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import java.math.BigDecimal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Show my ad…" (the audience and the burn, [burnOnly] false) and "Burn more…" (the burn for the profile's audience). */
@Composable
fun ShowAdDialog(ad: MyAd, me: String, balance: BigDecimal?, onClose: () -> Unit, onSending: () -> Unit, onDone: (String?) -> Unit) =
    ShowDialog(ad, me, balance, burnOnly = false, onClose, onSending, onDone)

@Composable
fun BurnMoreDialog(ad: MyAd, me: String, balance: BigDecimal?, onClose: () -> Unit, onSending: () -> Unit, onDone: (String?) -> Unit) =
    ShowDialog(ad, me, balance, burnOnly = true, onClose, onSending, onDone)

/** [balance] is shown for reference; [onSending]: the burn is on its way, this dialog must not open again by itself. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShowDialog(ad: MyAd, me: String, balance: BigDecimal?, burnOnly: Boolean, onClose: () -> Unit, onSending: () -> Unit, onDone: (String?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lock = rememberPhoneLock()
    val shownTo = remember(ad) { ad.entry?.let(::entryTarget) ?: AdTarget() }
    var language by rememberSaveable { mutableStateOf(shownTo.language) }
    var os by rememberSaveable { mutableStateOf(shownTo.os) }
    var ageText by rememberSaveable { mutableStateOf(shownTo.age.takeIf { it > 0 }?.toString().orEmpty()) }
    var stakeText by rememberSaveable { mutableStateOf(shownTo.stake.takeIf { it > 0 }?.toString().orEmpty()) }
    val target = AdTarget(language, ageText.toIntOrNull() ?: 0, os, stakeText.toIntOrNull() ?: 0)
    var amountText by rememberSaveable { mutableStateOf("") }
    // The burns of the last day, read once: another audience only counts them again.
    var burns by remember { mutableStateOf<Result<List<AdBurn>>?>(null) }
    var reads by remember { mutableIntStateOf(0) }
    var plan by remember { mutableStateOf<ShowPlan?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(reads) {
        burns = null
        burns = withContext(Dispatchers.IO) { runCatching { myAdsNode(context).approvedBurns(ad.cid) } }
    }
    val ready = plan
    AppDialog(
        onDismissRequest = { if (busy == null) onClose() },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(if (burnOnly) t(R.string.ads_burn_more) else t(R.string.ads_show_my_ad)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (ready != null) {
                    Text(showConfirmText(ad.title, target, ready.amount, ready.profile != null, ready.fees))
                } else {
                    if (burnOnly) {
                        Text(t(R.string.ads_shown_to, ad.title, audiencePhrase(target)))
                    } else {
                        Text(t(R.string.ads_who_sees_it), style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Choice(t(R.string.ads_language), language, listOf("" to t(R.string.ads_any_language)) + AD_LANGUAGES.map { it to languageName(it) }) { language = it }
                            Choice(t(R.string.ads_os), os, listOf("" to t(R.string.ads_any_os)) + AD_OSES) { os = it }
                        }
                        NumberField(t(R.string.ads_min_age), ageText) { ageText = it }
                        NumberField(t(R.string.ads_min_stake), stakeText) { stakeText = it }
                        QuietText(t(R.string.ads_audience_help), style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedTextField(
                        value = amountText,
                        onValueChange = { amountText = it.trim(); error = null },
                        label = { Text(t(R.string.ads_burn_field)) },
                        supportingText = balance?.let { ({ Text(t(R.string.ads_balance, idna(it.toPlainString()))) }) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val read = burns
                    when {
                        read == null -> BusyLine(t(R.string.ads_reading_other_ads))
                        read.isFailure -> ErrorNote(t(R.string.ads_other_ads_not_read, read.exceptionOrNull()?.message.toString())) { reads++ }
                        else -> {
                            val help = remember(read, target) { BurnHelp(read.getOrThrow(), me, ad.cid, target) }
                            BurnHelpLines(help, parseIdna(amountText)) { amountText = it.toPlainString(); error = null }
                        }
                    }
                    QuietText(t(R.string.ads_burn_help, MAX_ADS), style = MaterialTheme.typography.bodySmall)
                }
                busy?.let { BusyLine(it) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            when {
                busy != null -> {}
                ready == null -> TextButton(onClick = {
                    val amount = parseIdna(amountText)
                    val numbers = (ageText.isEmpty() || ageText.toIntOrNull() != null) && (stakeText.isEmpty() || stakeText.toIntOrNull() != null)
                    if (amount == null || !numbers) {
                        error = if (amount == null) t(R.string.ads_write_burn) else t(R.string.ads_whole_numbers)
                        return@TextButton
                    }
                    busy = t(R.string.ads_checking_with_node)
                    scope.launch {
                        val checked = withContext(Dispatchers.IO) { runCatching { planShow(context, me, ad, burnOnly, target, amount) } }
                        busy = null
                        checked.onSuccess { plan = it }.onFailure { error = t(R.string.ads_cannot_be_sent, it.message.toString()) }
                    }
                }) { Text(if (burnOnly) t(R.string.ads_check) else t(R.string.ads_show_it_ellipsis)) }
                else -> TextButton(onClick = {
                    lock.ask(LockedAction.PayAd) {
                        if (busy != null) return@ask
                        onSending()
                        busy = if (ready.profile != null) t(R.string.ads_burning_with_profile) else t(R.string.ads_burning)
                        scope.launch {
                            val sent = withContext(Dispatchers.IO) {
                                runCatching {
                                    waitForBlock(NodeTxLookup(context), myAdsNode(context).sendShow(me, ready))
                                }
                            }
                            busy = null
                            onDone(
                                sent.fold(
                                    onSuccess = { block ->
                                        when {
                                            block == null -> t(R.string.ads_not_burnt, NOT_SENT)
                                            else -> t(R.string.ads_shown_for_day, ad.title, idna(ready.amount.toPlainString()))
                                        }
                                    },
                                    onFailure = { e -> sendFailureText(e) { t(R.string.ads_not_sent, it) } },
                                ),
                            )
                        }
                    }
                }) { Text(if (burnOnly) t(R.string.ads_burn) else t(R.string.ads_show_it)) }
            }
        },
        dismissButton = { if (busy == null) TextButton(onClick = onClose) { Text(t(R.string.common_cancel)) } },
    )
}

/**
 * What a burn gets against the other ads ([help]): how many compete, amounts that rank the ad (a tap writes one in the
 * field, none is chosen beforehand), and the place [amount] would give.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BurnHelpLines(help: BurnHelp, amount: BigDecimal?, onPick: (BigDecimal) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(competitionText(help.competition), style = MaterialTheme.typography.bodyMedium)
        if (help.already.signum() > 0) QuietText(t(R.string.ads_already_burnt, idna(help.already.toPlainString())), style = MaterialTheme.typography.bodySmall)
        val first = help.toRank(1)
        val shown = help.toRank(MAX_ADS)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            first?.let { Pill(t(R.string.ads_burn_for_first, exactIdna(it)), enabled = true) { onPick(it) } }
            shown?.takeIf { it != first }?.let { Pill(t(R.string.ads_burn_for_shown, MAX_ADS, exactIdna(it)), enabled = true) { onPick(it) } }
        }
        if (help.competition.ads in 1 until MAX_ADS) QuietText(t(R.string.ads_any_burn_shows, MAX_ADS), style = MaterialTheme.typography.bodySmall)
        if (amount != null && help.competition.ads > 0) {
            Text(t(R.string.ads_rank_with, exactIdna(amount), help.rankWith(amount), help.competition.ads + 1), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** The plan of a burn for the profile's entry ([burnOnly]), else of showing the ad to [target]. */
private fun planShow(context: Context, me: String, ad: MyAd, burnOnly: Boolean, target: AdTarget, amount: BigDecimal): ShowPlan {
    val node = myAdsNode(context)
    val entry = ad.entry
    return if (burnOnly && entry != null) node.planBurn(me, entry, amount) else node.planShow(me, ad.cid, ad.contract, target, amount)
}

/** A choice among [options] (code to name), as an outlined button opening a menu. */
@Composable
private fun Choice(label: String, value: String, options: List<Pair<String, String>>, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Box {
            MenuButton(options.firstOrNull { it.first == value }?.second ?: value) { open = true }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { (code, name) -> DropdownMenuItem(text = { Text(name) }, onClick = { open = false; onPick(code) }) }
            }
        }
    }
}

@Composable
private fun NumberField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.filter(Char::isDigit).take(9)) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}
