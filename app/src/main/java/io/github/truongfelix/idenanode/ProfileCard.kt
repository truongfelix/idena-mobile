package io.github.truongfelix.idenanode

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/* The Node tab's Profile card: the identity, its validation, its invitation and the screens behind it. */

/**
 * [read]'s answer, tried again while it fails (the node's first seconds serve bcn_ calls only): after 10 s, then
 * twice as long each time, at most a minute apart ([pause]). Ends only with an answer or when its caller is cancelled.
 */
internal suspend fun <T> readUntilAnswered(read: suspend () -> T, pause: suspend (Long) -> Unit): T {
    var wait = 10_000L
    while (true) {
        try {
            return read()
        } catch (e: Throwable) {
            // As runCatching did: anything is tried again, unless the caller itself was cancelled.
            currentCoroutineContext().ensureActive()
            pause(wait)
            wait = minOf(wait * 2, 60_000L)
        }
    }
}

/** [profile] when it is [address]'s, else null: a read of another account (before a key import) says nothing. */
internal fun profileOf(address: String, profile: ContractProfile?): ContractProfile? =
    profile?.takeIf { it.address.equals(address, ignoreCase = true) }

/**
 * The Profile card, first on the Node tab: the avatar (drawn from the address), the identity and its age, the address
 * with copy; once the node has the account, the validation ([ValidationSection]) and the invitation that applies (a
 * code to activate, an invitation to accept, or the invitations to send); then the links to My flips, Practice
 * validation, History and Oracle votings.
 */
@Composable
fun ProfileCard(state: ScreenState, people: Map<String, Person>, onChanged: () -> Unit) {
    val context = LocalContext.current
    val status = state.status
    val ready = status?.takeUnless { it.accountPending }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(t(R.string.profile_title), style = MaterialTheme.typography.titleMedium)
            val address = status?.address ?: state.keyAddress
            if (address == null) {
                Text(t(R.string.profile_no_key))
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(address, 56.dp)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        when {
                            status == null -> Text(t(R.string.profile_switch_sync_on), style = MaterialTheme.typography.bodyMedium)
                            ready == null -> Text(t(R.string.profile_identity_after_sync), style = MaterialTheme.typography.bodyMedium)
                            else -> {
                                // A vouched member reads "Vouched" (B-316), from its profile in the profiles contract: read
                                // at each opening for an account without an identity only, and again when the node starts
                                // or stops syncing; the last answer for this address shown meanwhile (B-324: never the
                                // account's before a key import). While the node does not answer (its first seconds serve
                                // bcn_ calls only), tried again 10 s later, then up to every minute.
                                val read by produceState(ProfileReads.contract(address), address, ready.identityState, ready.syncing) {
                                    value = profileOf(address, value) ?: ProfileReads.contract(address)
                                    if (!showsVouched(ready.identityState)) return@produceState
                                    readUntilAnswered(
                                        read = {
                                            withContext(Dispatchers.IO) {
                                                NodeProfilesSource(NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))).profiles(listOf(address))
                                            }.values.firstOrNull()
                                        },
                                        pause = { delay(it) },
                                    )?.let {
                                        ProfileReads.keep(address, it)
                                        value = it
                                    }
                                }
                                val contract = profileOf(address, read)
                                val vouched = isShownVouched(ready.identityState, contract)
                                val color = statusPalette()(if (vouched) VOUCHED else ready.identityState)
                                Field(t(R.string.profile_identity), memberStatus(ready.identityState, contract), color)
                                if (!vouched) Field(t(R.string.profile_age), tp(R.plurals.profile_n_epochs, ready.age, ready.age), color)
                            }
                        }
                    }
                }
                AddressLine(address)
                if (ready != null && ready.syncing) {
                    Text(
                        t(R.string.profile_values_synced_block),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (ready != null) {
                SectionDivider()
                ValidationSection(ready)
                if (ready.identityState == "Undefined") {
                    SectionDivider()
                    ActivateCodeSection(ready, onChanged)
                }
                if (ready.identityState == "Invite") {
                    SectionDivider()
                    AcceptInvitationSection(ready, onChanged)
                }
                if (showInvitations(ready)) {
                    SectionDivider()
                    InvitationsSection(ready, people, onChanged)
                }
            }
            SectionDivider()
            // During the validation, only its own button: no practice next to it.
            val validating = ready != null && periodText(ready.period) != null
            if (ready != null && !validating) ProfileLink(t(R.string.profile_my_flips)) { context.startActivity(Intent(context, FlipActivity::class.java)) }
            if (!validating) ProfileLink(t(R.string.profile_practice_validation)) { context.startActivity(Intent(context, CeremonyActivity::class.java)) }
            if (ready != null) ProfileLink(t(R.string.profile_history)) { context.startActivity(Intent(context, HistoryActivity::class.java)) }
            if (ready != null && !validating) OracleVotingsLink(ready)
            if (ready != null && !validating) ProfileLink(t(R.string.profile_my_ads)) { context.startActivity(Intent(context, MyAdsActivity::class.java)) }
        }
    }
}

/**
 * The validation: its date once, with the time left (to the minute within a day of it or while it runs,
 * [validationIsClose]), the period and the button that opens it while it runs, the identity's task, and the flips,
 * with "Make a flip" while some are missing; then the reminders' switch.
 */
@Composable
fun ValidationSection(status: NodeStatus) {
    val context = LocalContext.current
    val now = Instant.now()
    val start = parseValidationTime(status.nextValidation)
    val date = start?.let {
        val format = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(ZoneId.systemDefault())
        val left = if (validationIsClose(now, it, status.period)) countdown(now, it) else timeUntil(now, it)
        "${format.format(it)} · $left"
    } ?: status.nextValidation
    val running = periodText(status.period)
    Text(if (running != null) t(R.string.profile_validation_now) else t(R.string.profile_next_validation), style = MaterialTheme.typography.titleSmall)
    Field(t(R.string.profile_date), date)
    running?.let { Field(t(R.string.profile_now), it) }
    if (status.period in VALIDATION_SCREEN_PERIODS) {
        Button(
            onClick = { context.startActivity(Intent(context, ValidationActivity::class.java)) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(t(R.string.profile_open_validation)) }
    }
    val answersSent = NodeSettings.answersSentFile(context, status.epoch, short = false).exists()
    Field(
        t(R.string.profile_my_task),
        currentTask(status.period, status.identityState, status.requiredFlips, status.availableFlips, status.madeFlips, answersSent),
    )
    if (status.requiredFlips > 0 || status.availableFlips > 0) {
        val quota = FlipQuota(status.identityState, status.requiredFlips, status.availableFlips, status.madeFlips)
        val extra = if (quota.available > quota.required) t(R.string.profile_flips_up_to, quota.available) else ""
        Field(t(R.string.profile_flips), t(R.string.profile_flips_made, quota.made, quota.required, extra) + if (quota.missing == 0) " ✓" else "")
        if (quota.missing > 0) {
            Text(
                tp(R.plurals.profile_flips_missing, quota.missing, quota.missing, quota.missingOutcomeLabel),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            if (quota.canMake && status.period == "None") {
                Button(
                    onClick = { context.startActivity(Intent(context, FlipActivity::class.java)) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(t(R.string.profile_make_flip)) }
            }
        }
    }
    if (running == null && start != null && ReminderPlan.of(status)?.takesPart == true) ReminderSwitch()
}

/** "Remind me": the notifications before the validation ([ValidationReminders]); says it when Android blocks them. */
@Composable
private fun ReminderSwitch() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var on by remember { mutableStateOf(ValidationReminders.isOn(context)) }
    var allowed by remember { mutableStateOf(true) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = ValidationReminders.allowed(context) }
    // Read again when the user comes back from the phone's settings.
    LaunchedEffect(Unit) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { allowed = ValidationReminders.allowed(context) } }
    fun set(value: Boolean) {
        on = value
        ValidationReminders.setOn(context, value)
        if (value && !allowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = ::set),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(t(R.string.reminder_switch), style = MaterialTheme.typography.bodyMedium)
            Text(t(R.string.reminder_switch_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (on && !allowed) Text(t(R.string.reminder_blocked), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Switch(checked = on, onCheckedChange = null)
    }
}

@Composable
private fun SectionDivider() {
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
}

/**
 * The link to the oracle votings, with how many open votings of the identity's committees it has not voted in
 * yet: read from the node once it is synced, each time the app comes back and every 10 minutes.
 */
@Composable
private fun OracleVotingsLink(status: NodeStatus) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var toVote by remember(status.address) { mutableStateOf<String?>(null) }
    val synced = !status.syncing
    LaunchedEffect(status.address, synced) {
        if (!synced) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                withContext(Dispatchers.IO) { runCatching { toVoteText(votingNode(context).page(VotingTab.ToVote, status.address)) } }
                    .onSuccess { toVote = it }
                delay(10 * 60_000L)
            }
        }
    }
    ProfileLink(t(R.string.profile_oracle_votings), toVote) { context.startActivity(Intent(context, OracleVotingsActivity::class.java)) }
}

/** A screen behind the profile: its title, what waits there ([detail]), and a chevron. */
@Composable
private fun ProfileLink(title: String, detail: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The periods in which the validation screens open: the flip lottery and both sessions. */
val VALIDATION_SCREEN_PERIODS = listOf("FlipLottery", "ShortSession", "LongSession")
