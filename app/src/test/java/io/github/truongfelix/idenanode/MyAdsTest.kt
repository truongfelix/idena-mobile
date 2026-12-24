package io.github.truongfelix.idenanode

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.math.BigDecimal
import java.nio.file.Files
import java.time.Instant

class MyAdsTest {
    private val now = Instant.parse("2026-10-11T10:00:00Z")
    private val ready = AdDraft("a", title = "Fresh bread", desc = "Warm loaves every morning", url = "https://example.com")

    @Test
    fun anAdGoesToReviewWithTheDesktopsLimits() {
        assertEquals(emptyList<String>(), adProblems(ready, hasPicture = true))
        assertEquals(
            listOf("Write a title.", "Write a description.", "Write a link.", "Choose a picture."),
            adProblems(AdDraft("b"), hasPicture = false),
        )
        assertEquals(
            listOf("The title has at most 40 characters.", "The description has at most 70 characters."),
            adProblems(ready.copy(title = "t".repeat(41), desc = "d".repeat(71)), hasPicture = true),
        )
        // Exactly the limits pass; the desktop's dna: links too.
        assertEquals(emptyList<String>(), adProblems(ready.copy(title = "t".repeat(40), desc = "d".repeat(70), url = "dna://vote/v1?x=1"), true))
        assertEquals(listOf("The link starts with https://, http:// or dna:."), adProblems(ready.copy(url = "example.com"), true))
    }

    @Test
    fun theReviewVotingIsTheDesktops() {
        val form = adReviewForm(" Fresh bread ", "bafkreiad", BigDecimal(100))
        val fact = JSONObject(String(hexToBytes(factHex(form)), Charsets.UTF_8))
        assertEquals("Is this ad appropriate?", fact.getString("title"))
        assertEquals("Fresh bread", fact.getString("desc"))
        assertEquals("bafkreiad", fact.getString("adCid"))
        assertEquals("""[{"id":0,"value":"Approve"},{"id":1,"value":"Reject"}]""", fact.getJSONArray("options").toString())
        val args = deployArgs(form, now)
        fun arg(i: Int) = args.getJSONObject(i).getString("value")
        assertEquals(now.epochSecond.toString(), arg(1))
        assertEquals(listOf("4320", "4320", "51", "1", "300", "0", "0"), (2..8).map(::arg))
        assertTrue(launchesAtOnce(form))
        // Another voting's fact has no adCid.
        assertFalse(JSONObject(String(hexToBytes(factHex(form.copy(adCid = ""))), Charsets.UTF_8)).has("adCid"))
    }

    private val fact = bytesToHex("""{"title":"Is this ad appropriate?","desc":"Fresh bread","options":[]}""".toByteArray())

    private fun voting(state: String, vararg fields: Pair<String, Any>): OracleVoting {
        val json = JSONObject(
            """{"contractAddress": "0xC0", "author": "0xME", "balance": "0", "fact": "$fact", "state": "$state", "committeeSize": 300,
               "quorum": 1, "winnerThreshold": 51, "ownerFee": 0, "isOracle": false}""",
        )
        fields.forEach { (name, value) -> json.put(name, value) }
        return parseVoting(json)
    }

    @Test
    fun anAdsStageComesFromItsReviewAndBurns() {
        fun stage(contract: String = "0xc0", voting: OracleVoting? = null, review: AdReview? = null, inProfile: Boolean = false, burnt: String = "0") =
            adStage(contract, voting, review, inProfile, BigDecimal(burnt), now)
        assertEquals(AdStage(AdStageKind.Draft, "Draft"), stage(contract = ""))
        assertEquals(AdStageKind.ReviewNotStarted, stage(voting = voting(VotingState.PENDING)).kind)
        assertEquals(
            AdStage(AdStageKind.InReview, "In review · secret voting ends in 5 h"),
            stage(voting = voting(VotingState.OPEN, "estimatedVotingFinishTime" to "2026-10-11T15:30:00Z")),
        )
        assertEquals("In review · counting ends in 20 h", stage(voting = voting(VotingState.COUNTING, "estimatedPublicVotingFinishTime" to "2026-10-12T06:00:00Z")).text)
        assertEquals("In review · too few votes: prolong it on its page", stage(voting = voting(VotingState.CAN_BE_PROLONGED)).text)
        assertEquals(AdStage(AdStageKind.Approved, "Approved: ready to show"), stage(review = AdReview(over = true, approved = true)))
        assertEquals(AdStageKind.Rejected, stage(review = AdReview(over = true, approved = false)).kind)
        // Over without a winner (the contract then stores no result), or terminated with nothing left: no more in review.
        val undecided = AdStage(AdStageKind.Rejected, "The review ended without a decision")
        assertEquals(undecided, stage(voting = voting(VotingState.ARCHIVE)))
        assertEquals(undecided, stage(voting = voting(VotingState.TERMINATED)))
        assertEquals(undecided, adStage("0xc0", null, null, false, BigDecimal.ZERO, now, gone = true))
        // A result the review could not be read for is not "without a decision".
        assertEquals(AdStageKind.InReview, stage(voting = voting(VotingState.ARCHIVE, "result" to 0)).kind)
        // A review still running is no verdict.
        assertEquals(AdStageKind.InReview, stage(review = AdReview(over = false, approved = false)).kind)
        assertEquals(AdStage(AdStageKind.Showing, "Showing · 120 iDNA burned in 24 h"), stage(inProfile = true, burnt = "120"))
        assertEquals(AdStageKind.NotShowing, stage(inProfile = true).kind)
    }

    @Test
    fun eachStageOffersOneNextStep() {
        assertEquals("Send to review…" to AdAction.SendToReview, mainAction(AdStageKind.Draft))
        assertEquals(AdAction.Show, mainAction(AdStageKind.Approved).second)
        assertEquals(AdAction.CopyAsDraft, mainAction(AdStageKind.Rejected).second)
        assertEquals(AdAction.BurnMore, mainAction(AdStageKind.Showing).second)
        assertEquals(listOf(AdAction.Preview, AdAction.Edit, AdAction.Delete), menuActions(AdStageKind.Draft, onPhone = true, hasVoting = false).map { it.second })
        assertEquals(listOf(AdAction.Preview, AdAction.SeeVoting, AdAction.Delete), menuActions(AdStageKind.Rejected, true, true).map { it.second })
        // An ad in review or approved keeps its copy: it holds the voting.
        assertEquals(listOf(AdAction.Preview), menuActions(AdStageKind.InReview, true, true).map { it.second })
        assertEquals(listOf(AdAction.Preview, AdAction.SeeVoting), menuActions(AdStageKind.Approved, true, true).map { it.second })
        // A campaign (in the profile) can leave it, also one made elsewhere.
        assertEquals(
            listOf(AdAction.Preview, AdAction.SeeVoting, AdAction.RemoveFromProfile),
            menuActions(AdStageKind.Showing, onPhone = false, hasVoting = true).map { it.second },
        )
        assertEquals(AdAction.RemoveFromProfile, menuActions(AdStageKind.NotShowing, true, true).last().second)
    }

    @Test
    fun otherAdsCompeteWhenOneViewerCanBeShownBoth() {
        val mine = AdTarget(language = "fr", os = "android", age = 3, stake = 100)
        assertTrue(competes(AdTarget(), mine))
        assertTrue(competes(AdTarget(language = "FR"), mine))
        assertTrue(competes(AdTarget(language = "fr", os = "android", age = 9, stake = 500), mine))
        assertTrue(competes(mine, AdTarget()))
        assertFalse(competes(AdTarget(language = "fr", os = "ios"), mine))
        assertFalse(competes(AdTarget(language = "de"), mine))
        assertFalse(competes(AdTarget(language = "de", os = "ios", age = 9, stake = 500), mine))
        val burns = listOf(
            AdBurn("0xA", "50", "bafkreimine", AdTarget()),
            AdBurn("0xB", "300", "bafkreiother", AdTarget()),
            AdBurn("0xB", "20", "bafkreiother", AdTarget(language = "fr")),
            AdBurn("0xC", "70", "bafkreithird", AdTarget(language = "de", os = "ios", age = 9, stake = 500)),
        )
        assertEquals(Competition(1, BigDecimal(300)), competition(burns, "bafkreimine", mine))
        assertEquals("1 competitor · top burn 300 iDNA in 24 h", competitionText(competition(burns, "bafkreimine", mine)))
        assertEquals("No other ad competes for this audience.", competitionText(Competition(0, null)))
        assertEquals(BigDecimal(50), burntFor(burns, "0xa", "bafkreimine"))
    }

    @Test
    fun theProfileKeepsOneEntryPerAd() {
        val one = ProfileEntry("bafkreione", "", "0x1", "0xme")
        val two = ProfileEntry("bafkreitwo", "", "0x2", "0xme")
        assertEquals(listOf(one, two), withProfileEntry(listOf(one), two))
        val narrower = two.copy(target = targetHex(AdTarget(language = "fr")))
        assertEquals(listOf(one, narrower), withProfileEntry(listOf(one, two), narrower))
    }

    @Test
    fun aCampaignLeavesTheProfileAlone() {
        // The devnet god's profile (2026-10-16): two entries with one cid and their own votings, then campaign A.
        val english = targetHex(AdTarget(language = "en"))
        val ctl1 = ProfileEntry("bafkreiempty", english, "0xc1", "0xme")
        val ctl2 = ProfileEntry("bafkreiempty", english, "0xc2", "0xme")
        val a = ProfileEntry("bafkreia", english, "0xa", "0xme")
        assertEquals(listOf(ctl1, a), withoutProfileEntry(listOf(ctl1, ctl2, a), ctl2))
        assertEquals(listOf(ctl1, ctl2), withoutProfileEntry(listOf(ctl1, ctl2, a), a.copy(author = "0xother")))
        assertEquals(emptyList<ProfileEntry>(), withoutProfileEntry(listOf(a), a))
        // Another audience is another entry.
        assertEquals(listOf(a), withoutProfileEntry(listOf(a), a.copy(target = "")))
        assertEquals(
            "Take “Fresh bread” out of your profile? No app shows it any more; the iDNA already burned for it stays burned." +
                "\n\nFees: about 0.29 iDNA.",
            removeConfirmText("Fresh bread", BigDecimal("0.2835")),
        )
    }

    @Test
    fun theConfirmationsListEveryCost() {
        val costs = ReviewCosts(BigDecimal(100), BigDecimal(5000), BigDecimal("0.003"), BigDecimal("4.2"), BigDecimal("0.123"))
        assertEquals(
            "Send “Fresh bread” to review? Oracles answer “Is this ad appropriate?” (Approve or Reject) in a secret voting of " +
                "1 day, then the votes are counted for 1 day. The ad can no longer be changed.\n\nIt takes from your balance:" +
                "\n• review fee: 100 iDNA, for the oracles who vote" +
                "\n• deposit: 5000 iDNA, back when the voting ends" +
                "\n• stake: 0.003 iDNA, half back when the voting is terminated, the other half burned" +
                "\n• storing the ad on IPFS: about 4.20 iDNA" +
                "\n• fees: about 0.13 iDNA, and a small one to launch the voting" +
                "\nTotal: about 5104.326 iDNA of your 6240 iDNA.",
            reviewConfirmText("Fresh bread", costs, BigDecimal(6240), adReviewForm("Fresh bread", "bafkreiad", BigDecimal(100))),
        )
        assertTrue(reviewConfirmText("Fresh bread", costs, BigDecimal(5000), adReviewForm("Fresh bread", "bafkreiad", BigDecimal(100))).endsWith("Your balance is too low for this review."))
        val short = adReviewForm("Fresh bread", "bafkreiad", BigDecimal(100), AdVotingParams(15, 100, 1, 300))
        assertTrue(reviewConfirmText("Fresh bread", costs, BigDecimal(6240), short).contains("secret voting of 5 min, then the votes are counted for 33 min."))
        assertEquals(
            "Show “Fresh bread” for 24 h to its audience (French · Android · age 5+)? It burns 100 iDNA: the coins are " +
                "destroyed. The ad then ranks against the other ads by the iDNA burned for it over the last 24 h; burn again to " +
                "keep it shown.\n\nFirst the ad and its audience are added to your profile: stored on IPFS, then a " +
                "profile change.\n\nFees: about 0.52 iDNA.",
            showConfirmText("Fresh bread", AdTarget("fr", 5, "android"), BigDecimal(100), true, BigDecimal("0.511")),
        )
        assertTrue(showConfirmText("Fresh bread", AdTarget(), BigDecimal(1), false, BigDecimal.ONE).startsWith("Show “Fresh bread” for 24 h to anyone?"))
    }

    @Test
    fun draftsAreKeptOnThePhone() {
        val store = AdDraftStore(Files.createTempDirectory("ads").toFile())
        val older = AdDraft(AdDraftStore.newId(), "Older", created = 1)
        val newer = AdDraft(AdDraftStore.newId(), "Newer", "line", "https://example.com", created = 2)
        store.save(older)
        store.save(newer, thumb = byteArrayOf(1), media = byteArrayOf(2, 3))
        assertEquals(listOf(newer, older), store.list())
        // A save without pictures keeps them; the review's cid and voting are kept.
        store.save(newer.copy(cid = "bafkreiad", contract = "0xc0"))
        assertEquals("0xc0", store.load(newer.id).contract)
        assertEquals(listOf<Byte>(2, 3), store.media(newer.id)!!.toList())
        store.delete(older.id)
        assertEquals(listOf(newer.id), store.list().map { it.id })
        assertThrows(IllegalArgumentException::class.java) { store.load("../escape") }
    }

    @Test
    fun theFormSaysWhichFieldIsWrong() {
        assertEquals(setOf(AdField.Link), adFieldProblems(ready.copy(url = "example.com"), true).keys)
        for (url in listOf("https://user@example.com/x", "https://example.com./x")) {
            assertEquals("$url: the ad would show without its button", setOf(AdField.Link), adFieldProblems(ready.copy(url = url), true).keys)
        }
        assertEquals(emptySet<AdField>(), adFieldProblems(ready.copy(url = "HTTPS://Example.com:8080/a?b=c"), true).keys)
        assertEquals("https://example.com/a?b=1", completedLink(" example.com/a?b=1 "))
        assertEquals("https://münchen.de", completedLink("münchen.de"))
        listOf("", "example", "https://example.com", "dna://x", "a b.com", "me@example.com", "ftp://example.com").forEach { assertEquals(it, null, completedLink(it)) }
        assertTrue(isBlankAd(AdDraft("a", title = " "), hasPicture = false))
        assertFalse(isBlankAd(AdDraft("a"), hasPicture = true))
        assertFalse(isBlankAd(AdDraft("a", url = "x"), hasPicture = false))
    }

    @Test
    fun theStepsSayWhereAnAdIs() {
        fun steps(stage: AdStageKind) = adSteps(stage).joinToString("") { it.name.take(1) }
        assertEquals("CNNN", steps(AdStageKind.Draft))
        assertEquals("DHNN", steps(AdStageKind.ReviewNotStarted))
        assertEquals("DCNN", steps(AdStageKind.InReview))
        assertEquals("DFNN", steps(AdStageKind.Rejected))
        assertEquals("DDCN", steps(AdStageKind.Approved))
        assertEquals("DDDC", steps(AdStageKind.Showing))
        assertEquals("DDDH", steps(AdStageKind.NotShowing))
    }

    @Test
    fun theBurnHelpRanksAsTheAppsDo() {
        val all = AdTarget()
        val fr = AdTarget(language = "fr")
        val burns = listOf(AdBurn("0xB", "300", "b", all), AdBurn("0xC", "70.5", "c", all), AdBurn("0xD", "10", "d", all), AdBurn("0xE", "9999", "e", AdTarget(language = "de")))
        val open = BurnHelp(burns.filter { it.cid != "e" }, "0xA", "a", all)
        assertEquals(BigDecimal(301), open.toRank(1))
        assertEquals(BigDecimal(11), open.toRank(3))
        assertEquals(null, open.toRank(4))
        // The amounts keep their word, and an equal burn does not pass.
        assertEquals(listOf(1, 2, 3, 4), listOf("301", "300", "11", "10").map { open.rankWith(BigDecimal(it)) })
        // A set language counts 22 times, and the German ad does not meet the French one.
        val french = BurnHelp(burns, "0xA", "a", fr)
        assertEquals(3, french.competition.ads)
        assertEquals(BigDecimal(14), french.toRank(1))
        assertEquals(1, french.rankWith(BigDecimal(14)))
        assertEquals(2, french.rankWith(BigDecimal(13)))
        // What was burnt for the same audience counts, for another one not.
        val more = BurnHelp(burns.filter { it.cid != "e" } + AdBurn("0xa", "100", "a", all) + AdBurn("0xA", "50", "a", fr), "0xA", "a", all)
        assertEquals(BigDecimal(100), more.already)
        assertEquals(BigDecimal(201), more.toRank(1))
        assertEquals(null, more.toRank(2))
        assertEquals(null, BurnHelp(emptyList(), "0xA", "a", all).toRank(1))
        // A set language of theirs weighs too.
        assertEquals(BigDecimal(221), BurnHelp(listOf(AdBurn("0xB", "10", "b", fr)), "0xA", "a", all).toRank(1))
    }

    @Test
    fun theFormNeverTouchesAnAdInReview() {
        val store = AdDraftStore(Files.createTempDirectory("ads").toFile())
        store.edit(AdDraft("a", "One"), byteArrayOf(1), byteArrayOf(2))
        store.edit(AdDraft("a", "Two"))
        assertEquals("Two", store.load("a").title)
        assertEquals(listOf<Byte>(1), store.thumb("a")!!.toList())
        store.save(store.load("a").copy(cid = "bafkreiad", contract = "0xc0"))
        store.edit(AdDraft("a", "Three"), byteArrayOf(9))
        assertEquals(AdDraft("a", "Two", cid = "bafkreiad", contract = "0xc0"), store.load("a"))
        assertEquals(listOf<Byte>(1), store.thumb("a")!!.toList())
    }

    @Test
    fun anAdsLinkOpensAsItIsWritten() {
        assertEquals("example.com" to "https://example.com/a!", adWebLink("https://Example.com/a!")!!.let { it.host to it.address })
        fun address(link: String) = adWebLink(link)?.address
        // Punctuation after a path is the address's own; after the site alone it is dropped.
        assertEquals("https://example.com/a_(b).", address("https://example.com/a_(b)."))
        assertEquals("https://example.com/?q=1!?", address("https://example.com/?q=1!?"))
        assertEquals("https://example.com", address("https://example.com."))
        assertEquals("https://example.com", address("https://example.com”"))
        assertEquals("https://example.com:8080/x", address("https://example.com:8080/x"))
        // What follows would send the browser to another site than the one named.
        listOf(
            "https://bank.com@evil.com/", "https://bank.com\"@evil.com/x", "https://bank.com<@evil.com/x", "https://bank.com\u200B.evil.com/x",
            "https://bank.com\\@evil.com/x", "https://bank.com/a\"@evil.com", "https://bank.com https://evil.com", "x https://bank.com",
        ).forEach { assertEquals(it, null, address(it)) }
    }

    @Test
    fun aDraftGoneOrReviewedIsNotPaidFor() {
        val store = AdDraftStore(Files.createTempDirectory("ads").toFile())
        assertThrows(IOException::class.java) { store.forReview("a") }
        assertThrows(IOException::class.java) { store.keepCid("a", "bafkreiad") }
        assertEquals(emptyList<AdDraft>(), store.list())
        store.save(AdDraft("a", "Bread"))
        store.keepCid("a", "bafkreiad")
        assertEquals(AdDraft("a", "Bread", cid = "bafkreiad"), store.forReview("a"))
        store.save(AdDraft("a", "Bread", cid = "bafkreiad", contract = "0xc0"))
        assertThrows(IOException::class.java) { store.forReview("a") }
        assertThrows(IOException::class.java) { store.keepCid("a", "bafkreiother") }
        assertEquals(AdDraft("a", "Bread", cid = "bafkreiad", contract = "0xc0"), store.load("a"))
    }

    @Test
    fun aResultIsAddedToWhatIsSaid() {
        assertEquals(null, withLines(null, listOf(null)))
        assertEquals("Saved", withLines("Saved", listOf(null)))
        assertEquals("Burned", withLines(null, listOf("Burned")))
        assertEquals("Saved\nBurned\nIn review", withLines("Saved", listOf("Burned", null, "In review")))
    }

    /** What is said of [sent] when the node has only [mined] in a block, and the transactions it was asked for. */
    private fun shown(sent: ShowSent, vararg mined: String): Pair<String, List<String>> {
        val asked = ArrayList<String>()
        return runBlocking {
            showResult("Bread", BigDecimal("5"), sent) { hash ->
                asked += hash
                if (hash in mined) InBlock(5, null) else null
            }
        } to asked
    }

    @Test
    fun aBurnThatFailsAfterTheProfilesChangeSaysBoth() {
        assertEquals("“Bread” is shown for 24 h: 5 iDNA burned." to listOf("0xburn"), shown(ShowSent("0xchange", Result.success("0xburn")), "0xchange", "0xburn"))
        val refused = Result.failure<String>(RpcError("insufficient funds"))
        assertEquals("Not sent: insufficient funds" to emptyList<String>(), shown(ShowSent(null, refused)))
        // The change's block is waited for.
        assertEquals(
            "The audience of “Bread” is now set in your profile, but the burn did not go out. Not sent: insufficient funds" to listOf("0xchange"),
            shown(ShowSent("0xchange", refused), "0xchange"),
        )
        assertEquals(
            "The audience of “Bread” is now set in your profile, and the burn may have gone out. " + SendUnsure().message to listOf("0xchange"),
            shown(ShowSent("0xchange", Result.failure(SendUnsure())), "0xchange"),
        )
        // The node dropped the burn, or both.
        assertEquals(
            "The audience of “Bread” is now set in your profile, but the burn did not go out. Not burned: $NOT_SENT" to listOf("0xburn", "0xchange"),
            shown(ShowSent("0xchange", Result.success("0xburn")), "0xchange"),
        )
        assertEquals("Not burned: $NOT_SENT" to listOf("0xburn", "0xchange"), shown(ShowSent("0xchange", Result.success("0xburn"))))
    }
}
