package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatOutboxTest {
    private val me = "0x0000000000000000000000000000000000000001"
    private val alice = "0xaaaa000000000000000000000000000000000002"
    private val bob = "0xbbbb000000000000000000000000000000000003"
    private val key = conversationKey(listOf(me, alice))

    private fun message(hash: String, text: String, from: String = me, media: Boolean = false) =
        ChatMessage(hash, 10, 100, 0, from, listOf(from, if (from == me) alice else me), text, hasMedia = media)

    private fun ChatOutbox.texts(messages: List<ChatMessage> = emptyList()) = shown(key, messages, me).map { it.draft.text }

    @Test
    fun aMessageShowsUntilItIsReadInABlock() {
        val outbox = ChatOutbox()
        val id = outbox.start(key, ChatDraft("hi"), 100, emptySet())
        assertEquals(listOf("hi"), outbox.texts())
        assertEquals("in its conversation only", emptyList<OutgoingMessage>(), outbox.shown("other", emptyList(), me))
        outbox.step(id, SendStep.Taken("0xAB"))
        assertEquals("another one with its text is not it", listOf("hi"), outbox.texts(listOf(message("0xcd", "hi"))))
        outbox.step(id, SendStep.InBlock)
        assertEquals("not read yet", listOf("hi"), outbox.texts())
        assertEquals("whatever way the hash is written", emptyList<String>(), outbox.texts(listOf(message("ab", "hi"))))
    }

    @Test
    fun oneThatDidNotGoStaysUntilThePersonDecides() {
        val outbox = ChatOutbox()
        val id = outbox.start(key, ChatDraft("hi"), 100, emptySet())
        outbox.step(id, SendStep.Failed("refused", unsure = false))
        assertEquals("the same text sent apart is another message", listOf("hi"), outbox.texts(listOf(message("0x1", "hi"))))
        outbox.start(key, ChatDraft("later"), 110, emptySet())
        assertEquals("tried again it goes last, once", id, outbox.start(key, ChatDraft("hi"), 120, setOf("0x1"), again = id))
        assertEquals(listOf("later", "hi"), outbox.texts())
        assertEquals(null, outbox.items.last().failed)
        assertEquals("what was there at the first try", emptySet<String>(), outbox.items.last().before)
        outbox.remove(id)
        assertEquals(listOf("later"), outbox.texts())
    }

    @Test
    fun anUncertainOneLeavesWhenItComes() {
        val outbox = ChatOutbox()
        val before = message("0x1", "ok")
        val sure = outbox.start(key, ChatDraft("ok"), 100, setOf("0x1"))
        outbox.step(sure, SendStep.Taken("0x2"))
        val unsure = outbox.start(key, ChatDraft("ok"), 101, setOf("0x1"))
        outbox.step(unsure, SendStep.Failed("no answer", unsure = true))
        assertEquals("the two others are not it", listOf(unsure), outbox.shown(key, listOf(before, message("0x2", "ok")), me).map { it.id })
        assertEquals("nor one from someone else", listOf(unsure), outbox.shown(key, listOf(before, message("0x2", "ok"), message("0x3", "ok", alice)), me).map { it.id })
        assertEquals(emptyList<Long>(), outbox.shown(key, listOf(before, message("0x2", "ok"), message("0x3", "ok")), me).map { it.id })
    }

    @Test
    fun itsMediaIsLetGoOnceItIsRead() {
        val outbox = ChatOutbox()
        val media = ChatMedia(ImageDraft.asIs(ByteArray(3), "image/png"))
        val id = outbox.start(key, ChatDraft("", media = media), 100, emptySet())
        outbox.step(id, SendStep.Taken("0x1"))
        outbox.settle(emptyList())
        assertTrue(outbox.items.single().draft.media === media)
        outbox.settle(listOf(message("0x1", "", media = true)))
        assertEquals(null, outbox.items.single().draft.media)
        assertEquals(emptyList<String>(), outbox.texts(listOf(message("0x1", "", media = true))))
    }

    @Test
    fun aBubbleShowsWhatWasSent() {
        val answered = message("0x1", "hello", alice).copy(messageId = 7)
        val shown = OutgoingMessage(1, "$KIND_CLEAR:$key", ChatDraft("hi", answered), 100).asMessage(me)
        assertEquals(listOf(me, alice), shown.participants)
        assertEquals("hi", shown.text)
        assertEquals("7", shown.replyTo)
        assertEquals("$KIND_CLEAR:$key", shown.conversation)
        assertFalse("neither liked nor answered before its block", shown.canAnswer)
    }

    @Test
    fun aRowSaysWhatIsLeftToDoFirst() {
        val names = mapOf(alice to "Alice")
        val theirs = message("0x1", "hello", alice)
        fun out(text: String, step: SendStep) = OutgoingMessage(1, key, ChatDraft(text), 100, step)
        assertEquals(RowLine("hello"), rowLine(theirs, false, me, names))
        assertEquals(RowLine("Alice: hello"), rowLine(theirs, true, me, names))
        assertEquals(RowLine("You: hi"), rowLine(message("0x2", "hi"), false, me, names))
        val waiting = out("on its way", SendStep.Started)
        assertEquals(RowLine("You: on its way"), rowLine(theirs, false, me, names, outgoing = listOf(waiting)))
        assertEquals(RowLine("Draft: so", RowLine.Kind.Draft), rowLine(theirs, false, me, names, " so\n", outgoing = listOf(waiting)))
        val failed = out("lost", SendStep.Failed("", unsure = false))
        assertEquals(RowLine("Not sent: lost", RowLine.Kind.NotSent), rowLine(theirs, false, me, names, "so", outgoing = listOf(failed, waiting)))
        assertEquals("Perhaps not sent: lost", rowLine(null, false, me, names, outgoing = listOf(out("lost", SendStep.Failed("", unsure = true)))).text)
    }

    @Test
    fun thePeopleToWriteToAreThoseInvitedFollowedOrNamed() {
        val carol = "0xcccc000000000000000000000000000000000004"
        val dave = "0xdddd000000000000000000000000000000000005"
        val rows = listOf(
            InviteRow(null, bob, "Newbie", pending = false),
            InviteRow(SentInvite("Zoe", dave, "code", "0x1", 230, 1), dave, "Invite", pending = false),
        )
        val people = mapOf(
            alice to Person(alice, "alice", following = true), carol to Person(carol, following = true),
            dave to Person(dave, "Spam", blocked = true), me to Person(me, "Me"),
        )
        assertEquals("by name, those without one last", listOf(alice, bob, carol), peopleToWrite(rows, people, me, mapOf(alice to "alice", bob to "@Bob", me to "Me")))
    }
}
