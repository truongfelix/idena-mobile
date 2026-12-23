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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.github.truongfelix.idenanode.go.mobile.Mobile
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/* The Identity page: the identity, its validation, its invitation, the screens behind it, and the key. */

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
 * The Identity page: who the account is ([IdentityHeader]); once the node has the account, the validation
 * ([ValidationSection]) and the invitation that applies (a code to activate, an invitation to accept); then the links to
 * what the identity has and does, the key and the phone's lock. Without a key at its opening, the key comes first.
 */
@Composable
fun IdentityPage(model: NodeModel, social: SocialModel, keep: PageKeep, setSync: (Boolean) -> Unit, onPage: (AppPage) -> Unit) {
    val context = LocalContext.current
    val state = model.state
    val ready = state.status?.takeUnless { it.accountPending }
    // Kept until the page is left, so that the account just created or imported is told where the person looks.
    val keyFirst = remember { !NodeSettings.hasKey(context) }
    val changed = { keep.scope.launch { model.refresh() }; Unit }
    if (keyFirst) AccountKey(model, keep, setSync)
    (state.status?.address ?: state.keyAddress)?.let { IdentityHeader(it, state, displayName(it, social.names), setSync) }
    ready?.let {
        PageCard { ValidationSection(it) }
        if (it.identityState == "Undefined") PageCard { key(it.address) { ActivateCodeSection(it, keep.invites(it.address), keep.scope, changed) } }
        if (it.identityState == "Invite") PageCard { key(it.address) { AcceptInvitationSection(it, keep.invites(it.address), keep.scope, changed) } }
    }
    IdentityLinks(ready, onPage)
    if (!keyFirst) AccountKey(model, keep, setSync)
    if (state.hasKey) PageCard { PhoneLockRow() }
}

/** The avatar (drawn from the address), the name when one is known, the state and age, and the address, short until tapped, with copy. */
@Composable
private fun IdentityHeader(address: String, state: ScreenState, name: String, setSync: (Boolean) -> Unit) {
    val ready = state.status?.takeUnless { it.accountPending }
    var whole by rememberSaveable { mutableStateOf(false) }
    val medium = MaterialTheme.typography.bodyMedium
    PageCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PersonAvatar(address, 64.dp)
            Column(Modifier.weight(1f).padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (name != shortAddress(address)) Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                when {
                    state.status == null -> Text(t(if (state.syncEnabled) R.string.profile_identity_after_sync else R.string.profile_switch_sync_on), style = medium)
                    ready == null -> Text(t(R.string.profile_identity_after_sync), style = medium)
                    else -> IdentityStateLine(address, ready, MaterialTheme.typography.titleMedium)
                }
            }
        }
        val toggle = Modifier.clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = t(if (whole) R.string.profile_short_address else R.string.profile_full_address)) { whole = !whole }
        AddressLine(address, shown = if (whole) address else shortAddress(address), textModifier = toggle)
        if (ready != null && ready.syncing) Text(t(R.string.profile_values_synced_block), style = MaterialTheme.typography.bodySmall)
        if (state.status == null && !state.syncEnabled) Button(onClick = { setSync(true) }) { Text(t(R.string.guide_turn_on)) }
    }
}

/** The identity's state ("Vouched" for a vouched member, B-316) in its color, and its age. */
@Composable
fun IdentityStateLine(address: String, ready: NodeStatus, style: TextStyle) {
    val contract = rememberContract(address, ready)
    val vouched = isShownVouched(ready.identityState, contract)
    val age = if (vouched) null else tp(R.plurals.profile_n_epochs, ready.age, ready.age)
    Text(
        listOfNotNull(memberStatus(ready.identityState, contract), age).joinToString(" · "),
        style = style, color = statusPalette()(if (vouched) VOUCHED else ready.identityState),
    )
}

/**
 * [address]'s profile in the profiles contract: read at each opening for an account without an identity only, and again
 * when the node starts or stops syncing; the last answer for this address meanwhile (B-324: never the account's before a
 * key import). While the node does not answer (its first seconds serve bcn_ calls only), tried again 10 s later, then up
 * to every minute.
 */
@Composable
private fun rememberContract(address: String, ready: NodeStatus): ContractProfile? {
    val context = LocalContext.current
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
    return profileOf(address, read)
}

/** The screens behind the identity. */
@Composable
private fun IdentityLinks(ready: NodeStatus?, onPage: (AppPage) -> Unit) {
    val context = LocalContext.current
    fun open(activity: Class<*>) = context.startActivity(Intent(context, activity))
    // During the validation, only its own button: no practice next to it.
    val validating = ready != null && periodText(ready.period) != null
    val account = ready?.takeUnless { validating }
    PageLinks(
        listOfNotNull(
            account?.let { { PageLink(AppIcons.Flips, t(R.string.profile_my_flips)) { open(FlipActivity::class.java) } } },
            if (validating) null else ({ PageLink(AppIcons.Practice, t(R.string.profile_practice_validation)) { open(CeremonyActivity::class.java) } }),
            ready?.let { { PageLink(AppIcons.History, t(R.string.profile_history)) { HistoryActivity.open(context, HistoryTab.Ceremonies) } } },
            ready?.takeIf(::showInvitations)?.let {
                { PageLink(AppIcons.Invite, t(R.string.wallet_invite_invitations), tp(R.plurals.wallet_invite_left, it.invites, it.invites)) { onPage(AppPage.Invitations) } }
            },
            account?.let { { OracleVotingsLink(it) } },
            account?.let { { PageLink(AppIcons.Ads, t(R.string.profile_my_ads)) { open(MyAdsActivity::class.java) } } },
        ),
    )
}

/** The Key card ([KeyCard]), with what makes, exports and imports the node's key; the node reads it at its next start. */
@Composable
private fun AccountKey(model: NodeModel, keep: PageKeep, setSync: (Boolean) -> Unit) {
    val context = LocalContext.current
    val state = model.state
    // The node key is kept encrypted (NodeKeys); the node reads it at its next start.
    val importKey: suspend (String, String) -> String = { key, password ->
        withContext(Dispatchers.IO) {
            runCatching {
                val opened = Mobile.openKey(key, password)
                try {
                    NodeKeys.files(context).write(opened)
                } finally {
                    opened.fill(0)
                }
                // The conversations of the account before: a tap would open them under the new one.
                runCatching { ChatNotifications.clearAll(context) }
            }.exceptionOrNull()?.let { it.message ?: "$it" } ?: ""
        }
    }
    KeyCard(
        state,
        newKey = { Mobile.newKey(it) },
        exportKey = { password ->
            val key = NodeKeys.files(context).read() ?: throw IOException(t(R.string.node_no_key))
            try {
                Mobile.exportKey(key, password)
            } finally {
                key.fill(0)
            }
        },
        onCreate = { backup, password, done ->
            keep.scope.launch {
                val error = importKey(backup, password)
                if (error.isNotEmpty()) {
                    done(false, t(R.string.node_account_not_created, error))
                } else {
                    model.keyReplaced(withContext(Dispatchers.IO) { nodeKeyAddress(context) }, keeps = false)
                    setSync(true)
                    done(true, NEW_ACCOUNT_MESSAGE)
                }
                model.refresh()
            }
        },
        // After the first read, which may add what stands above it.
        start = keep.keyStart.takeIf { state.isRead },
        onStarted = { keep.keyStart = null },
    ) { key, password, done ->
        keep.scope.launch {
            val error = importKey(key, password)
            if (error.isNotEmpty()) {
                done(false, error)
            } else {
                val risk = state.status?.let { restartRisk(Instant.now(), parseValidationTime(it.nextValidation), it.period) }
                val imported = keyImported(state.syncEnabled, risk)
                model.keyReplaced(withContext(Dispatchers.IO) { nodeKeyAddress(context) }, keeps = state.syncEnabled && !imported.restart)
                if (imported.restart) NodeService.restart(context)
                done(true, imported.message)
            }
            model.refresh()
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
    Text(if (running != null) t(R.string.profile_validation_now) else t(R.string.profile_next_validation), style = MaterialTheme.typography.titleMedium)
    PageLine(t(R.string.profile_date), date)
    running?.let { PageLine(t(R.string.profile_now), it) }
    if (status.period in VALIDATION_SCREEN_PERIODS) {
        Button(
            onClick = { ValidationActivity.open(context) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(t(R.string.profile_open_validation)) }
    }
    val answersSent = NodeSettings.answersSent(context, status.epoch, short = false)
    PageLine(
        t(R.string.profile_my_task),
        currentTask(status.period, status.identityState, status.requiredFlips, status.availableFlips, status.madeFlips, answersSent),
    )
    if (status.requiredFlips > 0 || status.availableFlips > 0) {
        val quota = FlipQuota(status.identityState, status.requiredFlips, status.availableFlips, status.madeFlips)
        val extra = if (quota.available > quota.required) t(R.string.profile_flips_up_to, quota.available) else ""
        PageLine(t(R.string.profile_flips), t(R.string.profile_flips_made, quota.made, quota.required, extra))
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
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(on, role = Role.Switch, onValueChange = ::set),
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
    PageLink(AppIcons.Votes, t(R.string.profile_oracle_votings), toVote) { context.startActivity(Intent(context, OracleVotingsActivity::class.java)) }
}

/** The periods in which the validation screens open: the flip lottery and both sessions. */
val VALIDATION_SCREEN_PERIODS = listOf("FlipLottery", "ShortSession", "LongSession")
