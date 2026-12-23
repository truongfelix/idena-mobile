package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeGapTest {
    private val missed = MissedRead(syncEnabled = true, startError = null, refused = false, answeredAgoMs = 13_000, runningForMs = 3_600_000)

    @Test
    fun aRunningNodeMayMissAReadOrTwo() {
        assertTrue(isShortGap(missed))
        assertTrue(isShortGap(missed.copy(answeredAgoMs = NODE_GAP_MS)))
        assertFalse(isShortGap(missed.copy(answeredAgoMs = NODE_GAP_MS + 1)))
        assertTrue(isShortGap(missed.copy(runningForMs = null)))
        // It never answered.
        assertFalse(isShortGap(missed.copy(answeredAgoMs = null)))
    }

    @Test
    fun aStoppedNodeIsNotInAGap() {
        assertFalse(isShortGap(missed.copy(syncEnabled = false)))
        assertFalse(isShortGap(missed.copy(startError = "no space")))
        assertFalse(isShortGap(missed.copy(refused = true)))
        // Started again since its last answer.
        assertFalse(isShortGap(missed.copy(runningForMs = 5_000)))
    }

    private fun status(address: String) = NodeStatus(
        address = address, currentBlock = 100, highestBlock = 100, stateBlock = 100, syncing = false, wrongTime = false, peers = 3,
        identityState = "Human", age = 5, online = false, delegatee = null, isPool = false, stake = "10", balance = "1",
        nextValidation = "2026-12-25T13:30:00Z", period = "None", requiredFlips = 3, madeFlips = 3, availableFlips = 5, lockedStake = "0",
        epoch = 100, delegationEpoch = 0, penaltySeconds = 0,
    )

    private val mine = status("0xAA01")
    private val others = status("0xbb02")

    private fun shown(read: NodeStatus?, last: NodeStatus?, gap: Boolean = true, sync: Boolean = true, key: String? = "0xaa01", expected: String? = null) =
        shownStatus(read, last, gap, sync, key, expected)

    @Test
    fun theLastStatusStaysThroughTheGapOnly() {
        assertEquals(mine, shown(read = null, last = mine))
        assertNull(shown(read = null, last = mine, gap = false))
        assertNull(shown(read = null, last = null))
        assertEquals(others, shown(read = others, last = mine, key = null))
    }

    @Test
    fun anUnknownAccountIsReadSoonOnceTheNodeAnswers() {
        assertFalse(fullReadDue(5_000, unknown = true))
        assertTrue(fullReadDue(10_000, unknown = true))
        assertFalse(fullReadDue(59_000, unknown = false))
        assertTrue(fullReadDue(60_000, unknown = false))
    }

    @Test
    fun withSyncOffNothingShowsEvenWhileTheNodeStops() {
        assertNull(shown(read = mine, last = mine, sync = false))
        assertNull(shown(read = null, last = mine, sync = false))
    }

    @Test
    fun anotherKeysStatusNeverStays() {
        assertNull(shown(read = null, last = others))
        // The key cannot be read: whose status it is cannot be told.
        assertNull(shown(read = null, last = mine, key = null))
        // The node with the key before still answers after an import.
        assertNull(shown(read = others, last = null, expected = "0xaa01"))
        assertEquals(mine, shown(read = mine, last = null, expected = "0xaa01"))
    }
}
