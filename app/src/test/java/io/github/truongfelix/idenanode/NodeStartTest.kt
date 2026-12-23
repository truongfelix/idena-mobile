package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NodeStartTest {
    // Lines of a PC node's output.log (2026-09-29), the format of the phone's: an earlier run, a start, its compaction.
    private val earlier = listOf("INFO [09-28|10:47:56.016] Reduction started                        block=0x421f7cd5e87fdc17bbf19cb8218e99c3d24b64034c815ea5492a263162e6dd67", "INFO [09-29|05:24:40.389] Idena node is starting                   version=0.0.1").joinToString("\n")
    private val start = "INFO [09-29|05:24:40.389] initial HTTP endpoint opened             url=http://localhost:29009 cors=* vhosts=localhost"
    private val compactionStarts = "INFO [09-29|05:24:41.570] Start compacting DB "
    private val compactionEnds = "INFO [09-29|05:33:35.753] DB compacted                             d=8m55.188065614s"
    private val ipfsUp = "INFO [09-29|05:33:42.646] Ipfs initialized                         peerId=QmbgyFxBqitpPWKdnPchJECgDpGBm9nRXpBGCWhu7a3A3y"

    private fun log(vararg lines: String) = (listOf(earlier) + lines).joinToString("\n")

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun aLogAboveTheLimitKeepsItsLastWholeLines() {
        val file = folder.newFile("output.log")
        val lines = (1..2_000).map { "INFO [10-16|12:00:00.000] line $it of the node's log" }
        file.writeText(lines.joinToString("\n", postfix = "\n"))
        val size = file.length()

        trimLog(file, limit = size - 1, keep = 1_000)

        val kept = file.readText()
        assertTrue(file.length() <= 1_000)
        assertTrue(kept.startsWith("INFO ["))
        assertTrue(kept.endsWith("line 2000 of the node's log\n"))
        assertEquals(kept.lines().filter { it.isNotEmpty() }, lines.takeLast(kept.lines().count { it.isNotEmpty() }))
        assertFalse(File(file.path + ".tmp").exists())
    }

    @Test
    fun aLogUpToTheLimitStaysWhole() {
        val file = folder.newFile("output.log")
        file.writeText(log(start, compactionStarts, compactionEnds))
        val text = file.readText()
        trimLog(file, limit = file.length(), keep = 10)
        assertEquals(text, file.readText())
        // A missing log is no error.
        trimLog(File(folder.root, "missing.log"))
    }

    @Test
    fun aCompactionRunsFromItsFirstLineToItsLast() {
        assertFalse(compacting(log(start)))
        assertTrue(compacting(log(start, compactionStarts)))
        assertFalse(compacting(log(start, compactionStarts, compactionEnds, ipfsUp)))
    }

    @Test
    fun onlyTheLastStartCounts() {
        // A start killed during its compaction, then a start that skips it.
        assertFalse(compacting(log(start, compactionStarts, start)))
        assertTrue(compacting(log(start, compactionStarts, compactionEnds, start, compactionStarts)))
    }

    @Test
    fun aLogWithoutItsStartTellsNoCompaction() {
        assertFalse(compacting(compactionStarts))
        assertFalse(compacting(""))
    }

    @Test
    fun theStepComesFromTheLogThenTheFirstRpcsMessage() {
        val opening = "Initializing database..."
        assertEquals(StartPhase.Compacting, startPhase(opening, log(start, compactionStarts)))
        assertEquals(StartPhase.Opening, startPhase(opening, log(start)))
        assertEquals(StartPhase.Opening, startPhase(opening, null))
        assertEquals(StartPhase.Starting, startPhase("", log(start, compactionStarts, compactionEnds)))
    }

    @Test
    fun aCompactionCountsItsMinutes() {
        assertEquals("Compacting the database · 4 min", startLabel(StartPhase.Compacting, 4 * 60_000L + 59_000))
        assertEquals("Compacting the database", startLabel(StartPhase.Compacting, null))
        assertEquals("Opening the database…", startLabel(StartPhase.Opening, 4 * 60_000L))
    }

    @Test
    fun theNotificationNamesTheStartThenANodeThatDoesNotAnswer() {
        assertEquals("Compacting the database · 2 min", notificationText(null, StartPhase.Compacting, 2 * 60_000L))
        assertEquals("Starting the node…", notificationText(null, null, 60_000L))
        assertEquals("Starting the node…", notificationText(null, null, null))
        assertEquals("The node does not answer", notificationText(null, null, PEER_GRACE_MS))
        // A long compaction outlasts the grace.
        assertEquals("Compacting the database · 25 min", notificationText(null, StartPhase.Compacting, 25 * 60_000L))
    }

    @Test
    fun aFullStorageIsSaidInPlainWords() {
        val full = "The phone's storage is full. Free some space, then turn Sync on again."
        assertEquals(full, startErrorText("open /data/x/CURRENT: no space left on device", syncOn = false))
        assertEquals(full, startErrorText("java.io.IOException: write failed: ENOSPC (No space left on device)", syncOn = false))
        assertEquals(full, startErrorText(STORAGE_FULL, syncOn = false))
        val on = startErrorText(STORAGE_FULL, syncOn = true)
        assertTrue(on, "storage is full" in on && "Sync" !in on)
        for (syncOn in listOf(true, false)) assertEquals("cannot start RPC endpoint", startErrorText("cannot start RPC endpoint", syncOn))
        assertFalse("turns sync off", isStorageFull("cannot start RPC endpoint"))
        // Never at once: each try would wake the phone for nothing.
        assertEquals(15 * 60_000L, storageRetryDelayMs(aroundValidation = true))
        assertEquals(60 * 60_000L, storageRetryDelayMs(aroundValidation = false))
    }

    @Test
    fun aFailedStartTurnsSyncOffWhetherOrNotItsReasonIsWritten() {
        val sync = folder.newFile("sync_enabled")
        val error = File(folder.root, "start_error.txt")
        NodeSettings.startFailed(error, sync, "why")
        assertEquals("why", error.readText())
        assertFalse(sync.exists())

        // It cannot be written: the switch's file takes its place, empty.
        error.delete()
        sync.createNewFile()
        java.nio.file.Files.createSymbolicLink(error.toPath(), File(folder.root, "gone/file").toPath())
        NodeSettings.startFailed(error, sync, "why")
        assertEquals("", error.readText())
        assertFalse(sync.exists())
    }

    @Test
    fun aNodeThatEndsSoonAfterItsStartWaitsToStartAgain() {
        assertEquals(5_000L, startAgainDelayMs(null))
        assertEquals(5_000L, startAgainDelayMs(3 * 60 * 60_000L))
        assertEquals(15 * 60_000L, startAgainDelayMs(20_000L))
    }

    @Test
    fun aLaterAlarmNeverReplacesTheWatchdogsNearOne() {
        val watchdog = NodeRestartReceiver.alarmNumber(NodeService.RESTART_TIMEOUT_MS + 10_000)
        val later = NodeRestartReceiver.alarmNumber(startAgainDelayMs(20_000L))
        assertTrue(watchdog != later)
        assertTrue(NodeRestartReceiver.alarmNumber(60 * 60_000L) !in setOf(watchdog, later))
    }

    @Test
    fun aLogTheNodeHoldsOpenIsCutInPlace() {
        val log = folder.newFile("open.log")
        // As the node: open for the whole time, adding to the end.
        java.io.FileOutputStream(log, true).use { node ->
            repeat(1_000) { node.write("line $it\n".toByteArray()) }
            trimOpenLog(log, limit = 20_000, keep = 100)
            assertEquals(1_000, log.readLines().size)
            trimOpenLog(log, limit = 5_000, keep = 100)
            node.write("line 1000\n".toByteArray())
        }
        val lines = log.readLines()
        assertEquals((1_001 - lines.size..1_000).map { "line $it" }, lines)
        assertTrue("${log.length()}", log.length() in 80..110)
    }

    @Test
    fun aroundAValidationTheNodeIsTriedWithLittleRoomAndAtOnce() {
        val start = java.time.Instant.parse("2026-12-24T13:30:00Z")
        assertFalse(aroundValidation(start.minusSeconds(3 * 3600 + 1), start))
        assertTrue(aroundValidation(start.minusSeconds(3 * 3600), start))
        assertTrue(aroundValidation(start.plusSeconds(3600), start))
        assertFalse(aroundValidation(start.plusSeconds(2 * 3600), start))
        val mib = 1024L * 1024
        assertFalse(storageAllowsStart(49 * mib, aroundValidation = false))
        assertTrue(storageAllowsStart(50 * mib, aroundValidation = false))
        assertTrue(storageAllowsStart(49 * mib, aroundValidation = true))
        assertFalse(storageAllowsStart(9 * mib, aroundValidation = true))
        assertEquals(5_000L, startAgainDelayMs(20_000L, aroundValidation = true))
    }

    @Test
    fun aKeyThatFailsToReadForAMomentIsReadAgain() {
        val waits = ArrayList<Long>()
        var reads = 0
        assertEquals("key", readAgain(listOf(1L, 2L, 3L), { waits += it }) { if (++reads < 3) throw java.io.IOException("busy") else "key" })
        assertEquals(listOf(1L, 2L), waits)
        reads = 0
        val error = runCatching { readAgain(listOf(1L, 2L), { }) { throw java.io.IOException("gone ${++reads}") } }.exceptionOrNull()
        assertEquals("gone 3", error?.message)
    }

    @Test
    fun aCallIsRefusedOnlyWhenTheNodesProcessIsSurelyGone() {
        val node = "app:node"
        assertTrue(NodeService.surelyGone(mapOf(1 to "app"), 1, node))
        assertFalse(NodeService.surelyGone(mapOf(1 to "app", 2 to node), 1, node))
        assertFalse(NodeService.surelyGone(null, 1, node))
        assertFalse(NodeService.surelyGone(emptyMap(), 1, node))
    }
}
