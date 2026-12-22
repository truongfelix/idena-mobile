package io.github.truongfelix.idenanode

import android.content.Context
import androidx.annotation.StringRes
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/*
 * What a starting node does, before it serves its whole RPC. The node opens a small RPC first, which answers
 * bcn_syncing only, with "Initializing database..." while it opens its chain database: that includes the full
 * compaction a start runs after much syncing (idena-go node.OpenDatabaseWithWriteBuffer, minutes), which only the
 * node's log tells (output.log in its folder).
 */

/** The step of a start, as the Node page, the menu and the notification name it. */
enum class StartPhase(@StringRes private val labelId: Int) {
    Starting(R.string.node_phase_starting),
    Opening(R.string.node_phase_opening),
    Compacting(R.string.node_phase_compacting),
    ;

    val label: String get() = t(labelId)
}

/** The message of the node's first RPC while it opens its chain database. */
private const val OPENING_MESSAGE = "Initializing database"

/** The log lines of a start (idena-go node.go): the first RPC is open, a compaction starts, it is done. */
private const val START_LINE = "initial HTTP endpoint opened"
private const val COMPACTION_START_LINE = "Start compacting DB"
private const val COMPACTION_END_LINE = "DB compacted"

/**
 * The log line of an RPC open on its port, the first one and the whole one ("initial HTTP endpoint opened", "HTTP
 * endpoint opened"): the node logs it only once it holds the port.
 */
private const val RPC_OPEN_LINE = "HTTP endpoint opened"

/** Whether the start whose log is [logSinceStart] has opened its RPC. */
fun rpcOpened(logSinceStart: String): Boolean = RPC_OPEN_LINE in logSinceStart

/** How much of the end of the node's log the app reads: a start writes a few lines. */
private const val LOG_TAIL_BYTES = 32 * 1024

/**
 * The step of a start from the first RPC's [message] (bcn_syncing) and the end of the node's log ([logTail]): the
 * compaction while the log's last start has begun one and not ended it, the opening while the message says so,
 * else the rest of the start (IPFS, the peers' network).
 */
fun startPhase(message: String, logTail: String?): StartPhase = when {
    logTail != null && compacting(logTail) -> StartPhase.Compacting
    message.startsWith(OPENING_MESSAGE) -> StartPhase.Opening
    else -> StartPhase.Starting
}

/** Whether the last start in [logTail] runs a compaction that has not ended. */
fun compacting(logTail: String): Boolean {
    val start = logTail.lastIndexOf(START_LINE)
    if (start < 0) return false
    val begun = logTail.indexOf(COMPACTION_START_LINE, start)
    return begun >= 0 && logTail.indexOf(COMPACTION_END_LINE, begun + COMPACTION_START_LINE.length) < 0
}

/** The bar's words for a start at [phase], with the minutes since the start for a compaction. */
fun startLabel(phase: StartPhase, runningForMs: Long?): String =
    if (phase == StartPhase.Compacting && runningForMs != null) t(R.string.node_phase_minutes, phase.label, runningForMs / 60_000) else phase.label

/** The free storage a start needs: below it the node's databases soon fail to write. */
const val MIN_FREE_BYTES = 50L * 1024 * 1024

/** The same around a validation ([aroundValidation]): a node that may stop later is better than none. */
const val MIN_FREE_VALIDATION_BYTES = 10L * 1024 * 1024

/** Whether [free] bytes of storage let a node start. */
fun storageAllowsStart(free: Long, aroundValidation: Boolean): Boolean =
    free >= if (aroundValidation) MIN_FREE_VALIDATION_BYTES else MIN_FREE_BYTES

/** [read] once more after each of [waitsMs] while it fails: the Keystore may fail for a moment, after a restart of the phone say. */
fun <T> readAgain(waitsMs: List<Long>, sleep: (Long) -> Unit = Thread::sleep, read: () -> T): T {
    for (wait in waitsMs) {
        runCatching(read).onSuccess { return it }
        sleep(wait)
    }
    return read()
}

/** The error of a start refused for [storageAllowsStart], in the words of the system's own. */
const val STORAGE_FULL = "no space left"

/** Whether a start failed with [error] for lack of storage: it may work later without the person's changing anything here. */
fun isStorageFull(error: String): Boolean = listOf(STORAGE_FULL, "ENOSPC", "disk full").any { error.contains(it, ignoreCase = true) }

/**
 * What the screens say of a start that failed with [error]: a full storage in plain words, with what to do once there is
 * room (nothing with sync still on, [syncOn]), else the node's own.
 */
fun startErrorText(error: String, syncOn: Boolean): String = when {
    !isStorageFull(error) -> error
    syncOn -> t(R.string.node_storage_full)
    else -> t(R.string.node_storage_full_sync_off)
}

/** How long until a node refused for lack of storage is tried again by itself: soon around a validation ([aroundValidation]), else once an hour. */
fun storageRetryDelayMs(aroundValidation: Boolean): Long = if (aroundValidation) 15 * 60_000L else 60 * 60_000L

/** The node's log, output.log in its folder (idena-go node.StartMobileNodeWithKey). */
fun nodeLogFile(context: Context): File = File(NodeSettings.nodeDir(context), "output.log")

/**
 * The node's log above which a start cuts it, and what it keeps: the node only appends to it (idena-go
 * log.FileHandler), ~4.5 MB a day synced. Its readers read its end only: the start's step, the node report, the
 * router's peers (RouterNet.kt, 512 KiB).
 */
const val LOG_LIMIT_BYTES = 5L * 1024 * 1024
const val LOG_KEPT_BYTES = 1L * 1024 * 1024

/**
 * Cuts [file] above [limit] bytes to its last [keep] bytes, from the first whole line in them; nothing below the
 * limit, or when it cannot be read. Run while the node does not write it: before its start.
 */
fun trimLog(file: File, limit: Long = LOG_LIMIT_BYTES, keep: Long = LOG_KEPT_BYTES) {
    if (file.length() <= limit) return
    runCatching {
        val tail = RandomAccessFile(file, "r").use { f ->
            val buffer = ByteArray(keep.toInt())
            f.seek(f.length() - keep)
            f.readFully(buffer)
            buffer
        }
        val lineStart = tail.indexOf('\n'.code.toByte()) + 1
        val tmp = File(file.path + ".tmp")
        tmp.outputStream().use { it.write(tail, lineStart, tail.size - lineStart) }
        if (!tmp.renameTo(file)) tmp.delete()
    }
}

/**
 * [trimLog] while the node runs: it holds [file] open and adds to its end whatever the file's size (append mode), so the
 * same file is emptied and gets its end back, never another in its place. A line the node writes meanwhile stands before
 * this end; one written in the instant of the emptying may be lost.
 */
fun trimOpenLog(file: File, limit: Long = LOG_LIMIT_BYTES, keep: Long = LOG_KEPT_BYTES) {
    if (file.length() <= limit) return
    runCatching {
        RandomAccessFile(file, "rw").use { f ->
            f.seek(f.length() - keep)
            val kept = ByteArrayOutputStream(keep.toInt() + 64 * 1024)
            val buffer = ByteArray(64 * 1024)
            // Up to the end as it is now: the node may have written since.
            while (true) {
                val n = f.read(buffer)
                if (n < 0) break
                kept.write(buffer, 0, n)
            }
            f.setLength(0)
            val tail = kept.toByteArray()
            val lineStart = tail.indexOf('\n'.code.toByte()) + 1
            FileOutputStream(file, true).use { it.write(tail, lineStart, tail.size - lineStart) }
        }
    }
}

/** What [file] holds from byte [start], [bytes] at most, as text; null when it cannot be read. */
fun readFrom(file: File, start: Long, bytes: Int = LOG_TAIL_BYTES): String? = runCatching {
    RandomAccessFile(file, "r").use { f ->
        val buffer = ByteArray((f.length() - start).coerceIn(0L, bytes.toLong()).toInt())
        f.seek(start)
        f.readFully(buffer)
        String(buffer, Charsets.UTF_8)
    }
}.getOrNull()

/** The last [bytes] of [file] as text; null when it cannot be read. */
fun readTail(file: File, bytes: Int = LOG_TAIL_BYTES): String? = runCatching {
    RandomAccessFile(file, "r").use { f ->
        val from = maxOf(0L, f.length() - bytes)
        val buffer = ByteArray((f.length() - from).toInt())
        f.seek(from)
        f.readFully(buffer)
        String(buffer, Charsets.UTF_8)
    }
}.getOrNull()

/**
 * The step of a start of a node that does not serve its whole RPC: null when it does not answer at all, not even
 * its first RPC.
 */
fun readStartPhase(context: Context, rpc: NodeRpc): StartPhase? {
    val message = runCatching { (rpc.call("bcn_syncing", readTimeoutMs = 5_000) as JSONObject).optString("message") }
        .getOrNull() ?: return null
    return startPhase(message, readTail(nodeLogFile(context)))
}
