package io.github.truongfelix.idenanode

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.math.BigDecimal

class VotingPublishTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val deploy = PendingDeploy("ad-1", "0xme", "Best fruit?", listOf("aabb", "0100"), BigDecimal("40.5"), "bafy", true, 1_000)

    private class Keep : DeployKeep {
        val kept = LinkedHashMap<String, PendingDeploy>()
        var full = false
        override fun all() = kept.values.toList()
        override fun save(deploy: PendingDeploy) { if (full) throw IOException("no space") else kept[deploy.key] = deploy }
        override fun remove(key: String) { kept.remove(key) }
    }

    /** A node that has the transactions [txs] and the [blocks]; both may come later ([at] pauses). */
    private class Node(val txs: MutableList<String> = mutableListOf(), var block: InBlock? = InBlock(7, null), var up: Boolean = true) : DeployNode {
        var asked = 0
        override suspend fun block(hash: String): InBlock? = block
        override fun contract(hash: String): String? = if (asked++ == 0) throw IOException("restarting") else "0xc-$hash"
        override fun find(from: String, pieces: List<String>): String? = txs.firstOrNull()
        /** The voting in the state, whatever the node knows of its transaction; "?" for no answer. */
        var voting: String? = null
        override fun made(from: String, pieces: List<String>): String? {
            if (voting == "?") throw IOException("restarting")
            return voting
        }
        override fun synced(): Boolean = up
    }

    private var clock = 1_000L
    private val now: () -> Long = { clock }
    private val pause: suspend (Long) -> Unit = { clock += it }

    @Test
    fun theDeployIsKeptBeforeItIsSentAndForgottenOnceItsVotingIs() = runBlocking {
        val keep = Keep()
        val seen = mutableListOf<String>()
        val end = deployOnce(deploy, Node(), keep, {
            seen += "send, kept ${keep.kept["ad-1"]?.hash?.isEmpty()}"
            "0xh"
        }, { it, made -> seen += "made $made of ${it.hash}, kept ${keep.kept["ad-1"]?.hash}" }, now, pause)
        assertEquals(DeployEnd.Made("0xc-0xh"), end)
        assertEquals(listOf("send, kept true", "made 0xc-0xh of 0xh, kept 0xh"), seen)
        assertTrue(keep.kept.isEmpty())
    }

    @Test
    fun oneUnderWayIsNeverSentAgain() = runBlocking {
        val keep = Keep().apply { save(deploy) }
        var sent = 0
        val end = deployOnce(deploy.copy(sentAt = 2_000), Node(), keep, { sent++; "0xh" }, { _, _ -> }, now, pause)
        assertTrue("$end", end is DeployEnd.Failed && end.message.startsWith("An earlier publication"))
        assertEquals(0, sent)
        assertEquals(1_000L, keep.kept["ad-1"]?.sentAt)
    }

    @Test
    fun nothingIsSentThatCannotBeKept() = runBlocking {
        var sent = 0
        val end = deployOnce(deploy, Node(), Keep().apply { full = true }, { sent++; "0xh" }, { _, _ -> }, now, pause)
        assertEquals(DeployEnd.Failed("Not published: no space"), end)
        assertEquals(0, sent)
    }

    @Test
    fun aRefusedDeployCanBePublishedAgain() = runBlocking {
        val keep = Keep()
        val refused = deployOnce(deploy, Node(), keep, { throw RpcError("insufficient funds") }, { _, _ -> }, now, pause)
        assertEquals(DeployEnd.Failed("Not published: insufficient funds"), refused)
        assertTrue(keep.kept.isEmpty())
        val failed = deployOnce(deploy, Node(block = InBlock(7, "bad args")), keep, { "0xh" }, { _, _ -> }, now, pause)
        assertEquals(DeployEnd.Failed("The contract refused it: bad args."), failed)
        assertTrue(keep.kept.isEmpty())
    }

    @Test
    fun aLostAnswerIsLookedForByWhatWasSent() = runBlocking {
        val keep = Keep()
        val node = Node()
        var pauses = 0
        val end = deployOnce(deploy, node, keep, { throw SendUnsure() }, { _, _ -> }, now) {
            assertEquals("kept while it is looked for", if (pauses < 3) "" else "0xfound", keep.kept["ad-1"]?.hash)
            if (++pauses == 3) node.txs += "0xfound"
        }
        assertEquals(DeployEnd.Made("0xc-0xfound"), end)
        assertTrue(keep.kept.isEmpty())
    }

    @Test
    fun aDeployNeverSentIsGivenUpOnlyByASyncedNode() = runBlocking {
        val keep = Keep().apply { save(deploy) }
        val node = Node(up = false)
        val end = endDeploy(deploy, node, keep, { _, _ -> }, now) {
            clock += it
            if (clock > 1_000 + 3 * DEPLOY_SEARCH_MS) node.up = true
        }
        assertTrue(clock > 1_000 + 3 * DEPLOY_SEARCH_MS)
        assertTrue("$end", end is DeployEnd.Failed && end.message.startsWith("Not published: "))
        assertTrue(keep.kept.isEmpty())
    }

    @Test
    fun aDeployInABlockTheNodeSkippedIsNotSaidToBeUnsent() = runBlocking {
        // Without its hash, the voting then with it but without its transaction, and one without its receipt.
        for (kept in listOf(deploy, deploy.copy(hash = "0xh"))) {
            val keep = Keep().apply { save(kept) }
            val node = Node(block = null).apply { voting = "?" }
            var pauses = 0
            val end = endDeploy(kept, node, keep, { _, _ -> }, now) {
                clock += DEPLOY_SEARCH_MS
                if (++pauses == 3) node.voting = "0xc1"
            }
            assertEquals(DeployEnd.Made("0xc1"), end)
        }
        val node = object : DeployNode by Node() {
            override fun contract(hash: String): String? = null
            override fun made(from: String, pieces: List<String>) = "0xc1"
        }
        assertEquals(DeployEnd.Made("0xc1"), followDeploy(deploy.copy(hash = "0xh"), node, Keep(), now, pause))
    }

    @Test
    fun aVotingIsKnownInTheStateByItsAuthorItsQuestionAndItsStart() {
        val form = NewVotingForm(title = "Best fruit?", desc = "Pick one", options = listOf("Apple", "Pear"))
        val at = java.time.Instant.parse("2026-10-10T12:00:00Z")
        val pieces = argPieces(deployArgs(form, at))
        fun voting(contract: String, author: String = "0xME", fact: String = factHex(form), start: String = "2026-10-10T12:00:00Z") =
            JSONObject().put("contractAddress", contract).put("author", author).put("fact", fact).put("startTime", start)
        assertEquals("0xc4", findVoting(listOf(
            voting("0xc1", author = "0xother"),
            voting("0xc2", fact = factHex(form.copy(title = "Best vegetable?"))),
            voting("0xc3", start = "2026-10-10T12:00:01Z"),
            voting("0xC4"),
        ), "0xme", pieces))
        // The node's own time zone is the same time.
        assertEquals("0xc5", findVoting(listOf(voting("0xc5", start = "2026-10-10T14:00:00+02:00")), "0xme", pieces))
        assertNull(findVoting(emptyList(), "0xme", pieces))
    }

    @Test
    fun aVotingThatCannotBeKeptIsFollowedAgainLater() = runBlocking {
        val keep = Keep().apply { save(deploy.copy(hash = "0xh")) }
        val end = endDeploy(keep.kept.getValue("ad-1"), Node(), keep, { _, _ -> throw IOException("no space") }, now, pause)
        assertEquals(DeployEnd.Made("0xc-0xh"), end)
        assertEquals("0xh", keep.kept["ad-1"]?.hash)
    }

    @Test
    fun aDeployIsKnownByItsQuestionItsSettingsAndItsStart() {
        fun tx(type: String, payload: String) = JSONObject().put("type", type).put("hash", "0x$payload").put("payload", "0x$payload")
        val txs = listOf(tx("callContract", "aabb0100"), tx("deployContract", "aabb0200"), tx("deployContract", "02AABB000100"))
        assertEquals("0x02AABB000100", findDeploy(txs, deploy.pieces))
        assertNull(findDeploy(txs, listOf("aabb", "0300")))
        // Published again a second later, the same form is another voting.
        val form = NewVotingForm(title = "Best fruit?", desc = "Pick one", options = listOf("Apple", "Pear"))
        val at = java.time.Instant.parse("2026-10-10T12:00:00Z")
        val pieces = argPieces(deployArgs(form, at))
        assertFalse(pieces == argPieces(deployArgs(form, at.plusSeconds(1))))
        assertEquals("0x1", findDeploy(listOf(tx("deployContract", pieces.joinToString("ff")).put("hash", "0x1")), pieces))
    }

    @Test
    fun theDeploysAreReadBackFromTheirFile() {
        val file = File(folder.root, "voting_deploys.json")
        val keep = DeployFile(file)
        assertEquals(emptyList<PendingDeploy>(), keep.all())
        keep.save(deploy)
        keep.save(deploy.copy(key = NEW_VOTING, adCid = ""))
        keep.save(deploy.copy(hash = "0xh"))
        assertEquals(listOf(deploy.copy(key = NEW_VOTING, adCid = ""), deploy.copy(hash = "0xh")), DeployFile(file).all())
        keep.remove("ad-1")
        assertEquals(listOf(NEW_VOTING), keep.all().map { it.key })
        assertEquals(listOf(deploy), parsePendingDeploys(JSONArray(listOf(deploy.toJson(), JSONObject("""{"key": "x"}"""), 7)).toString()))
    }

    @Test
    fun aDeployFoundAgainLeavesItsLaunchToThePerson() {
        assertEquals(
            PublishOutcome("0xc", "Published, not launched (the app was stopped meanwhile). Start the review from My ads."),
            resumedOutcome(deploy, "0xc"),
        )
        assertEquals(
            PublishOutcome("0xc", "Published, not launched (the app was stopped meanwhile). Launch it from its page."),
            resumedOutcome(deploy.copy(adCid = ""), "0xc"),
        )
        assertEquals(PublishOutcome("0xc", null), resumedOutcome(deploy.copy(launches = false), "0xc"))
    }
}
