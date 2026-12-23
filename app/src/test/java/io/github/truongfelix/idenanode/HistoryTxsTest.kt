package io.github.truongfelix.idenanode

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.math.BigDecimal
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class HistoryTxsTest {
    private val me = "0xAa"
    private val you = "0xbb"
    private fun tx(hash: String, type: String = "send", from: String = me, to: String? = you, amount: String = "1", time: Long = 1_766_000_000, payload: String = "0x") =
        HistoryTx(hash, type, payload, from.lowercase(), to?.lowercase(), BigDecimal(amount), BigDecimal("0.01"), 170, time)

    private val refused = ContractReceipt(BigDecimal("0.02"), true, "vote", "voting is not running")

    @Test
    fun tellsWhatEachTypeMoved() {
        assertEquals(TxMove.Sent, tx("1").move(me))
        assertEquals(TxMove.Received, tx("1", from = you, to = me).move(me))
        assertEquals(TxMove.Itself, tx("1", to = me).move(me))
        assertEquals(TxMove.OwnStake, tx("1", "replenishStake", to = me).move(me))
        assertEquals(TxMove.Sent, tx("1", "replenishStake").move(me))
        assertEquals(TxMove.StakeReceived, tx("1", "replenishStake", from = you, to = me).move(me))
        assertEquals(TxMove.Sent, tx("1", "burn", to = null).move(me))
        assertEquals(TxMove.Sent, tx("1", "invite").move(me))
        assertEquals(TxMove.None, tx("1", "submitFlip", to = null, amount = "0").move(me))
        assertEquals(TxMove.None, tx("1", "delegate", amount = "0").move(me))
        // A contract that refused gave the amount back.
        assertEquals(TxMove.Sent, tx("1", "callContract").move(me))
        assertEquals(TxMove.None, tx("1", "callContract").copy(receipt = refused).move(me))
        // The node writes no amount for these, though coins moved.
        assertEquals(TxMove.Untold, tx("1", "activation", from = you, to = me, amount = "0").move(me))
        assertEquals(TxMove.None, tx("1", "activation", to = me, amount = "0").move(me))
        assertEquals(TxMove.Untold, tx("1", "kill", to = null, amount = "0").move(me))
        assertEquals(TxMove.None, tx("1", "killInvitee", amount = "0").move(me))
    }

    @Test
    fun theSignSaysTheDirectionAndNoneWhatStaysTheAccounts() {
        assertEquals("-", tx("1").sign(me))
        assertEquals("+", tx("1", from = you, to = me).sign(me))
        assertEquals("", tx("1", "replenishStake", to = me).sign(me))
        assertEquals("", tx("1", to = me).sign(me))
    }

    @Test
    fun onesOwnStakeTakesFromTheBalanceAndAddsToTheStake() {
        val much = idna("100")
        assertEquals(listOf("Balance: -$much", "Stake: +$much"), tx("1", "replenishStake", to = me, amount = "100").amountLines(me))
        assertEquals(listOf("Stake: +$much"), tx("1", "replenishStake", from = you, to = me, amount = "100").amountLines(me))
        // To someone else's stake: only the balance is this account's.
        assertEquals(listOf("-$much"), tx("1", "replenishStake", amount = "100").amountLines(me))
        assertEquals(emptyList<String>(), tx("1", "kill").amountLines(me))
    }

    @Test
    fun aSmallAmountIsNotShownAsZero() {
        assertEquals("0.00001 iDNA", listAmount(BigDecimal("0.00001000")))
        assertEquals("1.2345 iDNA", listAmount(BigDecimal("1.23456")))
        assertEquals("0 iDNA", listAmount(BigDecimal("0.0")))
    }

    @Test
    fun filtersByWhatAUserLooksFor() {
        fun kinds(tx: HistoryTx) = TxFilter.entries.filter { tx.matches(it, me) }
        assertEquals(listOf(TxFilter.All, TxFilter.Sent), kinds(tx("1")))
        assertEquals(listOf(TxFilter.All, TxFilter.Received), kinds(tx("1", from = you, to = me)))
        // One's own stake is no payment.
        assertEquals(listOf(TxFilter.All, TxFilter.Identity), kinds(tx("1", "replenishStake", to = me)))
        assertEquals(listOf(TxFilter.All, TxFilter.Sent, TxFilter.Identity), kinds(tx("1", "invite")))
        assertEquals(listOf(TxFilter.All, TxFilter.Received, TxFilter.Identity), kinds(tx("1", "activation", from = you, to = me, amount = "0")))
        assertEquals(listOf(TxFilter.All, TxFilter.Contracts), kinds(tx("1", "callContract").copy(receipt = refused)))
    }

    @Test
    fun groupsByTheMonthOfThePhonesPlace() {
        // 2025-12-31 23:30 UTC: already January in Paris.
        val late = tx("1", time = 1_767_223_800)
        val before = tx("2", time = 1_766_000_000)
        assertEquals(listOf(YearMonth.of(2025, 12) to listOf(late, before)), byMonth(listOf(late, before), ZoneOffset.UTC))
        assertEquals(listOf(YearMonth.of(2026, 1), YearMonth.of(2025, 12)), byMonth(listOf(late, before), ZoneId.of("Europe/Paris")).map { it.first })
    }

    @Test
    fun putsThePagesTogether() {
        fun txs(vararg names: String) = names.map { tx(it) }
        fun TxPages.names() = txs.joinToString("") { it.hash }
        val first = TxPages().newest(txs("e", "d"), "t1")
        assertEquals("ed" to "t1", first.names() to first.token)
        // A transaction at the border of two pages comes once.
        val more = first.older(txs("d", "c", "b"), "t2")
        assertEquals("edcb" to "t2", more.names() to more.token)
        // The newest again: the older ones and their token stay.
        val newer = more.newest(txs("f", "e"), "t3")
        assertEquals("fedcb" to "t2", newer.names() to newer.token)
        // So many new ones that they do not meet: a gap would be hidden, so the rest is loaded again.
        val far = more.newest(txs("z", "y"), "t4")
        assertEquals("zy" to "t4", far.names() to far.token)
        // One the chain dropped is no more shown.
        assertEquals("edcb", TxPages(txs("x", "e", "d", "c", "b"), null).newest(txs("e", "d"), "t").names())
        // The page as long as all: its token counts.
        assertEquals("t9", first.newest(txs("f", "e", "d"), "t9").token)
    }

    @Test
    fun theReceiptsKnownStayWhenTheNewestAreReadAgain() {
        val call = tx("1", "callContract")
        val again = TxPages(listOf(call.copy(receipt = refused)), null).newest(listOf(call), null)
        assertEquals(refused, again.txs.single().receipt)
    }

    @Test
    fun readsACommentAsPlainText() {
        assertEquals("Merci !", tx("1", payload = bytesToHex("Merci !".toByteArray())).comment())
        assertNull(tx("1").comment())
        assertNull(tx("1", payload = "0xff").comment())
        assertNull(tx("1", "callContract", payload = bytesToHex("Merci".toByteArray())).comment())
        // Characters that turn the direction of the text are taken out.
        assertEquals("ab", tx("1", payload = bytesToHex("a\u202Eb".toByteArray())).comment())
    }

    @Test
    fun theOpenTransactionIsKeptWhole() {
        val call = tx("1", "callContract", amount = "0.123456789012345678").copy(receipt = refused, tips = BigDecimal("0.5"))
        fun kept(tx: HistoryTx) = openTxFromText(openTxToText(OpenTx(me, tx)))
        assertEquals(OpenTx(me, call), kept(call))
        assertEquals(tx("2", to = null), kept(tx("2", to = null))!!.tx)
        assertEquals("0x01", kept(tx("3", "online", payload = "0x01"))!!.tx.payload)
        assertNull(openTxFromText(""))
    }

    @Test
    fun aHugePayloadOrAnswerDoesNotFillTheSavedState() {
        val huge = "0x" + "61".repeat(3_000_000)
        val stored = openTxToText(OpenTx(me, tx("1", "storeToIpfs", payload = huge).copy(receipt = refused.copy(error = "e".repeat(100_000)))))
        assertTrue(stored.length < 2_000)
        val comment = tx("2", payload = huge)
        assertEquals(MOST_COMMENT + 1, comment.comment()!!.length)
        val kept = openTxToText(OpenTx(me, comment))
        assertTrue(kept.length < 20_000)
        // Still told as cut once read back.
        assertEquals(comment.comment(), openTxFromText(kept)!!.tx.comment())
        // A character of several bytes across the cut is no error, and is never halved.
        val faces = tx("3", payload = bytesToHex(("a" + "\uD83D\uDE00".repeat(5_000)).toByteArray()))
        assertEquals(faces.comment(), openTxFromText(openTxToText(OpenTx(me, faces)))!!.tx.comment())
        assertFalse(faces.comment()!!.last().isHighSurrogate())
        assertFalse(faces.comment()!!.shortened(MOST_COMMENT).last().isHighSurrogate())
    }

    @Test
    fun asksLessAndLessWhileNothingNewComes() {
        var wait = FIRST_WAIT
        assertEquals(listOf(10_000L, 20_000L, 40_000L, 60_000L, 60_000L), List(5) { nextWait(wait, false).also { wait = it } })
        assertEquals(5_000L, nextWait(wait, true))
    }

    @Test
    fun aFileNotWrittenWholeIsTakenBack() = runBlocking {
        var deleted = 0
        assertNull(writeOrDelete({ deleted++; true }) {})
        assertEquals(0, deleted)
        assertEquals(NotWritten(false, "disk full", false), writeOrDelete({ deleted++; true }) { throw IOException("disk full") })
        assertEquals(NotWritten(false, "disk full", true), writeOrDelete({ deleted++; false }) { throw IOException("disk full") })
        assertEquals(2, deleted)
        // Stopped in the middle: taken back all the same.
        var after: NotWritten? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) { after = writeOrDelete({ deleted++; true }) { awaitCancellation() } }
        job.cancel()
        job.join()
        assertEquals(true to false, after!!.stopped to after!!.left)
        assertEquals(3, deleted)
    }

    @Test
    fun aFileOfTheUserNotOpenedYetIsNeverDeleted() {
        var deleted = 0
        // Picked to be written over, and stopped before it was opened: it still has its content.
        assertTrue(takeBack(opened = false, isEmpty = { false }, delete = { deleted++; true }))
        assertEquals(0, deleted)
        assertTrue(takeBack(opened = false, isEmpty = { true }, delete = { deleted++; true }))
        assertFalse(takeBack(opened = true, isEmpty = { false }, delete = { deleted++; false }))
        assertEquals(2, deleted)
    }

    @Test
    fun aCsvCellIsQuotedAndNeverAFormula() {
        assertEquals("plain", csvCell("plain"))
        assertEquals("\"a,b\"", csvCell("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", csvCell("say \"hi\""))
        assertEquals("\"a\nb\"", csvCell("a\nb"))
        assertEquals("'=1+1", csvCell("=1+1"))
        assertEquals("\"'=HYPERLINK(\"\"http://x\"\",\"\"y\"\")\"", csvCell("=HYPERLINK(\"http://x\",\"y\")"))
        listOf("+1", "-1", "@SUM(A1)", "\tx").forEach { assertEquals("'$it", csvCell(it)) }
    }

    @Test
    fun writesTheTransactionsWithExactAmountsAndUtcDates() {
        val lines = transactionsCsv(
            listOf(
                tx("0x1", amount = "0.123456789012345678").copy(tips = BigDecimal("0.5")),
                tx("0x2", from = you, to = me, amount = "100.500"),
                tx("0x3", "replenishStake", to = me, amount = "1000"),
                tx("0x4", "callContract", amount = "5").copy(receipt = refused),
                tx("0x5", "callContract", amount = "5"),
                tx("0x6", "=cmd()", to = null, amount = "0"),
                tx("0x7", to = me),
            ),
            me,
        ).split("\r\n")
        assertEquals("date_utc,type,received_idna,sent_idna,to_own_stake_idna,fee_idna,from,to,epoch,result,note,hash", lines[0])
        assertEquals("2025-12-17T19:33:20Z,send,,0.123456789012345678,,0.51,0xaa,0xbb,170,done,,0x1", lines[1])
        // The other one paid the fee.
        assertEquals("2025-12-17T19:33:20Z,send,100.5,,,,0xbb,0xaa,170,done,,0x2", lines[2])
        assertEquals("2025-12-17T19:33:20Z,replenishStake,,,1000,0.01,0xaa,0xaa,170,done,,0x3", lines[3])
        assertEquals("2025-12-17T19:33:20Z,callContract,,,,0.03,0xaa,0xbb,170,refused,,0x4", lines[4])
        assertEquals("2025-12-17T19:33:20Z,callContract,,5,,0.01,0xaa,0xbb,170,unknown,result and gas not known: the fee is without the gas,0x5", lines[5])
        assertEquals("2025-12-17T19:33:20Z,'=cmd(),,,,0.01,0xaa,,170,done,,0x6", lines[6])
        assertEquals("2025-12-17T19:33:20Z,send,1,1,,0.01,0xaa,0xaa,170,done,,0x7", lines[7])
        assertEquals("", lines[8])
        assertEquals(9, lines.size)
    }

    @Test
    fun readsTheTipAndTheContractsAnswer() {
        val (txs, _) = parseTransactions(JSONObject("""{"transactions": [{"hash": "0x1", "type": "send", "from": "0xaa", "amount": "1", "usedFee": "0.1", "tips": "0.2"}]}"""))
        assertEquals(BigDecimal("0.2"), txs.single().tips)
        val receipt = parseContractReceipt(JSONObject("""{"success": false, "gasCost": "0.02", "method": "vote", "error": "too late"}"""))!!
        assertEquals("vote" to "too late", receipt.method to receipt.error)
    }

    private fun mined(epoch: Int, reward: String, burnt: String = "0") = MiningRow(epoch, 1, BigDecimal(reward), 0, BigDecimal.ZERO, BigDecimal(burnt))

    @Test
    fun theChartHasEveryEpochAndAGapWhereNothingWasRecorded() {
        val columns = chartEpochs(listOf(mined(170, "2"), mined(168, "1", "3"), mined(100, "9")))
        assertEquals(listOf(168, 169, 170), columns.map { it.first })
        assertNull(columns[1].second)
        assertEquals(BigDecimal("-2"), columns[0].second!!.total)
        // One epoch, or only zeros: the total says it.
        assertTrue(chartEpochs(listOf(mined(170, "2"))).isEmpty())
        assertTrue(chartEpochs(listOf(mined(170, "0"), mined(169, "0"))).isEmpty())
        assertTrue(chartEpochs(emptyList()).isEmpty())
        assertEquals((151..170).toList(), chartEpochs((1..170).map { mined(it, "1") }).map { it.first })
    }

    @Test
    fun theChartsLinesAreRoundAndHoldEveryValue() {
        assertEquals(listOf(0.0, 20.0, 40.0, 60.0), chartLines(listOf(41.75, 12.0)))
        assertEquals(listOf(-10.0, 0.0, 10.0, 20.0), chartLines(listOf(-4.0, 20.0)))
        assertEquals(listOf(-2.0, -1.0, 0.0), chartLines(listOf(-2.0)))
        assertEquals(listOf(0.0), chartLines(emptyList()))
        for (values in listOf(listOf(0.00031, 0.0002), listOf(123456.0), listOf(-3.3, 97.0))) {
            val lines = chartLines(values)
            assertTrue(lines.size in 3..6 && 0.0 in lines && lines.first() <= values.min() && lines.last() >= values.max() - 1e-9)
        }
    }

    @Test
    fun addsUpOnlyTheValidationsKnown() {
        fun row(epoch: Int, outcome: CeremonyOutcome, score: Pair<Double, Int>? = null, report: ValidationReport? = null) =
            CeremonyRow(epoch, null, outcome, null, null, score, 0, false, false, report)
        fun report(participated: Boolean, vararg rewards: RewardLine) =
            ValidationReport(participated, true, false, false, "", false, 3, 0.0, 0, 0.0, 0, 0, 0, rewards.toList(), null, BigDecimal.ZERO)
        val sum = ceremonySummary(
            listOf(
                row(5, CeremonyOutcome.Validated, 5.5 to 6, report(true, RewardLine("Staking", BigDecimal("2.5"), BigDecimal.ZERO, ""), RewardLine("Flips", BigDecimal("1"), null, ""))),
                row(4, CeremonyOutcome.NotValidated, 2.0 to 6, report(true, RewardLine("Staking", BigDecimal.ZERO, BigDecimal("4"), "missed"))),
                row(3, CeremonyOutcome.Unknown, 4.0 to 5),
                row(2, CeremonyOutcome.Failed),
                row(1, CeremonyOutcome.NoIdentity, report = report(false)),
                row(0, CeremonyOutcome.Validated),
            ),
        )
        assertEquals(CeremonySummary(2, 3, 11.5, 17, 3, BigDecimal("3.5"), BigDecimal("4"), 2), sum)
        assertNull(ceremonySummary(listOf(row(1, CeremonyOutcome.Validated))).missed)
        assertFalse(ceremonySummary(emptyList()).known > 0)
    }

    @Test
    fun aLossTheNodeDoesNotCountIsStillALoss() {
        fun report(made: Int, staking: String) = parseValidationReport(
            JSONObject(
                """{"participated": true, "penalized": true, "madeFlips": $made, "delegateeReward": {"address": "0xp", "amount": "1.5"},
                "rewards": {"staking": {"earned": "2", "missed": "$staking"}, "flips": {"earned": "0", "missed": null, "reason": "penalty"},
                "extraFlips": {"earned": "0", "missed": null, "reason": "penalty"}, "invitations": {"earned": "0", "missed": null}}}""",
            ),
        )
        assertTrue(report(3, "4").missedMore)
        assertEquals(1, report(3, "4").rewards.count { it.lostUnknown })
        assertEquals(2, report(5, "4").rewards.count { it.lostUnknown })
        // The node gives the reason also to who made no flip: nothing was lost then.
        assertFalse(report(0, "4").missedMore)
        fun sum(vararg reports: ValidationReport) =
            ceremonySummary(reports.mapIndexed { i, r -> CeremonyRow(i, null, CeremonyOutcome.Validated, null, null, null, 0, false, false, r) })
        val both = sum(report(3, "4"), report(0, "1"))
        assertEquals(BigDecimal("5") to true, both.missed to both.missedMore)
        assertEquals(BigDecimal("4") to BigDecimal("3.0"), both.earned to both.toPool)
        assertFalse(sum(report(0, "1")).missedMore)
    }

    @Test
    fun saysWhyAnIdentityWasPenalized() {
        assertEquals("a flip was reported", penaltyText("WrongWords"))
        assertNull(penaltyText("Unknown"))
        assertNull(penaltyText(""))
        assertEquals("SomethingNew", penaltyText("SomethingNew"))
    }
}
