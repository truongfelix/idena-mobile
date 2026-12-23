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
fun ShowAdDialog(ad: MyAd, me: String, balance: BigDecimal?, form: AdDialogForm, onClose: () -> Unit) =
    ShowDialog(ad, me, balance, burnOnly = false, form, onClose)

@Composable
fun BurnMoreDialog(ad: MyAd, me: String, balance: BigDecimal?, form: AdDialogForm, onClose: () -> Unit) =
    ShowDialog(ad, me, balance, burnOnly = true, form, onClose)

/** [balance] is shown for reference; what is written goes in [form]. The burn is sent by [AdSends], once this is closed. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShowDialog(ad: MyAd, me: String, balance: BigDecimal?, burnOnly: Boolean, form: AdDialogForm, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lock = rememberPhoneLock()
    val shownTo = remember(ad) { ad.entry?.let(::entryTarget) ?: AdTarget() }
    val language = form["language"] ?: shownTo.language
    val os = form["os"] ?: shownTo.os
    val ageText = form["age"] ?: shownTo.age.takeIf { it > 0 }?.toString().orEmpty()
    val stakeText = form["stake"] ?: shownTo.stake.takeIf { it > 0 }?.toString().orEmpty()
    // "Burn more" keeps the profile's audience, whatever was written.
    val target = if (burnOnly) shownTo else AdTarget(language, ageText.toIntOrNull() ?: 0, os, stakeText.toIntOrNull() ?: 0)
    val amountText = form["amount"].orEmpty()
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
    // Nothing is written while a plan is made of it.
    val writable = busy == null
    AppDialog(
        onDismissRequest = { if (busy == null) onClose() },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(if (burnOnly) t(R.string.ads_burn_more) else t(R.string.ads_show_my_ad)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (ready != null) {
                    Text(showConfirmText(ad.title, ready.target, ready.amount, ready.profile != null, ready.fees))
                } else {
                    if (burnOnly) {
                        Text(t(R.string.ads_shown_to, ad.title, audiencePhrase(target)))
                    } else {
                        Text(t(R.string.ads_who_sees_it), style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Choice(t(R.string.ads_language), language, listOf("" to t(R.string.ads_any_language)) + AD_LANGUAGES.map { it to languageName(it) }, writable) { form["language"] = it }
                            Choice(t(R.string.ads_os), os, listOf("" to t(R.string.ads_any_os)) + AD_OSES, writable) { form["os"] = it }
                        }
                        NumberField(t(R.string.ads_min_age), ageText, writable) { form["age"] = it }
                        NumberField(t(R.string.ads_min_stake), stakeText, writable) { form["stake"] = it }
                        QuietText(t(R.string.ads_audience_help), style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedTextField(
                        value = amountText,
                        onValueChange = { form["amount"] = it.trim(); error = null },
                        enabled = writable,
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
                            BurnHelpLines(help, parseIdna(amountText), writable) { form["amount"] = it.toPlainString(); error = null }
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
                        val app = context.applicationContext
                        AdSends.start(ad, if (ready.profile != null) t(R.string.ads_burning_with_profile) else t(R.string.ads_burning)) {
                            withContext(Dispatchers.IO) { runCatching { showResult(ad.title, ready.amount, myAdsNode(app).sendShow(me, ready)) { waitForBlock(NodeTxLookup(app), it) } } }.fold(
                                onSuccess = { it },
                                onFailure = { e -> sendFailureText(e) { t(R.string.ads_not_sent, it) } },
                            )
                        }
                        onClose()
                    }
                }) { Text(if (burnOnly) t(R.string.ads_burn) else t(R.string.ads_show_it)) }
            }
        },
        dismissButton = { if (busy == null) TextButton(onClick = onClose) { Text(t(R.string.common_cancel)) } },
    )
}

/**
 * What a burn gets against the other ads ([help]): how many compete, amounts that rank the ad (a tap writes one in the
 * field unless not [enabled], none is chosen beforehand), and the place [amount] would give.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BurnHelpLines(help: BurnHelp, amount: BigDecimal?, enabled: Boolean = true, onPick: (BigDecimal) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(competitionText(help.competition), style = MaterialTheme.typography.bodyMedium)
        if (help.already.signum() > 0) QuietText(t(R.string.ads_already_burnt, idna(help.already.toPlainString())), style = MaterialTheme.typography.bodySmall)
        val first = help.toRank(1)
        val shown = help.toRank(MAX_ADS)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            first?.let { Pill(t(R.string.ads_burn_for_first, exactIdna(it)), enabled) { onPick(it) } }
            shown?.takeIf { it != first }?.let { Pill(t(R.string.ads_burn_for_shown, MAX_ADS, exactIdna(it)), enabled) { onPick(it) } }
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
private fun Choice(label: String, value: String, options: List<Pair<String, String>>, enabled: Boolean, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Box {
            MenuButton(options.firstOrNull { it.first == value }?.second ?: value, enabled = enabled) { open = true }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { (code, name) -> DropdownMenuItem(text = { Text(name) }, onClick = { open = false; onPick(code) }) }
            }
        }
    }
}

@Composable
private fun NumberField(label: String, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.filter(Char::isDigit).take(9)) },
        enabled = enabled,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}
