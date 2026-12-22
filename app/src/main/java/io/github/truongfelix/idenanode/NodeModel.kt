package io.github.truongfelix.idenanode

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.github.truongfelix.idenanode.go.mobile.Mobile
import java.net.ConnectException
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** What the menu and its pages show, refreshed every few seconds while the app is shown. */
data class ScreenState(
    val syncEnabled: Boolean = false,
    val hasKey: Boolean = false,
    val keyAddress: String? = null,
    val status: NodeStatus? = null,
    val startError: String? = null,
    val network: String = "",
    val ignoringBatteryOptimizations: Boolean = true,
    /** How long ago the service started the node; null when unknown. */
    val runningForMs: Long? = null,
    /** The chain's blocks per second over the last minute while syncing; null until measured. */
    val blocksPerSecond: Double? = null,
    /** The fast sync's headers per second over the last minute while syncing; null until measured. */
    val headersPerSecond: Double? = null,
    /** The step of a start, while only the node's first RPC answers; null when the node runs, or nothing answers. */
    val startPhase: StartPhase? = null,
    /** What the node says it does while it syncs (bcn_syncing's message); empty for nothing. */
    val nodeMessage: String = "",
    /** The node missed the last read or two ([isShortGap]): [status] is the one before. */
    val silent: Boolean = false,
    /** The Advanced settings chosen by the user, and those of the node's last start. */
    val options: NodeOptions = NodeOptions(),
    val runningOptions: RunningOptions = RunningOptions(),
) {
    /** Whether the phone was read: until then the state is its defaults (a read always names the network). */
    val isRead: Boolean
        get() = network.isNotEmpty()
}

/**
 * The node as the app shows it, for the menu, its pages and the title row's dot: while the menu or a page shows,
 * everything every 3 s; on Social only the title row's sync, peers and head block (three calls) every 5 s. Nothing while the app is hidden.
 */
class NodeModel(private val context: Context) {
    // The key and the switch from the start: the screen never says "no account" to someone who has one.
    var state by mutableStateOf(ScreenState(syncEnabled = NodeSettings.isSyncEnabled(context), hasKey = NodeSettings.hasKey(context)))
        private set

    /** The node at the last read; null when it did not answer. */
    var view by mutableStateOf<NodeView?>(null)
        private set

    /** Whether the menu or one of its pages is shown: then everything is read. */
    var nodeTabVisible by mutableStateOf(true)

    // When the node last answered a read ([SystemClock.elapsedRealtime]); null: never since its start or another key.
    private var answeredAt: Long? = null
    // The account imported last ([keyReplaced]), and the one the node must answer for: another's answer is not shown.
    private var imported: String? = null
    private var expected: String? = null
    // Grows when the person changes something: a read begun before does not undo it.
    private var changes = 0

    private val chainRate = SyncRate()
    private val headerRate = SyncRate()

    /** Whether the chain grew over the last minute. */
    val chainMoving: Boolean
        get() = (state.blocksPerSecond ?: 0.0) > 0

    /** The speed of the sync's step: headers while they download, else blocks. */
    fun stepSpeed(step: SyncStep): Double? = if (step.phase == SyncPhase.Headers) state.headersPerSecond else state.blocksPerSecond

    /** The flips to make before the validation, at the last full read: null before it, while syncing, and once the validation started. */
    val flipQuota: FlipQuota?
        get() = state.status?.takeIf { it.period == "None" && !it.syncing }?.let { FlipQuota(it.identityState, it.requiredFlips, it.availableFlips, it.madeFlips) }

    /** The required flips not made yet (0 with no [flipQuota]). */
    val flipsMissing: Int
        get() = flipQuota?.missing ?: 0

    /** Whether the validation's screens are open now: the flip lottery and both sessions, at the last full read. */
    val validationOpen: Boolean
        get() = state.status?.takeIf { !it.syncing }?.period in VALIDATION_SCREEN_PERIODS

    /** Less than 10 minutes before the validation, or during it; not while the node catches up with old epochs. */
    private val validationNear: Boolean
        get() = state.status?.takeIf { !it.syncing }?.let {
            it.period.isNotEmpty() && it.period != "None" ||
                parseValidationTime(it.nextValidation)?.let { start -> Duration.between(Instant.now(), start) < Duration.ofMinutes(10) } == true
        } == true

    private val barInput: NodeBarInput
        get() = NodeBarInput(
            syncEnabled = state.syncEnabled,
            hasKey = state.hasKey,
            startError = state.startError,
            node = view,
            runningForMs = state.runningForMs,
            speed = view?.let { stepSpeed(it.syncStep(chainMoving)) },
            backgroundIssue = backgroundIssue(state.ignoringBatteryOptimizations),
            chainMoving = chainMoving,
            nowSeconds = System.currentTimeMillis() / 1000,
            startPhase = state.startPhase,
            nodeMessage = state.nodeMessage,
            silent = state.silent,
        )

    /** The node's state in one line. */
    val bar: BarState
        get() = nodeBarState(barInput)

    /** The word beside the title row's dot; null when all is well. */
    val dotWord: String?
        get() = dotWord(barInput)

    /** The Node page's line under Sync. */
    val syncLine: String
        get() = nodeSyncLine(barInput)

    /** What the newcomer's guide in Social reads ([syncGuide]). */
    fun guideInput(): GuideInput {
        val node = view
        return GuideInput(
            hasKey = state.hasKey,
            syncEnabled = state.syncEnabled,
            startError = state.startError,
            node = node,
            runningForMs = state.runningForMs,
            chainMoving = chainMoving,
            speed = node?.let { stepSpeed(it.syncStep(chainMoving)) },
            startPhase = state.startPhase,
            onWifi = state.network == "Wi-Fi" || state.network == "Ethernet",
            ignoringBatteryOptimizations = state.ignoringBatteryOptimizations,
            nowSeconds = System.currentTimeMillis() / 1000,
        )
    }

    /** Reads everything the menu and its pages show. */
    suspend fun refresh() {
        val begun = changes
        val next = withContext(Dispatchers.IO) { readState(context, state.status, answeredAt, expected) }
        if (begun != changes) return
        if (next.silent) {
            state = next.copy(blocksPerSecond = state.blocksPerSecond, headersPerSecond = state.headersPerSecond)
            return
        }
        if (next.status != null) answeredAt = SystemClock.elapsedRealtime()
        state = withRates(next, next.status?.takeIf { it.syncing }?.let { it.stateBlock to it.currentBlock })
        view = next.status?.let {
            NodeView(
                it.peers, it.syncing, it.currentBlock, it.highestBlock, validation = it.period != "None", wrongTime = it.wrongTime,
                chainBlock = it.stateBlock, headTime = it.headTime,
            )
        }
    }

    /** Reads what the title row shows: the app's files, then the node's sync and peers. */
    private suspend fun refreshBar() {
        val begun = changes
        val (local, node) = withContext(Dispatchers.IO) {
            val local = readLocal(context, state)
            val rpc = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))
            var message = ""
            val answer = runCatching {
                val sync = rpc.call("bcn_syncing") as JSONObject
                message = sync.optString("message")
                val peers = (rpc.call("net_peers") as? JSONArray)?.length() ?: 0
                val head = rpc.call("bcn_lastBlock") as JSONObject
                NodeView(
                    peers, sync.optBoolean("syncing"), sync.optLong("currentBlock"), sync.optLong("highestBlock"),
                    validation = false, wrongTime = sync.optBoolean("wrongTime"),
                    chainBlock = head.optLong("height"), headTime = head.optLong("timestamp").takeIf { it > 0 },
                )
            }
            val node = answer.getOrNull()?.takeIf { local.syncEnabled }
            val silent = node == null && isShortGap(missedRead(local, answer.exceptionOrNull(), answeredAt))
            val startPhase = if (node == null && !silent && local.syncEnabled) readStartPhase(context, rpc) else null
            // The status stays until the next full read, unless the node is off or gone; the account is still known then.
            val status = local.status?.takeIf { node != null || silent }
            val keyAddress = if (status == null) ownAddress(local) else local.keyAddress
            local.copy(status = status, keyAddress = keyAddress, startPhase = startPhase, nodeMessage = message, silent = silent) to node
        }
        if (begun != changes) return
        if (local.silent) {
            state = local
            return
        }
        if (node != null) answeredAt = SystemClock.elapsedRealtime()
        state = withRates(local, node?.takeIf { it.syncing }?.let { (it.chainBlock ?: it.currentBlock) to it.currentBlock })
        view = node
    }

    /** [next] with the chain's and the headers' speeds, from [blocks] (chain, headers) while syncing. */
    private fun withRates(next: ScreenState, blocks: Pair<Long, Long>?): ScreenState =
        next.copy(blocksPerSecond = blocks?.let { chainRate.update(it.first) }, headersPerSecond = blocks?.let { headerRate.update(it.second) })

    /** The account of the phone's key, as far as [state] and the last import tell. */
    private fun ownAddress(state: ScreenState): String? = imported ?: state.status?.address ?: state.keyAddress

    /** The Sync switch was turned: the screen follows before the next read. */
    fun syncChanged(enabled: Boolean) {
        changes++
        state = if (enabled) {
            state.copy(syncEnabled = true, startError = null, runningForMs = 0)
        } else {
            state.copy(
                syncEnabled = false, startError = null, silent = false, startPhase = null,
                status = null, keyAddress = ownAddress(state),
            )
        }
        if (enabled) return
        view = null
        answeredAt = null
        // Its next start reads the phone's key.
        expected = imported
    }

    /**
     * The node's key is now that of [address] (null when it could not be read): nothing of the account before shows any
     * more, unless the node [keeps] running with it until its next start (during a validation).
     */
    fun keyReplaced(address: String?, keeps: Boolean) {
        changes++
        imported = address
        expected = address.takeUnless { keeps }
        if (!keeps) {
            state = state.copy(hasKey = true, status = null, silent = false, keyAddress = address)
            view = null
            answeredAt = null
        }
    }

    /** Another Advanced setting was chosen: the screen follows before the next read. */
    fun optionsChanged() {
        state = state.copy(options = NodeSettings.options(context))
    }

    suspend fun run(lifecycle: Lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // On Social, still reads everything once a minute, every 5 s from 10 minutes before the
            // validation to its end: the title row tells of the flips to make and opens the validation.
            var lastFull = 0L
            while (true) {
                val now = SystemClock.elapsedRealtime()
                if (nodeTabVisible || validationNear || fullReadDue(now - lastFull, unknown = state.status == null && view != null)) {
                    refresh()
                    // A missed read is tried again at the next turn.
                    if (!state.silent) lastFull = now
                    delay(if (nodeTabVisible) 3_000 else 5_000)
                } else {
                    refreshBar()
                    delay(5_000)
                }
            }
        }
    }
}

/**
 * Whether Social's title row needs everything read again, [sinceLast] ms after the last time: every minute, but soon once
 * the node answers and its account's state is [unknown] (it started, or was silent): a validation may be running.
 */
internal fun fullReadDue(sinceLast: Long, unknown: Boolean): Boolean = sinceLast >= if (unknown) 10_000 else 60_000

/** The sync speed over the last minute, from the blocks the screen reads every few seconds. */
private class SyncRate {
    private val samples = ArrayDeque<Pair<Long, Long>>()

    /** Adds the current block; returns blocks per second, or null until 10 s are measured. */
    fun update(block: Long): Double? {
        val now = SystemClock.elapsedRealtime()
        // A lower block means the node started over: the old samples no longer apply.
        if (samples.isNotEmpty() && block < samples.last().second) samples.clear()
        samples.addLast(now to block)
        while (samples.size > 2 && now - samples[1].first >= 60_000) samples.removeFirst()
        val (firstTime, firstBlock) = samples.first()
        val seconds = (now - firstTime) / 1000.0
        return if (seconds >= 10) (block - firstBlock) / seconds else null
    }
}

/** Everything, with [last], the status before, through a short gap ([shownStatus]). */
private fun readState(context: Context, last: NodeStatus?, lastAt: Long?, expected: String?): ScreenState {
    val rpc = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))
    val answer = runCatching { rpc.status() }
    val read = answer.getOrNull()
    val local = readLocal(context, ScreenState(nodeMessage = read?.message.orEmpty()))
    val gap = read == null && isShortGap(missedRead(local, answer.exceptionOrNull(), lastAt))
    // Reading the key needs the Keystore and the node library; only when the node does not answer for it.
    val other = read != null && expected != null && !read.address.equals(expected, ignoreCase = true)
    val keyAddress = if (read == null || other || !local.syncEnabled) nodeKeyAddress(context) else null
    val status = shownStatus(read, last, gap, local.syncEnabled, keyAddress, expected)
    val silent = gap && status != null
    return local.copy(
        status = status,
        silent = silent,
        startPhase = when {
            status != null || !local.syncEnabled -> null
            // The node with the key before is about to stop.
            other -> StartPhase.Starting
            else -> readStartPhase(context, rpc)
        },
        keyAddress = keyAddress,
    )
}

/** The read of the node that failed with [error], answered last at [lastAt]. */
private fun missedRead(local: ScreenState, error: Throwable?, lastAt: Long?) = MissedRead(
    syncEnabled = local.syncEnabled,
    startError = local.startError,
    refused = error is ConnectException,
    answeredAgoMs = lastAt?.let { SystemClock.elapsedRealtime() - it },
    runningForMs = local.runningForMs,
)

/** The address of the phone's key; null without one, or when it cannot be read. Off the main thread. */
internal fun nodeKeyAddress(context: Context): String? =
    if (!NodeSettings.hasKey(context)) null
    else runCatching { NodeKeys.files(context).read() }.getOrNull()?.let { key ->
        try {
            Mobile.privateKeyAddress(key)
        } finally {
            key.fill(0)
        }
    }?.ifEmpty { null }

/**
 * [state] with what the app reads without the node: the switch, the start error, the network, the background,
 * the Advanced settings.
 */
private fun readLocal(context: Context, state: ScreenState): ScreenState {
    val errorFile = NodeSettings.startErrorFile(context)
    return state.copy(
        syncEnabled = NodeSettings.isSyncEnabled(context),
        hasKey = NodeSettings.hasKey(context),
        startError = if (errorFile.exists()) errorFile.readText() else null,
        network = networkName(context),
        ignoringBatteryOptimizations = context.getSystemService(PowerManager::class.java)
            .isIgnoringBatteryOptimizations(context.packageName),
        runningForMs = NodeSettings.runningForMs(context),
        options = NodeSettings.options(context),
        runningOptions = NodeSettings.runningOptions(context),
    )
}

private fun networkName(context: Context): String {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return t(R.string.node_network_offline)
    return when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> t(R.string.node_network_mobile_data)
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        else -> t(R.string.node_network_other)
    }
}
