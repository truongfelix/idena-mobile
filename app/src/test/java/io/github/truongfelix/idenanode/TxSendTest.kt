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
import org.junit.Test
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
        var clock = 1_000_000L

        fun <T> answer(value: Any?): T {
            if (value is Exception) throw value
            @Suppress("UNCHECKED_CAST")
            return value as T
        }

        override fun write(method: String, params: JSONArray): Any? {
            written++
            return answer(answers.removeAt(0))
        }

        override fun mark(address: String) = SendMark(200, 7)
        override fun recent(address: String) = lists()
        override fun synced() = isSynced
        val memory = SendMemory()
        val sender = TxSender(this, memory, { clock }) { clock += it }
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
        failsWith<SendHeld> { node.pay() }
        // Another payment is not held.
        assertEquals(1, node.written)
        node.clock = asked + TxSender.HOLD_MS - 1
        failsWith<SendHeld> { node.pay() }
        node.clock = asked + TxSender.HOLD_MS
        // A node that syncs may hold the first without listing it.
        node.isSynced = false
        failsWith<SendHeld> { node.pay() }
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
                        val method = JSONObject(String(body)).getString("method")
                        methods += method
                        val answer = when (method) {
                            "dna_epoch" -> """{"result":{"epoch":${epoch()}}}"""
                            "dna_getCoinbaseAddr" -> """{"result":"$me"}"""
                            "bcn_syncing" -> """{"result":{"syncing":false}}"""
                            "dna_getBalance" -> """{"result":{"nonce":7,"mempoolNonce":7}}"""
                            "bcn_pendingTransactions" -> """{"result":{"transactions":${listed()}}}"""
                            "bcn_transactions" -> """{"result":{"transactions":null}}"""
                            "dna_sendTransaction", "dna_sendInvite" -> onSend()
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

    @Test
    fun anInvitationFoundAtTheSecondTryShowsItsLostCode() {
        val key = SendTrace("${me.lowercase()}:dna_sendInvite:" + JSONObject().put("amount", "0"), me, "invite")
        SendMemory.shared.keep(SendMemory.Unsure(key, SendMark(200, 7), System.nanoTime() / 1_000_000))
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
