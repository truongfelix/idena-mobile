package io.github.truongfelix.idenanode

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.math.BigDecimal

/*
 * Publishing a voting is two transactions, its deploy then its launch, minutes apart. They go on in the app's own scope
 * ([Publications]), whatever screen is shown, and the deploy is written on the phone before it is sent ([PendingDeploy]):
 * the app stopped in between, its voting is found again, and nothing is deployed twice.
 */

/**
 * A deploy asked of the node, until its voting is known. [key]: the ad's draft, or [NEW_VOTING]; [pieces]: what its
 * payload contains, to know it again without its [hash] (none until the node answered); [fund]: the rewards fund to keep
 * ([VotingFunds]), zero when the contract does; [adCid]: the ad it reviews; [launches]: whether its launch was to follow.
 */
data class PendingDeploy(
    val key: String,
    val from: String,
    val title: String,
    val pieces: List<String>,
    val fund: BigDecimal,
    val adCid: String,
    val launches: Boolean,
    val sentAt: Long,
    val hash: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("key", key).put("from", from).put("title", title).put("pieces", JSONArray(pieces)).put("fund", fund.toPlainString())
        .put("adCid", adCid).put("launches", launches).put("sentAt", sentAt).put("hash", hash)

    companion object {
        fun fromJson(json: JSONObject): PendingDeploy? = runCatching {
            val pieces = json.getJSONArray("pieces")
            PendingDeploy(
                json.getString("key"), json.getString("from"), json.getString("title"), (0 until pieces.length()).map { pieces.getString(it) },
                BigDecimal(json.getString("fund")), json.getString("adCid"), json.getBoolean("launches"), json.getLong("sentAt"), json.getString("hash"),
            )
        }.getOrNull()
    }
}

/** The key of a voting published from the New voting form. */
const val NEW_VOTING = "voting"

/** The deploys of a saved list (a JSON array), skipping entries that cannot be read. */
fun parsePendingDeploys(text: String): List<PendingDeploy> {
    val list = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
    return (0 until list.length()).mapNotNull { i -> list.optJSONObject(i)?.let(PendingDeploy::fromJson) }
}

/** Where the deploys under way are kept. */
interface DeployKeep {
    fun all(): List<PendingDeploy>

    /** Keeps [deploy], in place of the one of the same key. Throws when it cannot be written. */
    fun save(deploy: PendingDeploy)

    fun remove(key: String)
}

/** [DeployKeep] in [file] (voting_deploys.json in the node's folder). The calls touch files: use them off the main thread. */
class DeployFile(private val file: File) : DeployKeep {
    override fun all(): List<PendingDeploy> = runCatching { parsePendingDeploys(file.readText()) }.getOrDefault(emptyList())

    override fun save(deploy: PendingDeploy) = synchronized(LOCK) { write(all().filterNot { it.key == deploy.key } + deploy) }

    override fun remove(key: String) = synchronized(LOCK) { write(all().filterNot { it.key == key }) }

    private fun write(deploys: List<PendingDeploy>) {
        val tmp = File(file.path + ".tmp")
        // On the storage before the deploy goes out: a phone that loses its power keeps it too.
        FileOutputStream(tmp).use {
            it.write(JSONArray(deploys.map { deploy -> deploy.toJson() }).toString().toByteArray())
            it.fd.sync()
        }
        if (!tmp.renameTo(file)) throw IOException("cannot save the voting")
    }

    private companion object {
        val LOCK = Any()
    }
}

/** What following a deploy asks of the node. */
interface DeployNode {
    /** The deploy [hash] in its block, or null once the node no longer has it ([waitForBlock]). */
    suspend fun block(hash: String): InBlock?

    /** The voting the deploy [hash] made; null without a receipt. */
    fun contract(hash: String): String?

    /** The hash of a deploy of [from], in the pool or in a block, whose payload contains [pieces]; null without one. */
    fun find(from: String, pieces: List<String>): String?

    /**
     * The voting of [from] with the question and the start of [pieces], in the chain's state; null without one. The node
     * may miss a transaction of a block it skipped in a fast sync, or added with another account's key, never its voting.
     */
    fun made(from: String, pieces: List<String>): String?

    fun synced(): Boolean
}

/** [DeployNode] through the app's own node. */
class RpcDeployNode(private val rpc: NodeRpc, private val lookup: TxLookup) : DeployNode {
    override suspend fun block(hash: String): InBlock? = waitForBlock(lookup, hash)

    override fun contract(hash: String): String? = VotingOwnerNode(rpc).deployed(hash)

    override fun find(from: String, pieces: List<String>): String? =
        // The pool first: a transaction that leaves it meanwhile is in the blocks read next.
        listOf("bcn_pendingTransactions", "bcn_transactions").firstNotNullOfOrNull { method ->
            val result = rpc.call(method, JSONArray().put(JSONObject().put("address", from).put("count", 100))) as? JSONObject
            val txs = result?.optJSONArray("transactions") ?: JSONArray()
            findDeploy((0 until txs.length()).map { txs.getJSONObject(it) }, pieces)
        }

    override fun made(from: String, pieces: List<String>): String? {
        var token: String? = null
        while (true) {
            val page = rpc.call("contract_oracleVotings", votingListParams(VotingTab.Mine, from, token), readTimeoutMs = 60_000) as? JSONObject
            val list = page?.optJSONArray("result") ?: JSONArray()
            findVoting((0 until list.length()).map { list.getJSONObject(it) }, from, pieces)?.let { return it }
            token = parseVotingPage(page).next ?: return null
        }
    }

    override fun synced(): Boolean = rpc.synced()
}

/** The voting among [votings] (contract_oracleVotings) that [from] made with the question and the start of [pieces], or null. */
fun findVoting(votings: List<JSONObject>, from: String, pieces: List<String>): String? = votings.firstOrNull { json ->
    val start = parseVoting(json).startTime?.let { argPieces(JSONArray().put(contractArg(1, "uint64", it.epochSecond.toString()))) }
    json.optString("author").equals(from, ignoreCase = true) && start != null &&
        (listOf(json.optString("fact").removePrefix("0x")) + start).map { it.lowercase() } == pieces.take(2).map { it.lowercase() }
}?.let { parseVoting(it).contract }

/** The hash of the deploy among [txs] whose payload contains [pieces] (its question, settings and start), or null. */
fun findDeploy(txs: List<JSONObject>, pieces: List<String>): String? = txs.firstOrNull { tx ->
    val payload = tx.optString("payload").lowercase()
    tx.optString("type") == "deployContract" && pieces.all { it.lowercase() in payload }
}?.optString("hash")

/** How a deploy ended: its voting, or why there is none. */
sealed interface DeployEnd {
    data class Made(val contract: String) : DeployEnd
    data class Failed(val message: String) : DeployEnd
}

/** How long a deploy without a hash is looked for before it counts as never sent: about 30 blocks. */
const val DEPLOY_SEARCH_MS = 10 * 60_000L

/**
 * Follows [deploy] to its end. Without a hash (the node's answer was lost, or the app stopped before it), it is looked
 * for by its payload first, until a synced node has not had it for [DEPLOY_SEARCH_MS]. It counts as not sent only once
 * its voting is not in the chain's state either ([DeployNode.made]). A node that does not answer is asked again. The calls block: run it on an IO thread.
 */
suspend fun followDeploy(
    deploy: PendingDeploy,
    node: DeployNode,
    keep: DeployKeep,
    now: () -> Long = System::currentTimeMillis,
    pause: suspend (Long) -> Unit = { delay(it) },
): DeployEnd {
    /** The end of a deploy whose transaction the node does not have. */
    suspend fun withoutTx(): DeployEnd {
        while (true) {
            val made = runCatching { node.made(deploy.from, deploy.pieces) }
            if (made.isSuccess) return made.getOrNull()?.let { DeployEnd.Made(it) } ?: DeployEnd.Failed(t(R.string.voting_not_published, NOT_SENT))
            pause(BLOCK_POLL_MS)
        }
    }
    var hash = deploy.hash
    while (hash.isEmpty()) {
        // Asked before the lists: what the node takes back at the end of a sync is then in them.
        val synced = runCatching { node.synced() }.getOrDefault(false)
        val found = runCatching { node.find(deploy.from, deploy.pieces) }
        hash = found.getOrNull().orEmpty()
        when {
            hash.isNotEmpty() -> runCatching { keep.save(deploy.copy(hash = hash)) }
            found.isSuccess && synced && now() - deploy.sentAt >= DEPLOY_SEARCH_MS -> return withoutTx()
            else -> pause(BLOCK_POLL_MS)
        }
    }
    val block = node.block(hash) ?: return withoutTx()
    block.error?.let { return DeployEnd.Failed(t(R.string.voting_contract_refused_it, it)) }
    while (true) {
        runCatching { node.contract(hash) ?: node.made(deploy.from, deploy.pieces) }.getOrNull()?.let { return DeployEnd.Made(it) }
        pause(BLOCK_POLL_MS)
    }
}

/**
 * Deploys once: [deploy] is kept, then sent ([send] gives its hash), then followed; [made] keeps the voting where it
 * belongs (the ad's draft, its fund) before the deploy is forgotten. One already under way for the same key is not sent
 * again. A send whose answer was lost is followed as one the app forgot.
 */
suspend fun deployOnce(
    deploy: PendingDeploy,
    node: DeployNode,
    keep: DeployKeep,
    send: () -> String,
    made: (PendingDeploy, String) -> Unit,
    now: () -> Long = System::currentTimeMillis,
    pause: suspend (Long) -> Unit = { delay(it) },
): DeployEnd {
    if (keep.all().any { it.key == deploy.key }) return DeployEnd.Failed(t(R.string.voting_publish_under_way))
    runCatching { keep.save(deploy) }.onFailure { return DeployEnd.Failed(t(R.string.voting_not_published, it.message.toString())) }
    val sent = try {
        deploy.copy(hash = send()).also { runCatching { keep.save(it) } }
    } catch (e: SendUnsure) {
        deploy
    } catch (e: Exception) {
        runCatching { keep.remove(deploy.key) }
        return DeployEnd.Failed(sendFailureText(e) { t(R.string.voting_not_published, it) })
    }
    return endDeploy(sent, node, keep, made, now, pause)
}

/** Follows [deploy], sent already, keeps its voting ([made]) and forgets it. Also what a restarted app does with those it kept. */
suspend fun endDeploy(
    deploy: PendingDeploy,
    node: DeployNode,
    keep: DeployKeep,
    made: (PendingDeploy, String) -> Unit,
    now: () -> Long = System::currentTimeMillis,
    pause: suspend (Long) -> Unit = { delay(it) },
): DeployEnd {
    val end = followDeploy(deploy, node, keep, now, pause)
    // A voting that could not be kept (a full phone) is found again at the next start.
    val kept = end !is DeployEnd.Made || runCatching { made(deploy, end.contract) }.isSuccess
    if (kept) runCatching { keep.remove(deploy.key) }
    return end
}

/** How a publish ended: the voting, if the deploy made one, and what is to be said of it (null when all went through). */
data class PublishOutcome(val contract: String?, val message: String?)

/**
 * Publishes [plan] for [key] and waits for its block ([deployOnce]); then, when the voting starts now, launches it and
 * waits again. [status] says each step. A launch that fails leaves the voting published, not started: its page offers Launch.
 */
internal suspend fun publishAndLaunch(
    context: Context,
    key: String,
    me: String,
    form: NewVotingForm,
    plan: PublishPlan,
    status: (String) -> Unit,
): PublishOutcome = withContext(Dispatchers.IO) {
    val rpc = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))
    val lookup = NodeTxLookup(context)
    val node = VotingOwnerNode(rpc)
    status(t(R.string.voting_publishing))
    val fund = if (fundIsForgotten(form)) form.rewardsFund else BigDecimal.ZERO
    val deploy = PendingDeploy(key, me, form.title.trim(), argPieces(plan.args), fund, form.adCid, launchesAtOnce(form), System.currentTimeMillis())
    val end = deployOnce(deploy, RpcDeployNode(rpc, lookup), deployFile(context), { node.publish(me, plan) }, { it, made -> keepVoting(context, it, made) })
    val contract = when (end) {
        is DeployEnd.Failed -> return@withContext PublishOutcome(null, end.message)
        is DeployEnd.Made -> end.contract
    }
    if (!launchesAtOnce(form)) return@withContext PublishOutcome(contract, null)
    status(t(R.string.voting_launching))
    val launched = runCatching {
        val voting = OracleVotingNode(rpc).voting(contract, me)
        // The form's rewards fund too: the contract keeps it only with an owner fee.
        val amount = maxOf(plan.launchAmount - voting.balance, launchAmount(voting))
        val cost = node.plan(VotingAction.Launch, me, voting, amount)
        waitForBlock(lookup, node.send(VotingAction.Launch, me, voting, amount, cost))
    }
    (launched.exceptionOrNull() as? SendFailure)?.takeIf { it.maySend }?.let {
        return@withContext PublishOutcome(contract, t(R.string.voting_published_launch_unsure, it.message.orEmpty()))
    }
    val error = launched.fold(
        onSuccess = { block -> if (block == null) NOT_SENT else block.error?.let { t(R.string.voting_contract_refused_it_lower, it) } },
        onFailure = { it.message ?: t(R.string.voting_node_refused_it_lower) },
    )
    if (error == null) runCatching { VotingFunds.remove(context, contract) }
    PublishOutcome(contract, error?.let { notLaunchedText(it) })
}

private fun notLaunchedText(reason: String) = t(R.string.voting_published_not_launched, reason.trimEnd('.'), t(R.string.voting_launch_from_its_page))

private fun deployFile(context: Context) = DeployFile(File(NodeSettings.nodeDir(context), "voting_deploys.json"))

/** Keeps the voting [contract] that [deploy] made: in the ad's draft, if one is still there, and its rewards fund. */
private fun keepVoting(context: Context, deploy: PendingDeploy, contract: String) {
    if (deploy.adCid.isNotEmpty()) {
        val store = adStore(context)
        store.list().firstOrNull { it.id == deploy.key }?.let { store.save(it.copy(cid = deploy.adCid, contract = contract)) }
    }
    if (deploy.fund.signum() > 0) VotingFunds.save(context, contract, deploy.fund)
    // Its answer lost, it was found here: the same question published later is another voting, not this one again.
    runCatching { NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context)).settleDeploys(deploy.from) }
}

/** A publication: its step while it runs ([status]), then its [outcome]. */
class Publication {
    var status by mutableStateOf("")
    var outcome by mutableStateOf<PublishOutcome?>(null)
}

/** The publications under way, by key ([NEW_VOTING], or an ad's draft), in a scope that outlives their screens. Used on the main thread. */
object Publications {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val all = mutableStateMapOf<String, Publication>()

    fun of(key: String): Publication? = all[key]

    /** The ended ones of the ads, by draft: their outcome is still to be said. */
    fun endedAds(): Map<String, PublishOutcome> =
        all.entries.mapNotNull { (key, run) -> run.outcome?.takeIf { key != NEW_VOTING }?.let { key to it } }.toMap()

    /** Forgets an ended one, once its outcome was shown. */
    fun seen(key: String) {
        if (all[key]?.outcome != null) all.remove(key)
    }

    /** Runs [publish] for [key], unless one runs already. */
    fun start(key: String, first: String, publish: suspend ((String) -> Unit) -> PublishOutcome) {
        if (all[key]?.let { it.outcome == null } == true) return
        val run = Publication().also { it.status = first }
        all[key] = run
        scope.launch {
            run.outcome = runCatching { publish { run.status = it } }.getOrElse { PublishOutcome(null, it.message.toString()) }
        }
    }

    /**
     * Follows the deploys the app was stopped in the middle of. Their launch is left to the person, on the voting's page
     * or in My ads: it sends coins, and asks for the phone's lock there.
     */
    fun resume(context: Context) {
        val app = context.applicationContext
        // Those under way now may end while the file is read: they are not followed a second time.
        val running = all.filterValues { it.outcome == null }.keys.toSet()
        scope.launch {
            withContext(Dispatchers.IO) { deployFile(app).all() }.filter { it.key !in running }.forEach { deploy ->
                start(deploy.key, t(if (deploy.adCid.isEmpty()) R.string.voting_publishing else R.string.ads_publishing_review_voting)) {
                    withContext(Dispatchers.IO) {
                        val node = RpcDeployNode(NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(app)), NodeTxLookup(app))
                        when (val end = endDeploy(deploy, node, deployFile(app), { it, made -> keepVoting(app, it, made) })) {
                            is DeployEnd.Failed -> PublishOutcome(null, end.message)
                            is DeployEnd.Made -> resumedOutcome(deploy, end.contract)
                        }
                    }
                }
            }
        }
    }
}

/** What is said of a deploy found again: not launched, when its launch was to follow. */
fun resumedOutcome(deploy: PendingDeploy, contract: String): PublishOutcome = PublishOutcome(
    contract,
    when {
        !deploy.launches -> null
        deploy.adCid.isNotEmpty() -> t(R.string.voting_published_not_launched, t(R.string.voting_app_stopped), t(R.string.ads_start_from_my_ads))
        else -> notLaunchedText(t(R.string.voting_app_stopped))
    },
)
