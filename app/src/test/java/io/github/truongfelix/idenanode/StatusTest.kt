package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

class StatusTest {
    private val synced = NodeView(peers = 6, syncing = false, currentBlock = 11_380_000, highestBlock = 11_380_000, validation = false)
    private val running = NodeBarInput(
        syncEnabled = true, hasKey = true, startError = null, node = synced,
        runningForMs = 60 * 60_000L, speed = null, backgroundIssue = null,
    )

    @Test
    fun aSyncedNodeWithPeersIsGreen() {
        assertEquals(BarState(Health.Good, "Synced · 6 peers"), nodeBarState(running))
        assertEquals("Synced · 1 peer", nodeBarState(running.copy(node = synced.copy(peers = 1))).label)
    }

    @Test
    fun noPeersIsOrangeDuringTheGraceThenRed() {
        val alone = running.copy(node = synced.copy(peers = 0))
        assertEquals(BarState(Health.Warn, "Looking for peers · 3 min"), nodeBarState(alone.copy(runningForMs = 3 * 60_000L + 5_000)))
        assertEquals(BarState(Health.Warn, "Looking for peers…"), nodeBarState(alone.copy(runningForMs = null)))
        assertEquals(BarState(Health.Bad, "No peers"), nodeBarState(alone.copy(runningForMs = PEER_GRACE_MS)))
    }

    @Test
    fun aNodeThatDoesNotAnswerIsStartingThenRed() {
        assertEquals(BarState(Health.Warn, "Starting the node…"), nodeBarState(running.copy(node = null, runningForMs = 30_000)))
        assertEquals(BarState(Health.Bad, "The node does not answer"), nodeBarState(running.copy(node = null)))
    }

    @Test
    fun aStartingNodeNamesItsStepForAsLongAsItTakes() {
        val starting = running.copy(node = null, runningForMs = 30_000)
        assertEquals(BarState(Health.Warn, "Opening the database…"), nodeBarState(starting.copy(startPhase = StartPhase.Opening)))
        // A compaction may outlast the grace: still orange, the minutes counted.
        assertEquals(
            BarState(Health.Warn, "Compacting the database · 25 min"),
            nodeBarState(starting.copy(startPhase = StartPhase.Compacting, runningForMs = 25 * 60_000L)),
        )
        assertEquals(BarState(Health.Bad, "The node does not answer"), nodeBarState(starting.copy(runningForMs = PEER_GRACE_MS)))
    }

    @Test
    fun whatTheNodeSaysWhileSyncingComesFirst() {
        val gc = running.copy(
            node = synced.copy(syncing = true, currentBlock = 8_200, highestBlock = 10_000),
            nodeMessage = "IPFS database compacting: it may take up to 3 minutes",
        )
        assertEquals(BarState(Health.Warn, "IPFS database compacting: it may take up to 3 minutes"), nodeBarState(gc))
        assertEquals(BarState(Health.Good, "Synced · 6 peers"), nodeBarState(running.copy(nodeMessage = "left from a sync")))
    }

    @Test
    fun syncingShowsItsShareAndTimeLeft() {
        val syncing = running.copy(node = synced.copy(syncing = true, currentBlock = 8_200, highestBlock = 10_000), speed = 10.0)
        assertEquals(BarState(Health.Warn, "Syncing 82% · about 3 min"), nodeBarState(syncing))
        assertEquals("not measured yet", "Syncing 82%", nodeBarState(syncing.copy(speed = null)).label)
        // A node 1 block short of the head says 99%, not 100%.
        assertEquals("Syncing 99%", nodeBarState(syncing.copy(node = synced.copy(syncing = true, currentBlock = 9_999, highestBlock = 10_000), speed = null)).label)
    }

    @Test
    fun theBarNamesTheFastSyncStep() {
        // Galaxy, 2026-10-12 19:30: "Syncing 99%" with its chain in 2022.
        val waiting = synced.copy(syncing = true, currentBlock = 11_429_095, highestBlock = 11_429_095, chainBlock = 4_873_470)
        assertEquals(BarState(Health.Warn, "Waiting for the network's latest state"), nodeBarState(running.copy(node = waiting, speed = 10.0)))
        val slices = waiting.copy(currentBlock = 11_087_150, highestBlock = 11_430_011, chainBlock = 4_875_200)
        assertEquals("Syncing 42%", nodeBarState(running.copy(node = slices, chainMoving = true)).label)
    }

    @Test
    fun aSyncedNodeWithAnOldHeadIsBehind() {
        val now = 1_760_000_000L
        val old = synced.copy(headTime = now - 3 * 3600)
        assertEquals(BarState(Health.Warn, "Behind: looking for peers"), nodeBarState(running.copy(node = old, nowSeconds = now)))
        assertEquals(BarState(Health.Good, "Synced · 6 peers"), nodeBarState(running.copy(node = old.copy(headTime = now - 20), nowSeconds = now)))
    }

    @Test
    fun errorsAndSwitchesComeFirst() {
        assertEquals(Health.Bad, nodeBarState(running.copy(startError = "database locked")).health)
        assertEquals(BarState(Health.Off, "Sync off"), nodeBarState(running.copy(syncEnabled = false)))
        assertEquals("Sync off: create or import a key first", nodeBarState(running.copy(syncEnabled = false, hasKey = false)).label)
        assertEquals(BarState(Health.Bad, "The phone's clock is wrong"), nodeBarState(running.copy(node = synced.copy(wrongTime = true))))
    }

    @Test
    fun aBackgroundIssueTurnsASyncedNodeOrange() {
        assertEquals(BarState(Health.Warn, "Synced · battery saver on"), nodeBarState(running.copy(backgroundIssue = backgroundIssue(false))))
        assertNull(backgroundIssue(true))
    }

    @Test
    fun theCountdownGivesDaysHoursAndMinutes() {
        val now = Instant.parse("2026-10-01T15:00:00Z")
        val ceremony = Instant.parse("2026-10-04T15:00:00Z")
        assertEquals("in 3 d 0 h", countdown(now, ceremony))
        assertEquals("in 5 h 12 min", countdown(ceremony - Duration.ofMinutes(5 * 60 + 12), ceremony))
        assertEquals("in 12 min", countdown(ceremony - Duration.ofMinutes(12), ceremony))
        assertEquals("in 1 min", countdown(ceremony - Duration.ofSeconds(20), ceremony))
        assertEquals("now", countdown(ceremony, ceremony))
    }

    @Test
    fun theTimeLeftCountsToTheMinuteWithinADayOrWhileItRuns() {
        val ceremony = Instant.parse("2026-10-04T15:00:00Z")
        assertFalse(validationIsClose(ceremony - Duration.ofDays(2), ceremony, "None"))
        assertTrue(validationIsClose(ceremony - Duration.ofHours(23), ceremony, "None"))
        assertTrue(validationIsClose(ceremony + Duration.ofMinutes(5), Instant.parse("2026-10-09T15:00:00Z"), "LongSession"))
        assertFalse("the period is not known yet", validationIsClose(ceremony - Duration.ofDays(2), null, ""))
    }

    @Test
    fun theDotHasAWordAsSoonAsAllIsNotWell() {
        assertNull(dotWord(running))
        assertEquals("Off", dotWord(running.copy(syncEnabled = false)))
        assertEquals("Off", dotWord(running.copy(syncEnabled = false, hasKey = false)))
        assertEquals("Problem", dotWord(running.copy(startError = "no space")))
        assertEquals("Problem", dotWord(running.copy(node = null)))
        assertEquals("Starting", dotWord(running.copy(node = null, runningForMs = 30_000)))
        assertEquals("Connecting", dotWord(running.copy(node = synced.copy(peers = 0), runningForMs = 60_000)))
        assertEquals("Sync 82%", dotWord(running.copy(node = synced.copy(syncing = true, currentBlock = 8_200, highestBlock = 10_000))))
        assertEquals("Sync", dotWord(running.copy(node = synced.copy(syncing = true, currentBlock = 0, highestBlock = 0))))
        // The headers are all there, the state is not.
        assertEquals("Sync", dotWord(running.copy(node = synced.copy(syncing = true, chainBlock = 100, currentBlock = 9_900, highestBlock = 10_000))))
        assertEquals("Behind", dotWord(running.copy(node = synced.copy(headTime = 1_000), nowSeconds = 1_000 + STALE_HEAD_SECONDS + 1)))
        assertEquals("To fix", dotWord(running.copy(backgroundIssue = "battery saver on")))
    }

    @Test
    fun theNodePageNamesTheProblemNeverSyncedOverIt() {
        assertEquals("Running, synced", nodeSyncLine(running))
        assertEquals("No peers", nodeSyncLine(running.copy(node = synced.copy(peers = 0))))
        assertEquals("Looking for peers · 1 min", nodeSyncLine(running.copy(node = synced.copy(peers = 0), runningForMs = 60_000)))
        assertEquals(nodeBarState(running.copy(node = synced.copy(wrongTime = true))).label, nodeSyncLine(running.copy(node = synced.copy(wrongTime = true))))
        assertEquals("The node does not answer", nodeSyncLine(running.copy(node = null)))
        assertEquals("The node is slow to answer", nodeSyncLine(running.copy(silent = true)))
        // The battery has its own row on the page.
        assertEquals("Running, synced", nodeSyncLine(running.copy(backgroundIssue = "battery saver on")))
    }

    @Test
    fun aSilentNodeIsSlowNotSyncedNorGone() {
        assertEquals(BarState(Health.Warn, "The node is slow to answer"), nodeBarState(running.copy(silent = true)))
        assertEquals("Slow", dotWord(running.copy(silent = true)))
        assertEquals("Off", dotWord(running.copy(silent = true, syncEnabled = false)))
    }
}
