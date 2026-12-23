package io.github.truongfelix.idenanode

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.net.ConnectException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.Collections
import kotlin.concurrent.thread

class TxSendTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val me = "0x" + "a1".repeat(20)
    private val you = "0x" + "b2".repeat(20)
    private val payment = JSONObject().put("type", SEND_TX).put("from", me).put("to", you).put("amount", "12.50")

    /** A transaction as bcn_pendingTransactions gives it. */
    private fun tx(hash: String, nonce: Long, amount: String = "12.5", epoch: Int = 200, to: String? = you, type: String = "send", payload: String = "0x") =
        JSONObject().put("hash", hash).put("type", type).put("from", me).put("to", to ?: JSONObject.NULL).put("amount", amount)
            .put("nonce", nonce).put("epoch", epoch).put("payload", payload)

    @Test
    fun onlyTheNodesErrorIsARefusal() {
        assertEquals(SendOutcome.Refused, sendOutcome(RpcError("insufficient funds"), written = true))
        // Never connected: surely not sent.
        assertEquals(SendOutcome.NotSent, sendOutcome(ConnectException("Connection refused"), written = false))
        assertEquals(SendOutcome.NotSent, sendOutcome(SocketTimeoutException("failed to connect"), written = false))
        // The request was written: whatever is lost after, the node may have taken it.
        assertEquals(SendOutcome.Unknown, sendOutcome(SocketTimeoutException("Read timed out"), written = true))
        assertEquals(SendOutcome.Unknown, sendOutcome(SocketException("Connection reset"), written = true))
        assertEquals(SendOutcome.Unknown, sendOutcome(IOException("unexpected end of stream"), written = true))
        assertEquals(SendOutcome.Unknown, sendOutcome(org.json.JSONException("End of input"), written = true))
    }

    @Test
    fun theTextSaysRefusedOnlyOfARefusal() {
        val refused = { reason: String -> "The node refused: $reason" }
        assertEquals("The node refused: insufficient funds", sendFailureText(RpcError("insufficient funds"), refused))
        assertEquals("No answer from the node: not sent.", sendFailureText(SendNotMade(), refused))
        assertEquals("No answer from the node: not sent.", sendFailureText(SocketTimeoutException("timeout"), refused))
        assertEquals(
            "The node did not confirm: it may have been sent. Check your transactions in Wallet before trying again.",
            sendFailureText(SendUnsure(), refused),
        )
        assertEquals("The node did not confirm: it may have been sent.", sendFailureText(SendUnsure(listed = false), refused))
        // A read before the send that dropped is no refusal either, as Java's client says it and as Android's.
        for (lost in listOf(SocketException("Connection reset"), java.net.ProtocolException("unexpected end of stream"),
            IOException("unexpected end of stream on Connection{127.0.0.1:9009}"), java.io.EOFException(), org.json.JSONException("End of input"))) {
            assertEquals("No answer from the node: not sent.", sendFailureText(lost, refused))
        }
        // The node's own words are its refusal, whatever they are; and the app's reasons stay.
        assertEquals("The node refused: unexpected end of stream", sendFailureText(RpcError("unexpected end of stream"), refused))
        assertEquals("The node refused: not enough iDNA", sendFailureText(IOException("not enough iDNA"), refused))
        assertFalse(SendNotMade().maySend)
        assertTrue(SendUnsure().maySend)
    }

    private fun matchSent(txs: List<JSONObject>, trace: SendTrace, mark: SendMark, known: Set<String>): JSONObject? =
        SendSeal().let { matchSent(txs, trace.from, UnsureSend.of(trace, mark, 0, it), known, it) }

    @Test
    fun aTransactionIsKnownAgainByWhatItDoesAndItsNonce() {
        val trace = txTrace(payment)
        val mark = SendMark(200, 7)
        val sent = tx("0xAA", 8)
        assertSame(sent, matchSent(listOf(tx("0x01", 9, amount = "1"), sent), trace, mark, emptySet()))
        // The same payment made before, another receiver, no receiver, another kind, another comment.
        assertNull(matchSent(listOf(tx("0x02", 7), tx("0x03", 8, to = me), tx("0x04", 8, to = null), tx("0x05", 8, type = "burn")), trace, mark, emptySet()))
        val withComment = txTrace(JSONObject(payment.toString()).put("payload", "0xBEEF"))
        assertNull(matchSent(listOf(sent), withComment, mark, emptySet()))
        assertEquals("0x06", matchSent(listOf(tx("0x06", 8, payload = "0xbeef")), withComment, mark, emptySet())?.getString("hash"))
        // Nonces start again at each epoch.
        assertEquals("0x07", matchSent(listOf(tx("0x07", 1, epoch = 201)), trace, mark, emptySet())?.getString("hash"))
        assertNull(matchSent(listOf(tx("0x08", 9, epoch = 199)), trace, mark, emptySet()))
        // The epoch changes once at most under a request: another one, epochs later, is a later payment.
        assertNull(matchSent(listOf(tx("0x09", 9, epoch = 202)), trace, mark, emptySet()))
        // One the node confirmed for another send.
        assertNull(matchSent(listOf(sent), trace, mark, setOf("0xaa")))
    }

    @Test
    fun theSameActionHasTheSameKey() {
        assertEquals(txTrace(payment).key, txTrace(JSONObject(payment.toString()).put("amount", "12.5")).key)
        assertNotEquals(txTrace(payment).key, txTrace(JSONObject(payment.toString()).put("amount", "12.6")).key)
        val call = secretVoteParams(me, you, "0xc0de", BigDecimal.ONE, BigDecimal("0.2"))
        val later = secretVoteParams(me, you, "0xc0de", BigDecimal.ONE, BigDecimal("0.3"))
        assertEquals(callTrace(call).key, callTrace(later).key)
        assertEquals(listOf("73656e64566f746550726f6f66", "c0de"), callTrace(call).pieces)
        // Two likes are two actions; a call to the profiles contract is one whatever extra amount it sends.
        assertNotEquals(sendKey(SocialPosting.like(LIKED)), sendKey(SocialPosting.like(LIKED + 1)))
        val profile = SocialCall("trust", "{}", "0", PROFILE_CONTRACT)
        assertEquals(sendKey(profile), sendKey(profile.copy(amount = "3")))
        assertNotEquals(sendKey(SocialCall("sendTip", "{}", "1")), sendKey(SocialCall("sendTip", "{}", "2")))
        // A uint64 is little endian in the payload.
        assertEquals(listOf("0201000000000000"), argPieces(JSONArray().put(contractArg(0, "uint64", "258"))))
    }

    /** A node whose answers to a send are [writes] in turn, with the transactions it [lists]. */
    private inner class FakeNode(vararg writes: Any) : SendNode {
        private val answers = writes.toMutableList()
        var lists: () -> List<JSONObject> = { emptyList() }
        var written = 0
        var isSynced = true
        var peerCount = 5
        var clock = 1_000_000L
        /** The phone's date. */
        var date = 1_790_000_000_000L

        fun <T> answer(value: Any?): T {
            if (value is Exception) throw value
            @Suppress("UNCHECKED_CAST")
            return value as T
        }

        override fun write(method: String, params: JSONArray): Any? {
            written++
            onWrite()
            return answer(answers.removeAt(0))
        }

        override fun mark(address: String) = SendMark(200, 7)
        override fun recent(address: String, since: SendMark) = lists()
        override fun synced() = isSynced
        override fun peers() = peerCount
        var onWrite: () -> Unit = {}
        var sender = TxSender(this, SendMemory(), { clock }, { date }) { clock += it }

        /** The app started again: only [dir] stays, and what is given of the clock. */
        fun restart(dir: File, at: Long = clock) {
            clock = at
            sender = TxSender(this, SendMemory(dir), { clock }, { date }) { clock += it }
        }
        fun pay(): SentTx = sender.send("dna_sendTransaction", JSONArray().put(payment)) { txTrace(payment) }
    }

    private inline fun <reified E : Throwable> failsWith(block: () -> Unit): E {
        try {
            block()
        } catch (e: Throwable) {
            if (e is E) return e
            throw e
        }
        fail("expected ${E::class.java.simpleName}")
        throw IllegalStateException()
    }

    @Test
    fun aRefusalMayBeTriedAgainAtOnce() {
        val node = FakeNode(RpcError("insufficient funds"), "0xAA")
        assertEquals("insufficient funds", failsWith<RpcError> { node.pay() }.message)
        assertEquals("0xAA", node.pay().hash)
        // And the same payment on purpose, once more.
        assertEquals(2, node.written)
    }

    @Test
    fun aRequestNeverWrittenMayBeTriedAgainAtOnce() {
        val node = FakeNode(SendNotMade(), "0xAA")
        failsWith<SendNotMade> { node.pay() }
        assertEquals("0xAA", node.pay().hash)
    }

    @Test
    fun aLostAnswerIsASuccessOnceTheNodeListsTheTransaction() {
        val node = FakeNode(SendUnsure(), "0xBB")
        var reads = 0
        node.lists = {
            reads++
            when (reads) {
                1 -> emptyList()
                2 -> throw ConnectException("Connection refused")
                else -> listOf(tx("0xAA", 8))
            }
        }
        val sent = node.pay()
        assertEquals("0xAA", sent.hash)
        assertEquals("send", sent.found?.getString("type"))
        assertEquals(1, node.written)
        // Settled: a second payment on purpose goes.
        assertEquals("0xBB", node.pay().hash)
    }

    @Test
    fun anUnknownSendIsNotSentAgainAtOnce() {
        val node = FakeNode(SendUnsure(), "0xBB")
        val asked = node.clock
        failsWith<SendUnsure> { node.pay() }
        assertTrue(node.clock - asked >= TxSender.SEARCH_MS)
        val held = failsWith<SendHeld> { node.pay() }
        assertEquals("The first try may still go through, so nothing was sent again. Wait a few minutes.", held.message)
        // Another payment is not held.
        assertEquals(1, node.written)
        node.clock = asked + TxSender.HOLD_MS - 1
        failsWith<SendHeld> { node.pay() }
        node.clock = asked + TxSender.HOLD_MS
        // A node that syncs may hold the first without listing it.
        node.isSynced = false
        val syncing = failsWith<SendHeld> { node.pay() }
        assertEquals("The first try may still go through, so nothing was sent again. Wait until the node is synced, then try again.", syncing.message)
        node.peerCount = 0
        assertEquals(HeldFor.Peers, failsWith<SendHeld> { node.pay() }.waits)
        node.isSynced = true
        assertEquals("0xBB", node.pay().hash)
        assertEquals(2, node.written)
    }

    @Test
    fun aSecondTapWhileTheFirstIsSentSendsNothing() {
        val node = FakeNode(SendUnsure(), "0xBB")
        var second: Throwable? = null
        node.lists = {
            if (second == null) second = runCatching { node.pay() }.exceptionOrNull()
            listOf(tx("0xAA", 8))
        }
        assertEquals("0xAA", node.pay().hash)
        assertTrue(second is SendHeld)
        assertEquals(1, node.written)
    }

    @Test
    fun aRetryFindsTheFirst() {
        val node = FakeNode(SendUnsure(), "0xBB")
        failsWith<SendUnsure> { node.pay() }
        node.lists = { listOf(tx("0xAA", 8)) }
        assertEquals("0xAA", failsWith<SendRepeated> { node.pay() }.hash)
        assertEquals(1, node.written)
        // Told: the next one is wanted.
        assertEquals("0xBB", node.pay().hash)
    }

    @Test
    fun aFirstTryOfLongAgoIsSaidWithItsDate() {
        for (later in listOf(TxSender.SAME_MS, -1L)) {
            val node = FakeNode(SendUnsure(), "0xBB")
            node.restart(folder.root)
            failsWith<SendUnsure> { node.pay() }
            node.lists = { listOf(tx("0xAA", 8)) }
            node.restart(folder.root)
            node.date += later
            val repeated = failsWith<SendRepeated> { node.pay() }
            assertEquals(1_790_000_000_000L, repeated.since)
            assertTrue(repeated.message!!, "2026" in repeated.message!! && "nothing was sent now" in repeated.message!!)
            // Said once: the same payment is then sent.
            assertEquals("0xBB", node.pay().hash)
        }
        val soon = FakeNode(SendUnsure())
        failsWith<SendUnsure> { soon.pay() }
        soon.lists = { listOf(tx("0xAA", 8)) }
        soon.date += TxSender.SAME_MS - 1
        assertNull(failsWith<SendRepeated> { soon.pay() }.since)
    }

    @Test
    fun aSendKeptWithoutItsDateIsStillHeld() {
        val file = File(folder.root, "$me.json")
        val node = FakeNode(SendUnsure(), "0xBB")
        node.restart(folder.root)
        failsWith<SendUnsure> { node.pay() }
        val json = JSONObject(file.readText())
        json.getJSONArray("unsure").getJSONObject(0).remove("date")
        file.writeText(json.toString())
        node.restart(folder.root)
        failsWith<SendHeld> { node.pay() }
        node.lists = { listOf(tx("0xAA", 8)) }
        assertNull(failsWith<SendRepeated> { node.pay() }.since)
    }

    @Test
    fun anInvitationNeverSentIsNotTakenForALaterOne() {
        val node = FakeNode(SendUnsure())
        node.restart(folder.root)
        failsWith<SendUnsure> { node.sender.send("dna_sendInvite", JSONArray()) { SendTrace("$me:invite", me, "invite") } }
        val found = ArrayList<String>()
        val look = { node.sender.foundSince(me, "invite") { _, tx -> found += tx.getString("hash") } }
        // Kept while it may still go: too early, then a node that syncs.
        look()
        node.clock += TxSender.HOLD_MS
        node.isSynced = false
        look()
        assertEquals(1, folder.root.list()!!.size)
        node.isSynced = true
        look()
        assertEquals(0, folder.root.list()!!.size)
        // One made with another app later is not said to have lost its code.
        node.lists = { listOf(tx("0xE9", 9, type = "invite")) }
        look()
        assertTrue(found.isEmpty())
    }

    @Test
    fun whatASendNeedsFirstIsNotPaidForASendThatWouldNotGo() {
        val node = FakeNode(SendUnsure(), "0xBB")
        val first = { node.sender.firstTry { txTrace(payment) } }
        assertNull(first())
        failsWith<SendUnsure> { node.pay() }
        failsWith<SendHeld> { first() }
        node.lists = { listOf(tx("0xAA", 8)) }
        // Asked, not told yet: the send still says it, and sends nothing.
        assertEquals("0xAA", first())
        assertEquals("0xAA", failsWith<SendRepeated> { node.pay() }.hash)
        assertEquals(1, node.written)
        assertNull(first())
    }

    @Test
    fun anAppStoppedDuringTheSendKnowsItAgain() {
        val dir = folder.root
        val node = FakeNode(IllegalStateException("stopped"), "0xBB")
        node.restart(dir)
        // Kept when the request goes out, not once its answer is lost.
        node.onWrite = { assertEquals(listOf("$me.json"), dir.list()!!.toList()) }
        failsWith<IllegalStateException> { node.pay() }
        node.restart(dir)
        failsWith<SendHeld> { node.pay() }
        node.restart(dir)
        node.lists = { listOf(tx("0xAA", 8)) }
        assertEquals("0xAA", failsWith<SendRepeated> { node.pay() }.hash)
        assertEquals(1, node.written)
        // Settled: nothing is left of it.
        assertEquals(0, dir.list()!!.size)
        node.restart(dir)
        assertEquals("0xBB", node.pay().hash)
    }

    @Test
    fun theWaitIsNeverShorterAfterTheAppOrThePhoneStartsAgain() {
        val dir = folder.root
        val node = FakeNode(SendUnsure(), "0xBB")
        node.restart(dir)
        failsWith<SendUnsure> { node.pay() }
        val lost = node.clock - TxSender.SEARCH_MS
        node.restart(dir, at = lost + TxSender.HOLD_MS - 1)
        failsWith<SendHeld> { node.pay() }
        // The phone started again: its clock too. The wait counts from there, and ends.
        node.restart(dir, at = 1_000)
        failsWith<SendHeld> { node.pay() }
        node.restart(dir, at = TxSender.HOLD_MS - 1)
        failsWith<SendHeld> { node.pay() }
        node.restart(dir, at = TxSender.HOLD_MS)
        assertEquals("0xBB", node.pay().hash)
        assertEquals(0, dir.list()!!.size)
    }

    @Test
    fun aSendWithAClearOutcomeLeavesNoFile() {
        val dir = folder.root
        val node = FakeNode("0xAA", RpcError("insufficient funds"), SendNotMade())
        node.restart(dir)
        node.pay()
        failsWith<RpcError> { node.pay() }
        failsWith<SendNotMade> { node.pay() }
        assertEquals(0, dir.list()!!.size)
    }

    @Test
    fun theFileSaysNothingOfAMessage() {
        val dir = folder.root
        val node = FakeNode(SendUnsure())
        node.restart(dir)
        val text = "meet me at noon"
        val call = SocialPosting.message(text)
        val params = JSONArray().put(JSONObject().put("from", me).put("contract", call.contract).put("method", call.method).put("amount", call.amount).put("args", callArgList(call)))
        val send = { node.sender.send("contract_call", params) { callTrace(params, "message:private:[$you]:$text") } }
        failsWith<SendUnsure> { send() }
        val kept = File(dir, "$me.json").readText()
        for (secret in listOf(text, utf8Hex(text).drop(2), you, you.drop(2), "message:")) assertFalse(secret, secret in kept)
        // And yet it is known again.
        val payload = bytesToHex(ProtoWriter().string(1, call.method).string(2, text).toByteArray())
        node.lists = { listOf(tx("0xAA", 8, amount = call.amount, to = call.contract, type = "callContract", payload = payload)) }
        node.restart(dir)
        assertEquals("0xAA", failsWith<SendRepeated> { send() }.hash)
    }

    @Test
    fun aFileThatCannotBeReadOrWrittenStopsNoSend() {
        val dir = folder.root
        val file = File(dir, "$me.json")
        for (text in listOf("", "{", "[]", "{\"salt\":\"00\",\"unsure\":[],\"confirmed\":[]}", "{\"salt\":\"${"00".repeat(32)}\",\"unsure\":[1,{}],\"confirmed\":[]}")) {
            file.writeText(text)
            val node = FakeNode(SendUnsure())
            node.restart(dir)
            failsWith<SendUnsure> { node.pay() }
            // The new one is kept in its place.
            node.restart(dir)
            failsWith<SendHeld> { node.pay() }
        }
        // No folder can be made there, as on a full phone: sent, and still not twice while the app runs.
        val node = FakeNode(SendUnsure(), "0xBB")
        node.restart(File(file, "sends"))
        failsWith<SendUnsure> { node.pay() }
        failsWith<SendHeld> { node.pay() }
        assertEquals(1, node.written)
    }

    @Test
    fun aConfirmedSendIsNotTakenForAnUnknownOneAfterARestart() {
        val dir = folder.root
        val node = FakeNode(SendUnsure(), "0xB1")
        node.restart(dir)
        // Mining on, then off: the node lists both the same way.
        fun mining(on: Boolean) = node.sender.send("mining", JSONArray()) { SendTrace("$me:$on", me, "online") }
        failsWith<SendUnsure> { mining(true) }
        assertEquals("0xB1", mining(false).hash)
        node.lists = { listOf(tx("0xB1", 8, type = "online")) }
        node.restart(dir)
        failsWith<SendHeld> { mining(true) }
    }

    @Test
    fun aPayloadIsReadFieldByField() {
        val payload = bytesToHex(ProtoWriter().string(1, "ab").varint(3, 300).bytes(2, byteArrayOf(1, 2)).toByteArray())
        assertEquals(listOf(payload.drop(2), "6162", "0102"), payloadParts(payload))
        // Not a message (a comment), cut, or empty.
        assertEquals(listOf("ff"), payloadParts("0xFF"))
        assertEquals(listOf("0a05ab"), payloadParts("0x0a05ab"))
        assertEquals(listOf("0affffffffffffffff7f"), payloadParts("0x0affffffffffffffff7f"))
        assertEquals(listOf(""), payloadParts("0x"))
    }

    @Test
    fun anAnswerWithoutAHashIsUnknown() {
        failsWith<SendUnsure> { FakeNode("").pay() }
        assertEquals("0xCC", FakeNode(JSONObject().put("hash", "0xCC")).pay().hash)
    }

    /**
     * The app's client against a node on a socket: it answers the reads and, for the transaction, does [onSend] (the
     * answer's body, or null to drop the connection). Gives the methods asked, in order.
     */
    private fun withNode(listed: String, onSend: () -> String?, epoch: () -> Int = { 200 }, test: (NodeRpc) -> Unit): List<String> =
        withNode({ listed }, onSend, epoch, test)

    private fun withNode(listed: () -> String, onSend: () -> String?, epoch: () -> Int = { 200 }, test: (NodeRpc) -> Unit): List<String> {
        val methods = Collections.synchronizedList(ArrayList<String>())
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true) {
                while (true) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: break
                    socket.use {
                        val input = it.getInputStream().buffered()
                        var length = 0
                        while (true) {
                            val line = generateSequence { input.read().takeIf { b -> b >= 0 && b != '\n'.code } }.map { b -> b.toChar() }.joinToString("").trim()
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length", ignoreCase = true)) length = line.substringAfter(":").trim().toInt()
                        }
                        val body = ByteArray(length)
                        var read = 0
                        while (read < length) read += input.read(body, read, length - read)
                        val request = JSONObject(String(body))
                        val method = request.getString("method")
                        methods += method
                        val answer = when (method) {
                            "dna_epoch" -> """{"result":{"epoch":${epoch()}}}"""
                            "dna_getCoinbaseAddr" -> """{"result":"$me"}"""
                            "bcn_syncing" -> """{"result":{"syncing":false}}"""
                            "dna_getBalance" -> """{"result":{"nonce":7,"mempoolNonce":7}}"""
                            "bcn_pendingTransactions" -> """{"result":{"transactions":${listed()}}}"""
                            "bcn_transactions" -> inBlocks(request.getJSONArray("params").getJSONObject(0).optString("token"))
                            "dna_sendTransaction", "dna_sendInvite", "flip_delete" -> onSend()
                            else -> """{"error":{"message":"unexpected $method"}}"""
                        } ?: return@use
                        val bytes = answer.toByteArray()
                        it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray() + bytes)
                    }
                }
            }
            test(NodeRpc(server.localPort) { "key" })
        }
        return methods
    }

    /** The node's answer to bcn_transactions, for the page of a token (empty: the first). */
    private var inBlocks: (String) -> String = { """{"result":{"transactions":null}}""" }

    @Test
    fun aLostPaymentIsFoundBehindManyOthers() {
        val pages = Collections.synchronizedList(ArrayList<String>())
        inBlocks = { token ->
            pages += token
            when (token) {
                "" -> """{"result":{"transactions":[${tx("0xF9", 30, amount = "1")}],"token":"0x02"}}"""
                "0x02" -> """{"result":{"transactions":[${tx("0xF8", 9, amount = "1")},${tx("0xF7", 8, amount = "35.5")}],"token":"0x03"}}"""
                // Reaches what was there before the payment: the last page read.
                "0x03" -> """{"result":{"transactions":[${tx("0xF6", 7, amount = "35.5")}],"token":"0x04"}}"""
                else -> error("read too far")
            }
        }
        withNode("null", onSend = { null }) { assertEquals("0xF7", it.pay("35.5")) }
        assertEquals(listOf("", "0x02", "0x03"), pages)
    }

    @Test
    fun aMessageMeantAgainLongAfterDoesNotCountAsSent() {
        val call = SocialPosting.message("good morning, again")
        val payload = bytesToHex(ProtoWriter().string(1, call.method).string(2, "good morning, again").toByteArray())
        val trace = callTrace(JSONArray().put(JSONObject().put("from", me).put("contract", call.contract).put("method", call.method)
            .put("amount", call.amount).put("args", callArgList(call))), sendKey(call))
        val now = System.nanoTime() / 1_000_000
        SendMemory.shared.keep(me, UnsureSend.of(trace, SendMark(200, 7), now, SendMemory.shared.seal(me), 1_700_000_000_000L), now)
        withNode("[${tx("0xC9", 8, amount = call.amount, to = call.contract, type = "callContract", payload = payload)}]", onSend = { null }) {
            var first = false
            assertEquals(1_700_000_000_000L, failsWith<SendRepeated> { SocialPosting(it).sendOnce(me, call, BigDecimal.ONE, null) { first = true } }.since)
            assertFalse(first)
        }
    }

    /** A payment no other test makes, listed with a hash of its own: the client's memory is shared. */
    private fun NodeRpc.pay(amount: String) = sendTx(SEND_TX, me, you, BigDecimal(amount))

    @Test
    fun theClientWritesALostPaymentOnceAndFindsIt() {
        val methods = withNode("[${tx("0xAA", 8, amount = "31.5")}]", onSend = { null }) { assertEquals("0xAA", it.pay("31.5")) }
        assertEquals(1, methods.count { it == "dna_sendTransaction" })
    }

    @Test
    fun theClientTellsARefusalFromNoConnection() {
        withNode("null", onSend = { """{"error":{"message":"insufficient funds"}}""" }) {
            assertEquals("insufficient funds", failsWith<RpcError> { it.pay("32.5") }.message)
        }
        val closed = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        failsWith<SendNotMade> { NodeRpc(closed) { "key" }.pay("33.5") }
    }

    @Test
    fun theMarkIsOfOneEpoch() {
        // The epoch changes between the two reads, the nonces with it: the same payment of the last epoch is not this one.
        val epochs = ArrayDeque(listOf(199, 200, 200, 200))
        val old = tx("0xD0", 5, amount = "34.5", epoch = 199)
        withNode({ "[$old,${tx("0xD1", 8, amount = "34.5")}]" }, onSend = { null }, epoch = { epochs.removeFirstOrNull() ?: 200 }) {
            assertEquals("0xD1", it.pay("34.5"))
        }
        assertTrue(epochs.isEmpty())
    }

    /** The client's memory holds [trace], whose answer was lost just now. */
    private fun keepShared(trace: SendTrace) {
        val now = System.nanoTime() / 1_000_000
        SendMemory.shared.keep(me, UnsureSend.of(trace, SendMark(200, 7), now, SendMemory.shared.seal(me)), now)
    }

    @Test
    fun anInvitationFoundLaterIsListedOnce() {
        // To a new key (its code is lost), and to an address.
        keepShared(SendTrace("$me:dna_sendInvite:code", me, "invite"))
        val other = "0x" + "c3".repeat(20)
        keepShared(SendTrace("$me:dna_sendInvite:$other", me, "invite", other))
        val found = ArrayList<Pair<SentInviteTx, Int>>()
        var list = "[]"
        val methods = withNode({ list }, onSend = { null }) {
            it.foundInvites(me) { tx, epoch -> found += tx to epoch }
            assertTrue(found.isEmpty())
            list = "[${tx("0xE2", 9, amount = "0", type = "invite", to = other)},${tx("0xE1", 8, amount = "0", type = "invite")}]"
            // One that could not be kept is found again.
            assertEquals("full", failsWith<IOException> { it.foundInvites(me) { _, _ -> throw IOException("full") } }.message)
            it.foundInvites(me) { tx, epoch -> found += tx to epoch }
            it.foundInvites(me) { tx, epoch -> found += tx to epoch }
        }
        assertEquals(listOf(SentInviteTx("0xe2", other, null) to 200, SentInviteTx("0xe1", you, null, codeLost = true) to 200), found)
        assertFalse("dna_sendInvite" in methods)
    }

    @Test
    fun aFlipDeletedWithoutAnAnswerIsLookedFor() {
        val cid = "bafkreihdwdcefgh4dqkjv67uzcmw7ojee6xedzdetojuzjevtenxquvyku"
        val payload = bytesToHex(deleteFlipPayload(cid))
        val deleted = tx("0xF1", 8, amount = "0", to = null, type = "deleteFlip", payload = payload)
        val methods = withNode("[$deleted]", onSend = { null }) { assertEquals("0xF1", it.deleteFlip(cid)) }
        assertEquals(1, methods.count { it == "flip_delete" })
    }

    @Test
    fun aPostFoundAtTheSecondTryIsSent() {
        val call = SocialPosting.post("hello")
        val payload = bytesToHex(ProtoWriter().string(1, call.method).string(2, "hello").toByteArray())
        val post = tx("0xC1", 8, amount = "0", to = SOCIAL_CONTRACT, type = "callContract", payload = payload)
        val params = JSONArray().put(JSONObject().put("from", me).put("contract", call.contract).put("method", call.method).put("amount", call.amount).put("args", callArgList(call)))
        keepShared(callTrace(params, sendKey(call)))
        var first: String? = null
        val methods = withNode("[$post]", onSend = { null }) { rpc ->
            assertEquals("0xC1", SocialPosting(rpc).sendOnce(me, call, BigDecimal.ONE, null) { first = it.message })
        }
        assertEquals("The first try was sent after all (0xC1…). Nothing was sent again.", first)
        assertFalse("contract_call" in methods)
    }

    @Test
    fun aVoteForAnotherOptionIsTheSameVote() {
        val contract = "0x" + "d4".repeat(20)
        fun plan(hash: String) = VotePlan(me, contract, 1, "0x01", hash, 10, BigDecimal.ONE, BigDecimal("0.1"), BigDecimal("0.2"))
        fun payload(hash: String) = bytesToHex(ProtoWriter().string(1, "sendVoteProof").bytes(2, hexToBytes(hash)).toByteArray())
        val first = callTrace(secretVoteParams(me, contract, "0xaaaa", BigDecimal.ONE, null), "$contract:sendVoteProof")
        fun vote(hash: String) = tx(hash, 8, amount = "1", to = contract, type = "callContract", payload = payload("0xaaaa"))
        var list = "[]"
        val methods = withNode({ list }, onSend = { null }) {
            keepShared(first)
            // Unknown: the other option waits as well, and neither vote goes to the node.
            failsWith<SendHeld> { OracleVotingNode(it).send(plan("0xbbbb")) }
            list = "[${vote("0xF2")}]"
            failsWith<OtherVoteSent> { OracleVotingNode(it).send(plan("0xbbbb")) }
            keepShared(first)
            list = "[${vote("0xF3")}]"
            assertEquals("0xF3", OracleVotingNode(it).send(plan("0xaaaa")))
        }
        assertFalse("contract_call" in methods)
    }

    @Test
    fun anInvitationFoundAtTheSecondTryShowsItsLostCode() {
        val key = SendTrace("${me.lowercase()}:dna_sendInvite:" + JSONObject().put("amount", "0"), me, "invite")
        keepShared(key)
        val methods = withNode("[${tx("0xD2", 8, amount = "0", type = "invite")}]", onSend = { null }) {
            assertEquals(SentInviteTx("0xd2", you, null, codeLost = true), it.sendInvite(null))
        }
        assertFalse("dna_sendInvite" in methods)
    }

    @Test
    fun aVotingsLaunchIsOneWhateverItsAmount() {
        val launch = { amount: String -> callTrace(callParams(me, you, "startVoting", BigDecimal(amount), null), "$you:startVoting").key }
        assertEquals(launch("10"), launch("10.1"))
    }

    private companion object {
        /** A post id of contract v7. */
        const val LIKED = 1L shl 40
    }
}
