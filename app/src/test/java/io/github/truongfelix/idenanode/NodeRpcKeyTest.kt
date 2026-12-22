package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.ConnectException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

class NodeRpcKeyTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun server() = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))

    @Test
    fun withoutAKeyNothingConnects() {
        server().use { server ->
            server.soTimeout = 300
            val rpc = NodeRpc(server.localPort) { throw ConnectException("no node") }
            for (call in listOf<() -> Unit>({ rpc.call("bcn_syncing") }, { rpc.batch("dna_identity", listOf(org.json.JSONArray())) })) {
                try {
                    call()
                    fail("called without a key")
                } catch (e: ConnectException) {
                    assertEquals("no node", e.message)
                }
            }
            try {
                server.accept()
                fail("something connected")
            } catch (e: SocketTimeoutException) {
                // nothing did
            }
        }
    }

    @Test
    fun aClientKeptOverARestartUsesTheNewKey() {
        var key = "first"
        val seen = ArrayList<String>()
        server().use { server ->
            val serving = thread {
                repeat(2) {
                    server.accept().use { socket ->
                        val input = socket.getInputStream().bufferedReader()
                        var length = 0
                        while (true) {
                            val line = input.readLine()
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substringAfter(':').trim().toInt()
                        }
                        val body = CharArray(length).also { input.read(it) }
                        seen += org.json.JSONObject(String(body)).getString("key")
                        val answer = """{"result":"ok"}"""
                        socket.getOutputStream().write("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: ${answer.length}\r\n\r\n$answer".toByteArray())
                    }
                }
            }
            val rpc = NodeRpc(server.localPort) { key }
            assertEquals("ok", rpc.call("bcn_syncing"))
            key = "second"
            assertEquals("ok", rpc.call("bcn_syncing"))
            serving.join()
        }
        assertEquals(listOf("first", "second"), seen)
    }

    @Test
    fun aBatchReadsTheKeyOnce() {
        var reads = 0
        server().use { server ->
            // Nothing answers: closed at once.
            thread { runCatching { server.accept().close() } }
            val rpc = NodeRpc(server.localPort) { "key ${++reads}" }
            runCatching { rpc.batch("dna_identity", List(50) { org.json.JSONArray() }) }
        }
        assertEquals(1, reads)
    }

    @Test
    fun eachStartHasItsOwnKeyAndADamagedFileHoldsNone() {
        val key = NodeSettings.newApiKey()
        assertNotEquals(key, NodeSettings.newApiKey())
        assertEquals(key, NodeSettings.parseApiKey("$key\n"))
        for (bad in listOf("", " \n", key.drop(1), key + "0", "\u0000".repeat(32))) assertNull(NodeSettings.parseApiKey(bad))
    }

    @Test
    fun theRpcIsOpenOnceTheLogOfThisStartSaysSo() {
        val log = folder.newFile("output.log")
        log.writeText("INFO [12-01|10:00:00] HTTP endpoint opened url=http://127.0.0.1:29109\n")
        val start = log.length()
        assertFalse(rpcOpened(readFrom(log, start)!!))
        log.appendText("EROR [12-02|10:00:00] Cannot start initial RPC endpoint error=\"address already in use\"\n")
        log.appendText("INFO [12-02|10:00:01] HTTP endpoint closed url=http://127.0.0.1:29109\n")
        assertFalse(rpcOpened(readFrom(log, start)!!))
        log.appendText("INFO [12-02|10:00:01] initial HTTP endpoint opened url=http://127.0.0.1:29109\n")
        assertTrue(rpcOpened(readFrom(log, start)!!))
    }

    /** What becomes of a flip submitted to a node that takes the request, then gives [answer] or, for null, hangs up. */
    private fun submitTo(answer: String?): Result<SentFlip> = server().use { server ->
        val serving = thread {
            server.accept().use { socket ->
                val input = socket.getInputStream().bufferedReader()
                var length = 0
                while (true) {
                    val line = input.readLine()
                    if (line.isEmpty()) break
                    if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substringAfter(':').trim().toInt()
                }
                repeat(length) { input.read() }
                answer?.let { socket.getOutputStream().write("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: ${it.length}\r\n\r\n$it".toByteArray()) }
            }
        }
        runCatching { NodeRpc(server.localPort) { "key" }.submitFlip(FlipHex("0x01", "0x02"), asked) }.also { serving.join() }
    }

    private val asked = SentFlip("", "", pairId = 3, sentAt = 1, epoch = 230, address = "0xaa")

    @Test
    fun aFlipIsRefusedOnlyByTheNode() {
        val sent = submitTo("""{"result":{"txHash":"0x1","hash":"bafy"}}""").getOrThrow()
        assertEquals(asked.copy(txHash = "0x1", hash = "bafy", sentAt = sent.sentAt), sent)
        assertEquals("bad flip", (submitTo("""{"error":{"message":"bad flip"}}""").exceptionOrNull() as RpcError).message)
        // The answer lost, or without the transaction: it may be sent.
        for (lost in listOf(null, "", """{"result":null}""")) assertTrue("$lost", submitTo(lost).exceptionOrNull() is SendUnsure)
        // No running node: nothing was sent.
        val port = server().use { it.localPort }
        val keyed = NodeRpc(port) { "key" }
        val keyless = NodeRpc(port) { throw ConnectException("no node") }
        for (rpc in listOf(keyed, keyless)) {
            assertTrue(runCatching { rpc.submitFlip(FlipHex("0x01", "0x02"), asked) }.exceptionOrNull() is SendNotMade)
        }
    }
}
