package io.github.truongfelix.idenanode

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant

/*
 * My ads: the ads this identity makes, as the desktop's Ads pages make them (formats in AdFormats.kt). A draft stays
 * on the phone; its review is an oracle voting with the desktop's settings ("Is this ad appropriate?", Approve or
 * Reject); once approved, the ad goes into the identity's profile with its audience, and each burn shows it for a day
 * (4320 blocks) to the identities of that audience.
 */

/** The longest title and description, as the desktop's form. */
const val AD_TITLE_MAX = 40
const val AD_DESC_MAX = 70

/** The thumbnail's and the picture's box in pixels, as the desktop sends them. */
const val AD_THUMB_SIZE = 80
const val AD_MEDIA_SIZE = 320

/** The review fee the desktop starts from, paid to the oracles. */
val DEFAULT_REVIEW_FEE = BigDecimal(100)

/** The languages an audience can name: the desktop's, by code. */
val AD_LANGUAGES = listOf(
    "en", "id", "fr", "de", "es", "ru", "zh", "ko", "hr", "hi", "uk", "sr", "ro", "it", "pt", "pl", "sl", "tr", "bg", "sv", "ja", "el",
)

/** The systems an audience can name, as the desktop's: code and name. */
val AD_OSES = listOf("windows" to "Windows", "macos" to "macOS", "linux" to "Linux", "ios" to "iOS", "android" to "Android")

/** An ad made on this phone: its texts, and once sent to review its [cid] on IPFS and its review voting ([contract]). */
data class AdDraft(
    val id: String,
    val title: String = "",
    val desc: String = "",
    val url: String = "",
    val created: Long = 0,
    val cid: String = "",
    val contract: String = "",
)

private val AD_LINK = Regex("^(https?://[^\\s/]+\\S*|dna:\\S+)$", RegexOption.IGNORE_CASE)

/** The parts of the ad's form. */
enum class AdField { Title, Description, Link, Picture }

/** What keeps [draft] from going to review, by field in the order of the form; empty when it can go. */
fun adFieldProblems(draft: AdDraft, hasPicture: Boolean): Map<AdField, String> = buildMap {
    val title = draft.title.trim()
    val desc = draft.desc.trim()
    val url = draft.url.trim()
    if (title.isEmpty()) put(AdField.Title, t(R.string.ads_write_title)) else if (title.length > AD_TITLE_MAX) put(AdField.Title, t(R.string.ads_title_max, AD_TITLE_MAX))
    if (desc.isEmpty()) put(AdField.Description, t(R.string.ads_write_description)) else if (desc.length > AD_DESC_MAX) put(AdField.Description, t(R.string.ads_desc_max, AD_DESC_MAX))
    if (url.isEmpty()) put(AdField.Link, t(R.string.ads_write_link)) else if (!AD_LINK.matches(url)) put(AdField.Link, t(R.string.ads_link_format))
    // The ad would show without its button, and it cannot be changed after the review.
    else if (!url.startsWith("dna:", ignoreCase = true) && adWebLink(url) == null) put(AdField.Link, t(R.string.ads_link_not_opened))
    if (!hasPicture) put(AdField.Picture, t(R.string.ads_choose_picture_problem))
}

/** The problems of [adFieldProblems] alone. */
fun adProblems(draft: AdDraft, hasPicture: Boolean): List<String> = adFieldProblems(draft, hasPicture).values.toList()

private val BARE_ADDRESS = Regex("^[\\p{L}\\p{N}-]+(\\.[\\p{L}\\p{N}-]+)*\\.\\p{L}{2,}(:\\d+)?([/?#]\\S*)?$")

/** "https://example.com" for an address written without it ("example.com"), else null. */
fun completedLink(url: String): String? = url.trim().takeIf(BARE_ADDRESS::matches)?.let { "https://$it" }

/** Whether nothing was written in [draft]: a new ad left so is not kept. */
fun isBlankAd(draft: AdDraft, hasPicture: Boolean): Boolean = !hasPicture && draft.title.isBlank() && draft.desc.isBlank() && draft.url.isBlank()

/**
 * The review voting of the ad [cid] titled [adTitle]: the desktop's ad review, its fee [reviewFee] sent at launch.
 * [params]: the desktop's settings; shorter ones only for a test network (as the desktop's dev builds).
 */
fun adReviewForm(adTitle: String, cid: String, reviewFee: BigDecimal, params: AdVotingParams = AD_REVIEW_PARAMS) = NewVotingForm(
    title = AD_REVIEW_TITLE,
    desc = adTitle.trim(),
    options = listOf("Approve", "Reject"),
    startNow = true,
    votingDuration = params.votingDuration,
    countingDuration = params.publicVotingDuration,
    committeeSize = params.committeeSize,
    quorum = params.quorum.toInt(),
    winnerThreshold = Majority.Simple.percent,
    freeVoting = true,
    ownerFee = 0,
    // Sent with the launch, as the desktop's review fee; the contract keeps it as a rewards fund only with an owner fee.
    rewardsFund = reviewFee,
    adCid = cid,
)

/** Where an ad is on its way, and the one next step each offers. */
enum class AdStageKind { Draft, ReviewNotStarted, InReview, Approved, Rejected, Showing, NotShowing }

data class AdStage(val kind: AdStageKind, val text: String)

/** One step of an ad's way: passed, the one it is at, held until something is done, ended there, or still to come. */
enum class AdStep { Done, Current, Held, Failed, Next }

/** The four steps of an ad's way (draft, review, approved, showing) at [stage]. */
fun adSteps(stage: AdStageKind): List<AdStep> {
    val (at, step) = when (stage) {
        AdStageKind.Draft -> 0 to AdStep.Current
        AdStageKind.ReviewNotStarted -> 1 to AdStep.Held
        AdStageKind.InReview -> 1 to AdStep.Current
        AdStageKind.Rejected -> 1 to AdStep.Failed
        AdStageKind.Approved -> 2 to AdStep.Current
        AdStageKind.Showing -> 3 to AdStep.Current
        AdStageKind.NotShowing -> 3 to AdStep.Held
    }
    return List(4) { if (it < at) AdStep.Done else if (it == at) step else AdStep.Next }
}

/**
 * The stage of an ad: a draft without a review voting ([contract] empty); in the profile, showing while it has burns
 * of the last day ([burnt]); else by its review: approved, rejected (over without approval, or without a winner), not started, or in
 * review ([voting], its state and dates). [gone]: the voting was terminated and nothing of it is left to read.
 */
fun adStage(contract: String, voting: OracleVoting?, review: AdReview?, inProfile: Boolean, burnt: BigDecimal, now: Instant, gone: Boolean = false): AdStage = when {
    inProfile && burnt.signum() > 0 -> AdStage(AdStageKind.Showing, t(R.string.ads_stage_showing, idna(burnt.toPlainString())))
    inProfile -> AdStage(AdStageKind.NotShowing, t(R.string.ads_stage_not_showing))
    contract.isEmpty() -> AdStage(AdStageKind.Draft, t(R.string.ads_stage_draft))
    review?.approved == true -> AdStage(AdStageKind.Approved, t(R.string.ads_stage_approved))
    review?.over == true -> AdStage(AdStageKind.Rejected, t(R.string.ads_stage_rejected))
    // Over without a winner: the contract stores no result, and [review] cannot be read.
    gone || voting != null && voting.state in CLOSED_STATES && voting.result == null -> AdStage(AdStageKind.Rejected, t(R.string.ads_stage_no_decision))
    voting == null -> AdStage(AdStageKind.InReview, t(R.string.ads_stage_in_review))
    voting.state == VotingState.PENDING -> AdStage(AdStageKind.ReviewNotStarted, t(R.string.ads_stage_not_started))
    else -> AdStage(AdStageKind.InReview, t(R.string.ads_stage_in_review_progress, reviewProgress(voting, now)))
}

/** What an ad's running review waits for, and when. */
private fun reviewProgress(voting: OracleVoting, now: Instant): String = when (voting.state) {
    VotingState.OPEN, VotingState.VOTED -> voting.votingEnd?.let { t(R.string.ads_secret_voting_ends, timeUntil(now, it)) } ?: t(R.string.ads_secret_voting)
    VotingState.COUNTING -> voting.countingEnd?.let { t(R.string.ads_counting_ends, timeUntil(now, it)) } ?: t(R.string.ads_counting)
    VotingState.CAN_BE_PROLONGED -> t(R.string.ads_too_few_votes)
    else -> votingStateText(voting.state)
}

/**
 * Whether an ad for [other] competes with one for [mine]: one viewer can be shown both, as the desktop's
 * canReachSameViewer (idena-desktop #77). Their languages and systems meet (the same, or one left open); a minimum
 * age or stake never keeps two ads apart (a viewer above both minimums meets both).
 */
fun competes(other: AdTarget, mine: AdTarget): Boolean =
    meets(other.language, mine.language) && meets(other.os, mine.os)

/** A language or system left open takes any viewer; two set ones meet only when they are the same. */
private fun meets(a: String, b: String): Boolean = a.isEmpty() || b.isEmpty() || a.equals(b, ignoreCase = true)

/** The other ads competing with [cid] for [target]: how many, and the most burnt for one of them over the last day. */
data class Competition(val ads: Int, val topBurn: BigDecimal?)

/** The [Competition] of [cid] for [target] among the approved [burns] (one per ad and author, as [rankedBurns] gives). */
fun competition(burns: List<AdBurn>, cid: String, target: AdTarget): Competition {
    val others = burns.filter { it.cid != cid && competes(it.target, target) }
    val perAd = others.groupBy { it.address.lowercase() to it.cid }.values.map { list -> list.maxOf { it.amount.toBigDecimalOrNull() ?: BigDecimal.ZERO } }
    return Competition(perAd.size, perAd.maxOrNull())
}

/** "2 competitors · top burn 300 iDNA", or that no other ad competes. */
fun competitionText(c: Competition): String =
    if (c.ads == 0) t(R.string.ads_no_competition) else
        tp(R.plurals.ads_competitors, c.ads, c.ads, idna(c.topBurn!!.toPlainString()))

/**
 * What a burn for [cid] shown to [target] meets, from the approved [burns] of the last day: the [competition], what
 * [me] already burnt for this ad and audience ([already]: the node adds a new burn to it), and the scores ([adScore])
 * of the competing ads, the best first.
 */
class BurnHelp(burns: List<AdBurn>, me: String, cid: String, private val target: AdTarget) {
    val competition: Competition = competition(burns, cid, target)
    val already: BigDecimal = burntFor(burns.filter { it.target == target }, me, cid)
    private val weight = adScore(AdBurn(me, "1", cid, target))
    private val scores = burns.filter { it.cid != cid && competes(it.target, target) }
        .groupBy { it.address.lowercase() to it.cid }.values.map { ad -> ad.maxOf(::adScore) }.sortedDescending()

    /** The least whole iDNA to burn now to rank [place] (1 the first) before all but [place] - 1 of them; null when any burn does. */
    fun toRank(place: Int): BigDecimal? {
        val score = scores.getOrNull(place - 1) ?: return null
        val above = score.divide(weight, 18, RoundingMode.UP) - already
        return if (above.signum() < 0) null else above.setScale(0, RoundingMode.FLOOR) + BigDecimal.ONE
    }

    /** The place the ad would have with [amount] more burnt, an equal score counting as before it. */
    fun rankWith(amount: BigDecimal): Int = 1 + scores.count { it >= (already + amount) * weight }
}

/** The iDNA [address] burnt for [cid] over the last day, from bcn_burntCoins' items. */
fun burntFor(burns: List<AdBurn>, address: String, cid: String): BigDecimal =
    burns.filter { it.cid == cid && it.address.equals(address, ignoreCase = true) }
        .fold(BigDecimal.ZERO) { sum, burn -> sum + (burn.amount.toBigDecimalOrNull() ?: BigDecimal.ZERO) }

/** The profile list with the ad [entry]: an earlier entry of the same ad is replaced (its audience changes). */
fun withProfileEntry(entries: List<ProfileEntry>, entry: ProfileEntry): List<ProfileEntry> {
    val at = entries.indexOfFirst { it.cid == entry.cid }
    return if (at < 0) entries + entry else entries.toMutableList().apply { set(at, entry) }
}

/** The audience the profile's [entry] names, null when it cannot be read. */
fun entryTarget(entry: ProfileEntry): AdTarget? =
    if (entry.target.isEmpty()) AdTarget() else runCatching { decodeTarget(hexToBytes(entry.target)) }.getOrNull()

/** "French · Android · age 5+ · stake 100+ iDNA", or "Anyone" for an open audience. */
fun audienceText(target: AdTarget): String = listOfNotNull(
    target.language.takeIf { it.isNotEmpty() }?.let { languageName(it) },
    target.os.takeIf { it.isNotEmpty() }?.let { os -> AD_OSES.firstOrNull { it.first == os }?.second ?: os },
    target.age.takeIf { it > 0 }?.let { t(R.string.ads_audience_age, it) },
    target.stake.takeIf { it > 0 }?.let { t(R.string.ads_audience_stake, it) },
).joinToString(" · ").ifEmpty { t(R.string.ads_audience_anyone) }

/** "anyone", or "its audience (French · Android)". */
fun audiencePhrase(target: AdTarget): String =
    if (target == AdTarget()) t(R.string.ads_audience_anyone_lower) else t(R.string.ads_audience_its, audienceText(target))

/** The language [code] named in the app's language ("French", "Français"), else the code. */
fun languageName(code: String): String {
    val inLanguage = java.util.Locale.forLanguageTag(t(R.string.ads_language_names_in))
    return java.util.Locale.forLanguageTag(code).getDisplayLanguage(inLanguage)
        .replaceFirstChar { it.titlecase(inLanguage) }.ifEmpty { code }
}

/** What can be done with an ad from the list. */
enum class AdAction { Preview, Edit, Delete, SendToReview, StartReview, SeeVoting, Show, BurnMore, CopyAsDraft, RemoveFromProfile }

/** The one next step an ad's card offers, as its button. */
fun mainAction(stage: AdStageKind): Pair<String, AdAction> = when (stage) {
    AdStageKind.Draft -> t(R.string.ads_action_send_to_review) to AdAction.SendToReview
    AdStageKind.ReviewNotStarted -> t(R.string.ads_action_start_review) to AdAction.StartReview
    AdStageKind.InReview -> t(R.string.ads_action_see_voting) to AdAction.SeeVoting
    AdStageKind.Approved -> t(R.string.ads_action_show) to AdAction.Show
    AdStageKind.Rejected -> t(R.string.ads_action_copy_as_draft) to AdAction.CopyAsDraft
    AdStageKind.Showing -> t(R.string.ads_action_burn_more) to AdAction.BurnMore
    AdStageKind.NotShowing -> t(R.string.ads_action_show_again) to AdAction.Show
}

/**
 * The card's ⋮ menu: the preview, editing a draft, its voting, deleting a draft or a rejected ad (only the phone's
 * copy: nothing is sent), and taking a campaign (an ad in the profile) out of the profile. An ad with a review running
 * or approved keeps its copy, which holds its voting.
 */
fun menuActions(stage: AdStageKind, onPhone: Boolean, hasVoting: Boolean): List<Pair<String, AdAction>> = buildList {
    add(t(R.string.ads_preview) to AdAction.Preview)
    if (onPhone && stage == AdStageKind.Draft) add(t(R.string.ads_action_edit) to AdAction.Edit)
    if (hasVoting && stage != AdStageKind.InReview) add(t(R.string.ads_action_see_voting) to AdAction.SeeVoting)
    if (onPhone && (stage == AdStageKind.Draft || stage == AdStageKind.Rejected)) add(t(R.string.common_delete) to AdAction.Delete)
    if (stage == AdStageKind.Showing || stage == AdStageKind.NotShowing) add(t(R.string.ads_action_remove_from_profile) to AdAction.RemoveFromProfile)
}

/** The profile list without the campaign [entry]: its content, voting and audience name it (the author does not). */
fun withoutProfileEntry(entries: List<ProfileEntry>, entry: ProfileEntry): List<ProfileEntry> =
    entries.filterNot { it.cid == entry.cid && it.contract == entry.contract && it.target == entry.target }

/** What the removal confirmation says: what changes for the campaign [title], and the [fees]. */
fun removeConfirmText(title: String, fees: BigDecimal): String =
    t(R.string.ads_remove_confirm, title) + "\n\n" + t(R.string.ads_fees_about, fee(fees))

/** What sending an ad to review takes from the balance, in iDNA. */
data class ReviewCosts(val reviewFee: BigDecimal, val deposit: BigDecimal, val stake: BigDecimal, val storeFee: BigDecimal, val deployFee: BigDecimal) {
    val total: BigDecimal
        get() = reviewFee + deposit + stake + storeFee + deployFee
}

/**
 * What the confirmation says before sending the ad [title] to review with [form] (its periods); with [balance] below the
 * total, why it cannot.
 */
fun reviewConfirmText(title: String, costs: ReviewCosts, balance: BigDecimal, form: NewVotingForm): String = buildString {
    append(
        t(
            R.string.ads_review_confirm,
            title.trim(),
            AD_REVIEW_TITLE,
            durationText(form.votingDuration),
            durationText(maxOf(form.countingDuration, MIN_COUNTING_BLOCKS)),
            exactIdna(costs.reviewFee),
            exactIdna(costs.deposit),
            exactIdna(costs.stake),
            fee(costs.storeFee),
            fee(costs.deployFee),
            exactIdna(costs.total),
            idna(balance.toPlainString()),
        ),
    )
    if (costs.total > balance) append("\n\n" + t(R.string.ads_review_balance_too_low))
}

/**
 * What the confirmation says before showing the ad [title] to [target] with a burn of [amount]: the profile change
 * first when it is needed ([profileFees] > 0), then the burn and the fees.
 */
fun showConfirmText(title: String, target: AdTarget, amount: BigDecimal, profileChange: Boolean, fees: BigDecimal): String = buildString {
    append(t(R.string.ads_show_confirm, title.trim(), audiencePhrase(target), exactIdna(amount)))
    if (profileChange) append("\n\n" + t(R.string.ads_show_confirm_profile))
    append("\n\n" + t(R.string.ads_fees_about, fee(fees)))
}
