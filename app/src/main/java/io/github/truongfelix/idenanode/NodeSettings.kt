package io.github.truongfelix.idenanode

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.ConnectException
import java.security.SecureRandom

/**
 * Where the node keeps its data and how the app configures and reaches it. The switch state and the
 * RPC key are small files rather than SharedPreferences, which each process caches: the screen and
 * the node process must see each other's changes.
 */
object NodeSettings {
    /** The RPC port of the node, on the loopback interface only. */
    const val RPC_PORT = 29109

    /** The directory given to the node; it keeps its data in `datadir` inside it. */
    fun nodeDir(context: Context): File = File(context.filesDir, "node").also { it.mkdirs() }

    fun hasKey(context: Context): Boolean = NodeKeys.files(context).hasKey()

    /** The last error of a node start, written by the node process for the screen. */
    fun startErrorFile(context: Context): File = File(nodeDir(context), "start_error.txt")

    /** The node could not start for lack of storage: kept for the screen, and sync stays on, for the next tries. */
    fun startRefused(context: Context, error: String) {
        runCatching { startErrorFile(context).writeText(error) }
    }

    /**
     * The node could not start for [error]: kept for the screen, and sync off. Without room to write it, the switch's
     * own file, empty, becomes the error's: it says that the storage is full ([startError]).
     */
    fun startFailed(context: Context, error: String) = startFailed(startErrorFile(context), syncEnabledFile(context), error)

    internal fun startFailed(errorFile: File, syncFile: File, error: String) {
        runCatching { errorFile.writeText(error) }.onFailure {
            if (!errorFile.exists()) syncFile.renameTo(errorFile)
        }
        syncFile.delete()
    }

    /** Why the last start failed ([startFailed], [startRefused]); null when it did not. */
    fun startError(context: Context): String? {
        val error = read(startErrorFile(context))
        val syncOn = isSyncEnabled(context)
        return when {
            // No room to write the error, or even its file.
            error?.isBlank() == true || error == null && syncOn && NodeService.storageRefuses(context) -> startErrorText(STORAGE_FULL, syncOn)
            else -> error
        }
    }

    /** When the service last started the node (milliseconds since 1970), or was asked to ([markStarting]). */
    fun startedAtFile(context: Context): File = File(nodeDir(context), "started_at")

    /** Counts the node's start from now: until its first answer it is starting, not a node that stopped answering. */
    fun markStarting(context: Context) {
        runCatching { startedAtFile(context).writeText(System.currentTimeMillis().toString()) }
    }

    /** How long ago the service started the node; null when unknown. */
    fun runningForMs(context: Context): Long? =
        runCatching { System.currentTimeMillis() - startedAtFile(context).readText().trim().toLong() }.getOrNull()?.takeIf { it >= 0 }

    private fun apiKeyFile(context: Context) = File(nodeDir(context), "rpc_key")
    private fun syncEnabledFile(context: Context) = File(nodeDir(context), "sync_enabled")
    private fun writeBufferFile(context: Context, database: NodeDatabase) =
        File(nodeDir(context), filePrefix(database) + "write_buffer_mib")
    private fun runningWriteBufferFile(context: Context, database: NodeDatabase) =
        File(nodeDir(context), filePrefix(database) + "write_buffer_running")
    private fun peerLevelFile(context: Context) = File(nodeDir(context), "peer_level")
    private fun runningPeerLevelFile(context: Context) = File(nodeDir(context), "peer_level_running")
    private fun ipfsConnectionsFile(context: Context) = File(nodeDir(context), "ipfs_connections")
    private fun runningIpfsConnectionsFile(context: Context) = File(nodeDir(context), "ipfs_connections_running")
    private fun directPeersFile(context: Context) = File(nodeDir(context), "direct_peers")
    private fun runningDirectPeersFile(context: Context) = File(nodeDir(context), "direct_peers_running")
    private fun ownPeerNameFile(context: Context) = File(nodeDir(context), "own_peer_name")
    private fun nodePortFile(context: Context) = File(nodeDir(context), "node_port")
    private fun runningNodePortFile(context: Context) = File(nodeDir(context), "node_port_running")

    // The chain database's files keep the names they had before the IPFS database got its own setting.
    private fun filePrefix(database: NodeDatabase) = when (database) {
        NodeDatabase.Chain -> ""
        NodeDatabase.Ipfs -> "ipfs_"
    }

    /**
     * The key of the running node's RPC, for [NodeRpc]: only while sync is on, the node's process is not known to be gone
     * and its RPC is open ([setApiKey]); else a call fails as to a port nothing listens on, and sends nothing.
     */
    fun apiKey(context: Context): RpcKey {
        val app = context.applicationContext
        return RpcKey {
            val key = if (isSyncEnabled(app)) read(apiKeyFile(app))?.let(::parseApiKey) else null
            if (key == null || NodeService.processGone(app)) throw ConnectException(t(R.string.status_no_answer))
            key
        }
    }

    /** A new random key for one start of the node. */
    internal fun newApiKey(): String =
        ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /** The key a key file's [text] holds; null for a blank or damaged file. */
    internal fun parseApiKey(text: String): String? = text.trim().takeIf { it.matches(Regex("[0-9a-f]{32}")) }

    /** Gives the app the key of this start, once the node's RPC is open with it. Written by the node's process only. */
    fun setApiKey(context: Context, key: String) = writeAtomically(apiKeyFile(context), key)

    /** Whether the app was given [key], or any key when null: a node whose RPC is open gave its own. */
    fun hasApiKey(context: Context, key: String? = null): Boolean =
        read(apiKeyFile(context))?.let(::parseApiKey).let { it != null && (key == null || it == key) }

    /** Forgets the key of the start before: it opens nothing any more. */
    fun clearApiKey(context: Context) {
        apiKeyFile(context).delete()
    }

    private fun writeAtomically(file: File, text: String) {
        val tmp = File(file.path + ".tmp")
        FileOutputStream(tmp).use {
            it.write(text.toByteArray())
            it.fd.sync()
        }
        tmp.renameTo(file)
    }

    /** Marks that the answers of a session of [epoch] reached the node, so the screen does not ask again. */
    fun answersSentFile(context: Context, epoch: Int, short: Boolean): File =
        File(nodeDir(context), "answers_sent_${epoch}_${if (short) "short" else "long"}")

    /** Kept beside [answersSentFile] when the node refused the answers as sent before ([isSentBefore]). */
    fun answersSentBeforeFile(context: Context, epoch: Int, short: Boolean): File =
        File(nodeDir(context), "answers_sent_before_${epoch}_${if (short) "short" else "long"}")

    // The sessions the node took the answers of since the app opened: known even when the phone has no room for their files.
    private val sentNow = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Whether the answers of a session of [epoch] reached the node from this phone ([markAnswersSent]). */
    fun answersSent(context: Context, epoch: Int, short: Boolean): Boolean =
        answersSentFile(context, epoch, short).let { it.name in sentNow || it.exists() }

    /**
     * Notes that the node has the answers; [before]: it refused them as sent before; [blank]: these were blank
     * ([blankWasSent]). A full storage does not stop the session.
     */
    fun markAnswersSent(context: Context, epoch: Int, short: Boolean, before: Boolean, blank: Boolean = false) {
        // First: the end screen may open as soon as the answers are noted as sent.
        if (blank) blankSentFile(context, epoch, short).let { blankNow += it.name; runCatching { it.createNewFile() } }
        val file = answersSentFile(context, epoch, short)
        sentNow += file.name
        runCatching { file.createNewFile() }
        if (before) runCatching { answersSentBeforeFile(context, epoch, short).createNewFile() }
    }

    /** Whether a session of [epoch] was not sent because nobody answered it ([holdsBack]); [answersSent] wins over it. */
    fun leftBlank(context: Context, epoch: Int, short: Boolean): Boolean =
        leftBlankFile(context, epoch, short).let { it.name in blankNow || it.exists() }

    /** Notes that nobody answered the session when its time was up, or, no longer [blank], that it was answered since. */
    fun markLeftBlank(context: Context, epoch: Int, short: Boolean, blank: Boolean) {
        val file = leftBlankFile(context, epoch, short)
        if (blank) blankNow += file.name else blankNow -= file.name
        runCatching { if (blank) file.createNewFile() else file.delete() }
    }

    /** Whether the answers of a session of [epoch] went blank: nobody answered it, and they were sent all the same. */
    fun blankSent(context: Context, epoch: Int, short: Boolean): Boolean =
        blankSentFile(context, epoch, short).let { it.name in blankNow || it.exists() }

    /**
     * Written when the node took the short answers only after the session's end ([takenLate]). Without room for it the
     * screens say "sent", as they did.
     */
    fun shortSentLateFile(context: Context, epoch: Int): File = File(nodeDir(context), "answers_sent_late_${epoch}_short")

    private val blankNow = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun leftBlankFile(context: Context, epoch: Int, short: Boolean): File =
        File(nodeDir(context), "answers_blank_${epoch}_${if (short) "short" else "long"}")

    private fun blankSentFile(context: Context, epoch: Int, short: Boolean): File =
        File(nodeDir(context), "answers_sent_blank_${epoch}_${if (short) "short" else "long"}")

    /** Written once the long session's notice of [answersSentBeforeFile] (short) was dismissed: said once. */
    fun sentBeforeNoticeSeenFile(context: Context, epoch: Int): File =
        File(nodeDir(context), "answers_sent_before_${epoch}_seen")

    /** Whether the user switched sync on. The node process checks it when Android restarts it. */
    fun isSyncEnabled(context: Context): Boolean = syncEnabledFile(context).exists()

    fun setSyncEnabled(context: Context, enabled: Boolean) {
        val file = syncEnabledFile(context)
        if (enabled) file.createNewFile() else file.delete()
    }

    private fun read(file: File): String? = runCatching { file.readText() }.getOrNull()

    /** The settings chosen by the user ([NodeOptions]); the defaults until chosen. */
    fun options(context: Context): NodeOptions {
        val peerLevel = PeerLevel.parse(read(peerLevelFile(context)))
        return NodeOptions(
            writeBuffers = NodeDatabase.entries.associateWith { WriteBuffer.parse(read(writeBufferFile(context, it))) },
            peerLevel = peerLevel,
            ipfsConnections = IpfsConnections.parse(read(ipfsConnectionsFile(context))).atLeastFor(peerLevel),
            directPeers = parseDirectPeers(read(directPeersFile(context))),
            nodePort = parseNodePort(read(nodePortFile(context))),
        )
    }

    fun setNodePort(context: Context, port: Int) = writeAtomically(nodePortFile(context), port.toString())

    /**
     * The port the router opening forwards: the one the node runs on, else (no start recorded it yet) the one
     * chosen.
     */
    fun routerPort(context: Context): Int =
        read(runningNodePortFile(context))?.let { parseNodePort(it) } ?: parseNodePort(read(nodePortFile(context)))

    fun setDirectPeers(context: Context, peers: List<DirectPeer>) =
        writeAtomically(directPeersFile(context), directPeersJson(peers))

    /** The name the user puts in the node's own peer code; empty until chosen. */
    fun ownPeerName(context: Context): String = cleanPeerName(read(ownPeerNameFile(context)).orEmpty())

    fun setOwnPeerName(context: Context, name: String) = writeAtomically(ownPeerNameFile(context), cleanPeerName(name))

    fun setWriteBuffer(context: Context, database: NodeDatabase, value: WriteBuffer) =
        writeAtomically(writeBufferFile(context, database), value.mib.toString())

    /** Sets the peer level, and raises the IPFS connection limit if the level cannot run with the one chosen. */
    fun setPeerLevel(context: Context, value: PeerLevel) {
        writeAtomically(peerLevelFile(context), value.key)
        val limit = IpfsConnections.parse(read(ipfsConnectionsFile(context)))
        if (!limit.allows(value)) setIpfsConnections(context, limit.atLeastFor(value))
    }

    fun setIpfsConnections(context: Context, value: IpfsConnections) =
        writeAtomically(ipfsConnectionsFile(context), value.high.toString())

    /** The settings of the node's last start, written by the service; a setting is null before a start recorded it. */
    fun runningOptions(context: Context): RunningOptions = RunningOptions(
        writeBuffers = NodeDatabase.entries.mapNotNull { database ->
            read(runningWriteBufferFile(context, database))?.let { database to WriteBuffer.parse(it) }
        }.toMap(),
        peerLevel = read(runningPeerLevelFile(context))?.let { PeerLevel.parse(it) },
        ipfsConnections = read(runningIpfsConnectionsFile(context))?.let { IpfsConnections.parse(it) },
        directPeers = read(runningDirectPeersFile(context))?.let { text -> parseDirectPeers(text).map { it.id } },
        nodePort = read(runningNodePortFile(context))?.let { parseNodePort(it) },
    )

    /** Records [options] as the node's start settings, for the screen to compare with the user's choices. */
    fun setRunningOptions(context: Context, options: NodeOptions) {
        options.writeBuffers.forEach { (database, size) ->
            runCatching { writeAtomically(runningWriteBufferFile(context, database), size.mib.toString()) }
        }
        runCatching { writeAtomically(runningPeerLevelFile(context), options.peerLevel.key) }
        runCatching { writeAtomically(runningIpfsConnectionsFile(context), options.ipfsConnections.high.toString()) }
        runCatching { writeAtomically(runningDirectPeersFile(context), directPeersJson(options.directPeers)) }
        runCatching { writeAtomically(runningNodePortFile(context), options.nodePort.toString()) }
    }

    /**
     * The node configuration, applied over the mobile defaults: RPC on loopback with [apiKey], this start's, and
     * no browser access (no CORS), and no IPFS "server" profile, whose address filters block peers on
     * the home network. The IPFS port stays fixed: otherwise the node moves to the next port after two
     * minutes without IPFS peers (a Wi-Fi outage), and a port opened for it on the router no longer
     * matches. The write buffers of the chain and IPFS databases, the peer level, the IPFS connection
     * limit and the direct peers are the user's choice ([NodeOptions]).
     */
    internal fun nodeConfig(apiKey: String, options: NodeOptions): String {
        val level = options.peerLevel
        val limit = options.ipfsConnections.atLeastFor(level)
        return JSONObject()
            .put(
                "RPC", JSONObject()
                    .put("HTTPHost", "127.0.0.1")
                    .put("HTTPPort", RPC_PORT)
                    .put("APIKey", apiKey)
                    .put("HTTPCors", JSONArray())
            )
            .put(
                "P2P", JSONObject()
                    .put("MaxInboundOwnShardPeers", level.inboundOwnShard)
                    .put("MaxInboundPeers", level.inboundOtherShards)
                    .put("MaxOutboundOwnShardPeers", level.outboundOwnShard)
                    .put("MaxOutboundPeers", level.outboundOtherShards)
                    .put("DirectPeers", JSONArray(configDirectPeers(options.directPeers)))
            )
            .put(
                "IpfsConf", JSONObject()
                    .put("Profile", "")
                    .put("IpfsPort", options.nodePort)
                    .put("StaticPort", true)
                    .put("DatastoreWriteBufferMiB", (options.writeBuffers[NodeDatabase.Ipfs] ?: WriteBuffer.DEFAULT).mib)
                    .put("LowWater", limit.low)
                    .put("HighWater", limit.high)
                    .put("GracePeriod", IPFS_GRACE_PERIOD)
            )
            .put("Database", JSONObject().put("WriteBufferMiB", (options.writeBuffers[NodeDatabase.Chain] ?: WriteBuffer.DEFAULT).mib))
            .toString()
    }
}

/** The settings the node takes at its start, on the node's Advanced settings page. */
data class NodeOptions(
    val writeBuffers: Map<NodeDatabase, WriteBuffer> = NodeDatabase.entries.associateWith { WriteBuffer.DEFAULT },
    val peerLevel: PeerLevel = PeerLevel.DEFAULT,
    val ipfsConnections: IpfsConnections = IpfsConnections.DEFAULT,
    val directPeers: List<DirectPeer> = emptyList(),
    /** The node's IPFS port, one of [NODE_PORTS]. */
    val nodePort: Int = DEFAULT_NODE_PORT,
)

/** The [NodeOptions] of the node's last start; a setting is null when no start recorded it (an older app). */
data class RunningOptions(
    val writeBuffers: Map<NodeDatabase, WriteBuffer> = emptyMap(),
    val peerLevel: PeerLevel? = null,
    val ipfsConnections: IpfsConnections? = null,
    /** The peer ids of the direct peers. */
    val directPeers: List<String>? = null,
    val nodePort: Int? = null,
)
