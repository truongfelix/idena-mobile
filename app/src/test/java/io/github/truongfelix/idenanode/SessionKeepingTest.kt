package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The answers of a session through a closed app: the same answers go, and never those of another session. */
class SessionKeepingTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val hashes = (1..9).map { "flip$it" }
    private val key = SessionKey(164, short = false, address = "0xaa")
    private val tapped = Answers(9).choose("flip1", Choice.Left).choose("flip2", Choice.Right).choose("flip2", Choice.Left)
        .choose("flip3", Choice.Right).report("flip1").approve("flip3").toggleBest("flip2")
    private val kept = KeptSession(tapped, checkingKeywords = true, flip = "flip3")

    private fun dir() = File(folder.root, "answers")
    private fun restored(kept: KeptSession, of: Collection<String> = hashes) = Answers(of.size).withKept(kept, of.toSet())

    @Test
    fun restoredAnswersAreSentAsTheTappedOnes() {
        SessionFiles(dir()).write(key, kept)
        val read = SessionFiles(dir()).read(key)!!
        assertEquals(kept, read)
        assertEquals(tapped, restored(read))
        assertEquals(longSessionAnswers(hashes, tapped), longSessionAnswers(hashes, restored(read)))
        assertEquals(shortSessionAnswers(hashes, tapped), shortSessionAnswers(hashes, restored(read)))
    }

    @Test
    fun anotherEpochSessionOrAccountGetsNothing() {
        val files = SessionFiles(dir())
        files.write(key, kept)
        val others = listOf(key.copy(epoch = 165), key.copy(short = true), key.copy(address = "0xbb"))
        for (other in others) {
            assertNull("$other", files.read(other))
            // Even a file under the other session's name: its text says whose it is.
            assertNull("$other", KeptSession.fromJson(kept.toJson(key), other))
        }
        val name = dir().listFiles()!!.single()
        name.copyTo(File(dir(), "165_long_0xaa.json"))
        assertNull(files.read(key.copy(epoch = 165)))
        assertEquals(kept, files.read(key))
    }

    @Test
    fun aFileThatCannotBeReadIsNoAnswers() {
        val files = SessionFiles(dir())
        assertNull("none yet", files.read(key))
        files.write(key, kept)
        val file = dir().listFiles()!!.single()
        val text = file.readText()
        for (bad in listOf("", "{", "null", "[]", "{}", text.dropLast(20), text.replace("\"choices\"", "\"x\""), "\u0000".repeat(300))) {
            file.writeText(bad)
            assertNull(bad, files.read(key))
        }
        file.delete()
        assertTrue(file.mkdirs())
        assertNull("a folder in its place", files.read(key))
    }

    @Test
    fun oneValueThatMeansNothingLeavesTheOthers() {
        val text = kept.toJson(key).replaceFirst("\"Right\"", "\"Up\"").replaceFirst("\"Reported\"", "7")
        val read = KeptSession.fromJson(text, key)!!
        assertEquals(kept.choices.size - 1, read.choices.size)
        assertEquals(kept.marks.size - 1, read.marks.size)
    }

    @Test
    fun flipsOfNoSessionAreIgnored() {
        val answers = restored(kept, listOf("flip3", "flip4", "flip5"))
        assertEquals(mapOf("flip3" to Choice.Right), answers.choiceByHash)
        assertEquals(mapOf("flip3" to Relevance.Approved), answers.relevanceByHash)
        assertNull("the best flip is not in it", answers.best)
        assertEquals("no report is lost to an unknown flip", 1, answers.reportsLeft)
    }

    @Test
    fun theRulesOfTheKeywordCheckHoldForAnyFile() {
        val all = KeptSession(marks = hashes.associateWith { Relevance.Reported }, best = "flip1")
        val answers = restored(all)
        assertEquals(3, answers.reportsUsed)
        assertNull("a reported flip is not the best", answers.best)
    }

    @Test
    fun whatWasTappedBeforeTheFileWasReadStays() {
        val since = Answers(9).choose("flip1", Choice.Right).approve("flip1").toggleBest("flip4")
        val answers = since.withKept(kept, hashes.toSet())
        assertEquals(Choice.Right, answers.choice("flip1"))
        assertEquals(Relevance.Approved, answers.relevance("flip1"))
        assertEquals("flip4", answers.best)
        assertEquals(Choice.Left, answers.choice("flip2"))
        assertEquals(tapped, tapped.withKept(kept, hashes.toSet()))
    }

    @Test
    fun onlyOlderEpochsAreDeleted() {
        val files = SessionFiles(dir())
        for (epoch in listOf(9, 163, 164, 165)) files.write(key.copy(epoch = epoch), kept)
        File(dir(), "163_short_0xaa.json.tmp").writeText("x")
        File(dir(), "other").writeText("x")
        files.clean(164)
        assertEquals(setOf("164_long_0xaa.json", "165_long_0xaa.json", "other"), dir().list()!!.toSet())
    }

    @Test
    fun aKeeperWritesEachChangeAndTheLastOneLast() {
        val files = SessionFiles(dir())
        val keeper = SessionKeeper(files, key)
        assertNull(keeper.kept)
        var answers = Answers(9)
        for (hash in hashes) {
            answers = answers.choose(hash, Choice.Right)
            keeper.keep(KeptSession(answers, false, hash))
        }
        val last = KeptSession(answers, false, "flip9")
        assertEquals("known at once", last, keeper.kept)
        val until = System.currentTimeMillis() + 5_000
        while (files.read(key) != last && System.currentTimeMillis() < until) Thread.sleep(10)
        assertEquals(last, SessionKeeper(files, key).kept)
    }

    @Test
    fun aKeeperThatCannotWriteSaysNothing() {
        dir().writeText("a file where the folder goes")
        val keeper = SessionKeeper(SessionFiles(dir()), key)
        keeper.keep(kept)
        assertEquals("the session goes on", kept, keeper.kept)
        assertFalse(dir().isDirectory)
    }
}
