package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

/** The reminders before the validation: which one shows when, when the next alarm rings, and what they say. */
class ValidationRemindersTest {
    private val start = Instant.parse("2027-01-10T13:30:00Z")
    private val plan = ReminderPlan(start, "Human", requiredFlips = 3, madeFlips = 3)

    private fun before(hours: Long = 0, minutes: Long = 0) = start - Duration.ofHours(hours) - Duration.ofMinutes(minutes)

    @Test
    fun eachReminderShowsOnceInItsTurn() {
        assertNull(dueReminder(before(25), plan, null))
        assertEquals(ReminderStep.Day, dueReminder(before(24), plan, null))
        val day = ReminderTold(start, ReminderStep.Day)
        assertNull(dueReminder(before(5), plan, day))
        assertEquals(ReminderStep.Hour, dueReminder(before(1), plan, day))
        assertEquals(ReminderStep.Soon, dueReminder(before(minutes = 10), plan, ReminderTold(start, ReminderStep.Hour)))
        assertNull(dueReminder(before(minutes = 1), plan, ReminderTold(start, ReminderStep.Soon)))
    }

    @Test
    fun oneMissedShowsLateButOnlyTheLatestAndNeverAfterTheStart() {
        assertEquals("the phone was off", ReminderStep.Day, dueReminder(before(3), plan, null))
        assertEquals(ReminderStep.Soon, dueReminder(before(minutes = 4), plan, null))
        assertNull(dueReminder(start, plan, null))
        assertNull(nextReminderAt(start, plan, null))
    }

    @Test
    fun theLastValidationsReminderDoesNotSilenceTheNextOnes() {
        val last = ReminderTold(start - Duration.ofDays(21), ReminderStep.Soon)
        assertEquals(ReminderStep.Day, dueReminder(before(20), plan, last))
    }

    @Test
    fun theAlarmRingsAtTheNextReminder() {
        assertEquals(before(24), nextReminderAt(before(100), plan, null))
        assertEquals("due and not shown: now", before(20), nextReminderAt(before(20), plan, null))
        assertEquals(before(1), nextReminderAt(before(20), plan, ReminderTold(start, ReminderStep.Day)))
        assertEquals(before(minutes = 10), nextReminderAt(before(minutes = 30), plan, ReminderTold(start, ReminderStep.Hour)))
        assertNull(nextReminderAt(before(minutes = 5), plan, ReminderTold(start, ReminderStep.Soon)))
    }

    @Test
    fun aReminderThatCouldNotBeNotedDoesNotRingForEver() {
        val now = before(20)
        assertEquals(now + Duration.ofMinutes(5), alarmAfterRun(now, now))
        assertEquals("a later one keeps its time", before(1), alarmAfterRun(now, before(1)))
        // The file was not written: what this process remembers silences the reminder and gives the next one.
        val day = ReminderTold(start, ReminderStep.Day)
        val old = ReminderTold(start - Duration.ofDays(21), ReminderStep.Soon)
        assertEquals(day, laterTold(day, old))
        assertEquals(day, laterTold(old, day))
        assertEquals(ReminderTold(start, ReminderStep.Hour), laterTold(day, ReminderTold(start, ReminderStep.Hour)))
        assertEquals(day, laterTold(null, day))
        assertNull(laterTold(null, null))
        assertEquals(before(1), nextReminderAt(now, plan, laterTold(day, old)))
    }

    @Test
    fun anUnknownNextDateIsSaidOnceSomeDaysAfterWithSyncOff() {
        val due = start + Duration.ofDays(3)
        assertTrue(!nextUnknownDue(due.minusSeconds(1), plan, null, syncOn = false))
        assertTrue(nextUnknownDue(due, plan, null, syncOn = false))
        assertTrue("the node will read it", !nextUnknownDue(due, plan, null, syncOn = true))
        assertTrue("a full storage keeps it from reading it", nextUnknownDue(due, plan, null, syncOn = true, storageFull = true))
        assertTrue("said", !nextUnknownDue(due + Duration.ofDays(9), plan, start, syncOn = false))
        assertTrue("said after another validation", nextUnknownDue(due, plan, start - Duration.ofDays(21), syncOn = false))
        assertTrue(!nextUnknownDue(due, plan.copy(identityState = "Killed"), null, syncOn = false))

        assertEquals(due, nextUnknownAt(start, plan, null))
        assertEquals("never at once: an alarm must not ring for ever", due + Duration.ofDays(1), nextUnknownAt(due, plan, null))
        assertNull(nextUnknownAt(due, plan, start))
        assertNull(nextUnknownAt(start, plan.copy(identityState = "Invite"), null))
    }

    @Test
    fun aNodeStartedOnlyToBeRefusedIsKeptOffByTheStorage() {
        assertTrue(keptOffByStorage(syncOn = true, room = false, runs = false, started = false))
        assertTrue("its process ends in a moment", keptOffByStorage(syncOn = true, room = false, runs = true, started = true))
        assertTrue("a node that runs goes on", !keptOffByStorage(syncOn = true, room = false, runs = true, started = false))
        assertTrue(!keptOffByStorage(syncOn = true, room = true, runs = false, started = true))
        assertTrue(!keptOffByStorage(syncOn = false, room = false, runs = false, started = false))
    }

    @Test
    fun onlyAnIdentityThatCanTakePartIsReminded() {
        for (state in listOf("Undefined", "Invite", "Killed", "")) {
            assertNull(state, dueReminder(before(1), plan.copy(identityState = state), null))
            assertNull(state, nextReminderAt(before(30), plan.copy(identityState = state), null))
        }
        assertEquals(ReminderStep.Hour, dueReminder(before(1), plan.copy(identityState = "Candidate"), null))
    }

    @Test
    fun theTextSaysWhatIsNotReady() {
        assertEquals("It starts on 10 Jan. Keep Sync on and the phone charged.", reminderText(ReminderStep.Day, plan, ReminderNode.Ready, "10 Jan"))
        assertTrue(reminderText(ReminderStep.Soon, plan, ReminderNode.Ready, "10 Jan").endsWith("Open the app now and stay in it."))
        val missing = plan.copy(madeFlips = 1)
        val text = reminderText(ReminderStep.Hour, missing, ReminderNode.Off, "10 Jan")
        assertTrue(text, "2 flips are missing" in text && "does not answer" in text)
        val starting = reminderText(ReminderStep.Hour, plan, ReminderNode.Starting, "10 Jan")
        assertTrue(starting, "is starting" in starting && "does not answer" !in starting)
        assertTrue("storage is full" in reminderText(ReminderStep.Hour, plan, ReminderNode.StorageFull, "10 Jan"))
        assertTrue("still syncing" in reminderText(ReminderStep.Soon, plan, ReminderNode.Syncing, "10 Jan"))
        assertEquals("more flips than required", 0, plan.copy(madeFlips = 5).missingFlips)
    }

    @Test
    fun thePlanIsReadFromTheNodeOnlyWhenItIsSure() {
        val status = NodeStatus(
            address = "0x1", currentBlock = 100, highestBlock = 100, stateBlock = 100, syncing = false, wrongTime = false,
            peers = 4, identityState = "Newbie", age = 1, online = false, delegatee = null, isPool = false,
            stake = "0", balance = "0", nextValidation = "2027-01-10T13:30:00Z", period = "None", requiredFlips = 3, madeFlips = 1,
            availableFlips = 5, lockedStake = "0", epoch = 1, delegationEpoch = 0, penaltySeconds = 0,
        )
        val read = ReminderPlan.of(status)!!
        assertEquals(ReminderPlan(start, "Newbie", 3, 1), read)
        assertEquals("kept in a file", read, ReminderPlan.fromJson(org.json.JSONObject(read.toJson().toString())))
        assertNull("an old state", ReminderPlan.of(status.copy(syncing = true, stateBlock = 10)))
        assertNull("the validation runs", ReminderPlan.of(status.copy(period = "ShortSession")))
        assertNull(ReminderPlan.of(status.copy(nextValidation = "")))
    }
}
