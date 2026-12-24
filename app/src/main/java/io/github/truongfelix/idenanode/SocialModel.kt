package io.github.truongfelix.idenanode

import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

private fun rpc(context: Context) = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))

/** The node's peers, sync and validation period. */
private fun readNode(rpc: NodeRpc): NodeView {
    val sync = rpc.call("bcn_syncing") as JSONObject
    val peers = (rpc.call("net_peers") as? JSONArray)?.length() ?: 0
    return NodeView(
        peers, sync.optBoolean("syncing"), sync.optLong("currentBlock"), sync.optLong("highestBlock"),
        validation = rpc.ceremony().period != "None", wrongTime = sync.optBoolean("wrongTime"),
        epochStart = (rpc.call("dna_epoch") as JSONObject).optLong("startBlock").takeIf { it > 0 },
    )
}

/** A page opened over the tab's lists; Back closes the last one. */
sealed interface SocialPage {
    /** The thread of post [postId], shown at [focusId] (a reply or comment of it) when given. */
    data class Thread(val postId: Long, val focusId: Long? = null) : SocialPage

    /** The profile of [address] (lowercase). */
    data class Profile(val address: String) : SocialPage

    /** The posts of topic [name]. */
    data class Topic(val name: String) : SocialPage

    /** The people followed, or the topics ([topics]). */
    data class Following(val topics: Boolean = false) : SocialPage

    /** The conversation of [key] ([conversationKey]: its participants, the account included; or a group's). */
    data class Chat(val key: String) : SocialPage

    /** Who the conversation of [key] is with, what can be done with it, its pictures ([ChatDetailsView]). */
    data class ChatDetails(val key: String) : SocialPage

    /** A new group ([key] null), or the name and members of the group of [key] ([GroupEditView]). */
    data class GroupEdit(val key: String? = null) : SocialPage

    /** Whom to write to, and the people invited or to invite ([NewMessageView]). */
    data object NewMessage : SocialPage

    /** The conversations hidden on this phone ([HiddenChatsView]). */
    data object HiddenChats : SocialPage

    /** Social settings ([SocialSettingsView]). */
    data object Settings : SocialPage

    /** The community moderators' page (B-308). */
    data object Moderation : SocialPage

    /** The accounts blocked ([BlockedView]). */
    data object Blocked : SocialPage

    /** The accounts muted ([MutedView]). */
    data object Muted : SocialPage

    /** One of the people lists of [address]'s profile ([ProfilePeopleView], B-89). */
    data class People(val address: String, val list: PeopleList) : SocialPage

    /** The hidden words ([HiddenWordsView]). */
    data object HiddenWords : SocialPage

    /** The posts saved ([SavedPostsView]). */
    data object SavedPosts : SocialPage

    /** The posts hidden ([HiddenPostsView]). */
    data object HiddenPosts : SocialPage

    /** The topics blocked ([BlockedTopicsView]). */
    data object BlockedTopics : SocialPage
}

/** The conversation [page] shows, or shows the details of; null for the other pages. */
fun chatOf(page: SocialPage): String? = when (page) {
    is SocialPage.Chat -> page.key
    is SocialPage.ChatDetails -> page.key
    else -> null
}

/** Whether [next], opened over [pages], is the thread of another post than the thread last opened there. */
fun leavesThread(pages: List<SocialPage>, next: SocialPage): Boolean {
    val from = pages.filterIsInstance<SocialPage.Thread>().lastOrNull() ?: return false
    return next is SocialPage.Thread && next.postId != from.postId
}

/** What an open page keeps while another page is opened over it: its place in its list. */
class PageState {
    val list = LazyListState()

    /** Whether a thread was already scrolled to its focus (not again when coming back to it). */
    var focused = false

    /** The replies and comments of a thread folded to one line (with everything under them). */
    val collapsed = androidx.compose.runtime.mutableStateMapOf<Long, Boolean>()
}

/** The tab's lists: the feed, the identity's own profile, the activity on its posts (Notifications) and the messages. */
enum class SocialView { Feed, Me, Activity, Messages }

/** The lists of a profile, as idena.social's profile page has them. */
enum class ProfileTab(@StringRes private val titleId: Int) {
    Posts(R.string.social_tab_posts), Replies(R.string.social_tab_replies), Comments(R.string.social_tab_comments),
    Likes(R.string.social_tab_likes), Tips(R.string.social_tab_tips), Media(R.string.social_tab_media),
    ;

    val title: String
        get() = t(titleId)
}

/**
 * The Social tab's state while the app runs, kept when the Node tab is shown: the scan of idena.social
 * from the node, the feed, the activity on the identity's posts and what is new there, the open pages,
 * and through [sending] the editor's draft and the paid actions.
 *
 * While "Scan blocks" is on, [run] scans the blocks after the newest scanned one up to the node's head,
 * then the history back to the contract's first block (once), then follows the head. On the Node tab it
 * only follows the head, and only when a kind of notification is on. Nothing is scanned while the app is
 * hidden, the node syncs or a validation runs; the first scan also waits for the node's newest blocks.
 */
class SocialModel(private val context: Context, private val scope: CoroutineScope) {
    var cache by mutableStateOf<SocialCache?>(null)
        private set
    // The feed as scanned, before Community moderation: for the moderators' tools ([scannedFeed]).
    var scannedFeed by mutableStateOf<List<SocialPost>>(emptyList())
        private set

    /** Community moderation (off unless turned on): the setting, the contract read on, its decisions. */
    val moderation = SocialModeration(context, scope)

    /** The feed as Community moderation shows it, with its placeholders; empty while its first read holds it. */
    val moderated: ModeratedFeed by derivedStateOf {
        if (moderation.loading) ModeratedFeed(emptyList(), emptyMap())
        else moderatedFeed(scannedFeed, moderation.state, moderation.epoch)
    }

    /** The feed every view reads: moderated ([moderated]); the scanned one with Community moderation off. */
    val feed: List<SocialPost>
        get() = moderated.feed

    /** The identity state and age of the authors (Human, Verified...), read again at each new epoch. */
    val states = mutableStateMapOf<String, AuthorIdentity>()
    private var statesEpochStart: Long? = null

    /** The authors' profiles in the profiles contract ([ContractProfile]), read with [states] and again when one opens. */
    val profiles = mutableStateMapOf<String, ContractProfile>()
    var head by mutableStateOf<Long?>(null)
        private set

    /** What the scan is doing, shown at the top of the tab. */
    var scanStatus by mutableStateOf(t(R.string.social_scan_loading))
        private set

    /** Whether the node is synced and outside a validation: posting needs it. */
    var ready by mutableStateOf(false)
        private set

    /** The node at the last scan step; null when it did not answer ([nodeFailed]) or before it was asked. */
    var node by mutableStateOf<NodeView?>(null)
        private set
    var nodeFailed by mutableStateOf(false)
        private set

    /**
     * The status bar's dot and line, with the node's [peers] as the title row reads them every few seconds: the scan
     * reads them only at each step, minutes apart while it scans. Null [peers]: the scan's.
     */
    fun status(peers: Int?): BarState {
        val view = node?.let { if (peers != null) it.copy(peers = peers) else it }
        return if (view == null && !nodeFailed) BarState(Health.Off, t(R.string.social_bar_connecting)) else scanState(view, scanning, head, cache)
    }
    var scanning by mutableStateOf(SocialStore.isScanning(context))
        private set
    /** The node's account (lowercase), read at each scan step; null before the first. */
    var myAddress by mutableStateOf<String?>(null)
        private set

    /** Whether the app's main screen shows Social. */
    var visible by mutableStateOf(false)

    // The screens on the phone's screen now: the app's own, and the conversations in bubbles ([BubbleActivity]).
    private var screens by mutableIntStateOf(0)
    private var bubbles by mutableIntStateOf(0)

    /** Whether a conversation is open in a bubble, over everything: the questions about it are asked there. */
    val inBubble: Boolean
        get() = bubbles > 0

    // Whether Social is really looked at in the app, and whether its posts and messages are shown anywhere: the whole
    // scan runs only then.
    private val seen: Boolean
        get() = visible && screens > 0
    private val shown: Boolean
        get() = seen || inBubble

    // For [firstLoad]: the scan kept on the phone was read back, the last step failed, the scan waits for the node's
    // newest blocks to start, and the account's messages were looked for in the scan.
    private var restored by mutableStateOf(false)
    private var stepFailed by mutableStateOf(false)
    private var waitsForBlocks by mutableStateOf(false)
    private var chatsRead by mutableStateOf(false)

    /** Whether the feed is empty because its first posts are still being read ([isFirstLoad]), or held by moderation's first read. */
    val firstLoad: Boolean
        get() = moderation.loading && ready && !stepFailed ||
            scannedFeed.isEmpty() && isFirstLoad(restored, ready, scanning, stepFailed, waitsForBlocks, cache?.historyDone == true)

    /** Whether the conversations are missing because the account's messages are still being read ([isFirstChatLoad]). */
    val firstChatLoad: Boolean
        get() = isFirstChatLoad(
            restored, answers = node != null, failed = stepFailed, read = chatsRead, hasScan = cache != null,
            starts = ready && scanning && !waitsForBlocks,
        )

    // The pulls of a list ([refresh]) and those whose read ended: only the scan's own loop reads, one step at a time.
    private var pullsAsked by mutableIntStateOf(0)
    private var pullsRead by mutableIntStateOf(0)

    /** Whether the read asked by a pull goes on: the lists' indicator turns. */
    val refreshing: Boolean
        get() = pullsRead < pullsAsked

    /**
     * Reads the new blocks at once (a pull at the top of a list), also without "Scan blocks": the scan's wait ends, or
     * its step under way ends first. The read ends, well or not, with [refreshing].
     */
    fun refresh() {
        if (!refreshing) pullsAsked++
    }

    /** [refresh], and what the contracts and the node hold for the profile shown ([profileWrites]). */
    fun refreshProfilePage() {
        refresh()
        profileWrites++
    }

    private val saver = ScanSaver { SocialStore.save(context, it) }

    // The scan runs on an IO thread and reads these between two batches.
    private val scanningFlag = AtomicBoolean(scanning)

    // After a post, the new blocks are scanned once even without "Scan blocks".
    private val scanNewOnce = AtomicBoolean(false)
    private var wake by mutableIntStateOf(0)

    // The likes, answers and tips of others on the identity's posts, newest first, before hiding.
    private var allActivity by mutableStateOf<List<ActivityItem>>(emptyList())

    /** The likes, answers and tips of others on the identity's posts, newest first; none hidden ([visibleActivity]). */
    val activity: List<ActivityItem>
        get() = visibleActivity(allActivity, hiding, myAddress)

    /** The kinds of activity that notify. */
    var notify by mutableStateOf(SocialStore.notifyKinds(context))
        private set

    /** The block through which the Activity was seen (the scan's authors block then); null before the first scan. */
    var seenThrough by mutableStateOf(SocialStore.seenThrough(context))
        private set

    /** The block the Activity was seen through when it was opened: what came after shows as new. */
    var highlightAfter by mutableStateOf<Long?>(null)
        private set

    // The block through which news were announced, so that each is announced once.
    private var announcedThrough = seenThrough ?: Long.MAX_VALUE

    /** The in-app notices of new activity, shown by the main screen. */
    val notices = Channel<String>(Channel.CONFLATED)

    /** The conversation just hidden ([hideChat]), for the main screen's "Conversation hidden" bar and its Undo. */
    val hiddenNotices = Channel<String>(Channel.CONFLATED)

    /** The activity of the kinds that notify, not seen yet. */
    val unread: List<ActivityItem>
        get() = newActivity(activity, seenThrough ?: Long.MAX_VALUE, notify)

    // Navigation: the list shown, the open threads and profiles (Back closes the last), each list's place.
    var view by mutableStateOf(SocialView.Feed)

    /** Whose posts the feed shows, in which order ([FeedFilter]). */
    var feedFilter by mutableStateOf(FeedFilter())
        private set

    /** The random picks of the posts whose thread shows an ad ([threadShowsAd]), new at each app start. */
    val adSalt = kotlin.random.Random.nextLong()

    /** What the feed's search bar has; the feed shows what it finds while it has [MIN_SEARCH] characters. */
    var searchQuery by mutableStateOf("")

    /** The People list: names and marks kept on the phone ([Person]). */
    var people by mutableStateOf(SocialStore.people(context))
        private set
    /** The names shown: those given on the phone, else the names claimed in the profiles contract ([mergedNames]). */
    val names: Map<String, String>
        get() = mergedNames(peopleNames(people), shownNames(shownProfiles))

    /** [address]'s name as anyone may see it (a share): the one of its profile, not the one given on this phone. */
    fun publicName(address: String): String =
        profiles[address.lowercase()]?.let { shownProfile(it).shownName } ?: shortAddress(address)

    /** [profile] as shown: a banned account's (Community moderation) without its name, bio and picture; one's own kept. */
    fun shownProfile(profile: ContractProfile): ContractProfile =
        if (profile.address != myAddress && moderation.on && moderation.state.activeBan(profile.address, moderation.epoch) != null)
            profile.copy(name = null, bio = null, picture = null)
        else profile

    /** The profiles read, as shown ([shownProfile]). */
    val shownProfiles: List<ContractProfile>
        get() = profiles.values.map(::shownProfile)

    /** Puts [person] in the People list (or takes it out once it has no name and no mark) and saves the list. */
    fun setPerson(person: Person) {
        people = people.with(person)
        savePeople()
    }

    /**
     * Moves the names of the invitations whose person has an account to the People list ([namesToSocial]); answers [rows]
     * without them. The invitations lose theirs once the list is saved.
     */
    fun moveInviteNames(rows: List<InviteRow>): List<InviteRow> {
        val (next, moved) = namesToSocial(rows, people)
        if (moved.isEmpty()) return rows
        people = next
        scope.launch(Dispatchers.IO) {
            peopleSave.withLock {
                runCatching {
                    SocialStore.setPeople(context, people)
                    InviteStore.rename(context, moved, "")
                }
            }
        }
        return rows.map { row -> if (row.sent?.txHash in moved) row.copy(sent = row.sent?.copy(name = "")) else row }
    }

    /** The names, the people and the topics followed, and what is hidden, as Social's settings export them ([socialListsToJson]). */
    val lists: SocialLists
        get() = SocialLists(people, followedTopics, hidden.words, hidden.posts, hidden.topics, savedPosts)

    /** The transaction hashes of the posts saved, lowercase, the last saved last. */
    var savedPosts by mutableStateOf(SocialStore.savedPosts(context))
        private set

    /** Saves the post, reply or comment of [hash] for later, or takes it out ([save] false). */
    fun setPostSaved(hash: String, save: Boolean) {
        val key = txHashOf(hash) ?: return
        changeSaved(if (save) savedPosts - key + key else savedPosts - key)
    }

    private fun changeSaved(next: List<String>) {
        if (next == savedPosts) return
        savedPosts = next
        scope.launch(Dispatchers.IO) { peopleSave.withLock { runCatching { SocialStore.setSavedPosts(context, savedPosts) } } }
    }

    /** Merges an exported file's lists into these ([mergeLists]) and saves them. */
    fun importLists(imported: SocialLists): ListsImport {
        val result = mergeLists(lists, imported)
        people = result.lists.people
        savePeople()
        followedTopics = result.lists.topics
        saveTopics()
        hidden.changeWords(result.lists.words)
        hidden.changePosts(result.lists.hiddenPosts)
        hidden.changeTopics(result.lists.blockedTopics)
        changeSaved(result.lists.savedPosts)
        return result
    }

    /** The accounts blocked ([Person.blocked]). */
    val blocked: Set<String> by derivedStateOf { blockedAddresses(people) }

    private fun savePeople() {
        // One save at a time, each of the newest list.
        scope.launch(Dispatchers.IO) { peopleSave.withLock { runCatching { SocialStore.setPeople(context, people) } } }
    }
    private val peopleSave = Mutex()

    /** The hidden words, posts hidden and topics blocked. */
    val hidden = SocialHiddenLists(context, scope, peopleSave)

    /** The accounts muted ([Person.muted]). */
    val muted: Set<String> by derivedStateOf { mutedAddresses(people) }

    /** The Social setting "Pictures in posts", kept on the phone. */
    var picturesMode by mutableStateOf(SocialStore.picturesMode(context))
        private set

    fun changePicturesMode(mode: PicturesMode) {
        picturesMode = mode
        scope.launch(Dispatchers.IO) { runCatching { SocialStore.setPicturesMode(context, mode) } }
    }

    /** Everything hidden ([Hiding]). */
    val hiding: Hiding by derivedStateOf { Hiding(blocked, hidden.wordFilter, hidden.posts, hidden.topics, muted, picturesMode) }

    /** The feed as shown ([visibleFeed]). */
    val shownFeed: List<SocialPost> by derivedStateOf { visibleFeed(feed, hiding, myAddress) }

    /** Blocks topic [name] (no longer followed), or unblocks it. */
    fun setTopicBlocked(name: String, block: Boolean) {
        hidden.changeTopics(if (block) hidden.topics + name else hidden.topics - name)
        if (block && name in followedTopics) setTopicFollowed(name, false)
    }

    /** The topics followed (kept on the phone): their posts are in the Following feed. */
    var followedTopics by mutableStateOf(SocialStore.followedTopics(context))
        private set

    fun setTopicFollowed(name: String, follow: Boolean) {
        followedTopics = if (follow) followedTopics + name else followedTopics - name
        saveTopics()
    }

    private fun saveTopics() {
        val topics = followedTopics
        scope.launch(Dispatchers.IO) { peopleSave.withLock { runCatching { SocialStore.setFollowedTopics(context, topics) } } }
    }

    /** [address]'s entry of the People list, or an empty one. */
    fun person(address: String): Person = people[address.lowercase()] ?: Person(address.lowercase())
    // Each bottom-bar list's open pages, the last on top: a list keeps them while another is shown (B-101).
    private val stacks = SocialView.entries.associateWith { mutableStateListOf<SocialPage>() }

    /** The open pages of the list shown, the last on top. */
    val pages: SnapshotStateList<SocialPage>
        get() = stacks.getValue(view)

    /** The messages being written, each until it is sent. */
    val drafts = ChatDrafts()

    /** The messages sent and not read in a block yet. */
    val outbox = ChatOutbox()

    // The account whose unsent messages were read back ([readDrafts]): each change of them is kept from then on.
    private var draftsOf by mutableStateOf<String?>(null)

    init {
        scope.launch { keepDrafts() }
    }

    private suspend fun keepDrafts() {
        // While one is written only the newest waits.
        snapshotFlow { draftsOf?.let { Triple(it, drafts.all(), outbox.items) } }.filterNotNull().conflate().collect { (address, written, sent) ->
            withContext(Dispatchers.IO) {
                runCatching { ChatDraftStore(context, address).save(UnsentMessages(written, unsentToKeep(sent, chats.store.messages))) }
                    .onFailure { android.util.Log.w("SocialModel", "drafts: $it") }
            }
        }
    }

    /** Puts back [address]'s messages not sent yet, as they were when the app was closed; those with the node are followed again. */
    internal suspend fun readDrafts(address: String) {
        draftsOf = null
        val kept = withContext(Dispatchers.IO) {
            chats.load(address)
            ChatDraftStore(context, address).load()
        }
        drafts.restore(kept.drafts)
        val back = outbox.restore(kept.outgoing)
        draftsOf = address
        val read = chats.store.messages.mapTo(HashSet()) { it.hash.lowercase() }
        for (out in back) {
            val hash = out.hash?.takeIf { out.failed == null && it.lowercase() !in read } ?: continue
            scope.launch { outbox.step(out.id, sending.followMessage(hash, public = kindOfConversation(out.conversation) == KIND_PUBLIC)) }
        }
    }

    /** The messages on their way in the conversation of [key], hidden or not. */
    fun outgoing(key: String): List<OutgoingMessage> =
        if (outbox.items.none { it.conversation == key }) emptyList()
        else outbox.shown(key, chats.store.messages.filter { it.conversation == key }, myAddress.orEmpty())

    /** The conversations with nothing read yet but a message being written or on its way, by key; none hidden or not listed here. */
    val startedChats: List<String>
        get() {
            val me = myAddress ?: return emptyList()
            val known = allConversations.mapTo(HashSet()) { it.key }
            val written = drafts.texts.filterValues { it.isNotBlank() }.keys + drafts.media.keys
            return (outbox.items.map { it.conversation }.asReversed() + written).distinct()
                .filter { it !in known && !isGroupKey(it) && isChatOf(it, me) && (it in written || outgoing(it).isNotEmpty()) }
        }

    private val pageStates = HashMap<SocialPage, PageState>()
    val profileTabs = mutableStateMapOf<String, ProfileTab>()
    val feedState = LazyListState()
    val activityState = LazyListState()
    val messagesState = LazyListState()
    val myProfileState = LazyListState()

    /** Counts the sent actions found in a block and the pulls of a profile: its page reads the contract again at each. */
    var profileWrites by mutableIntStateOf(0)
        private set

    /** The editor and the paid actions. */
    val sending = SocialSending(context, scope) {
        scanNewOnce.set(true)
        wake++
        // A profile call changes what the contract holds for the account: shown at once, not at the next epoch.
        refreshProfile(myAddress)
        profileWrites++
        refreshOffers()
        moderation.refresh()
    }

    /** The vouch offers made to the account that wait for its answer (B-81): in Notifications, counted in its badge. */
    private var allOffers by mutableStateOf<List<VouchEntry>>(emptyList())

    /** [allOffers] without those of blocked accounts, nor of accounts banned while Community moderation is on. */
    val offersToMe: List<VouchEntry>
        get() = allOffers.filter { it.address.lowercase() !in blocked && (!moderation.on || moderation.state.activeBan(it.address, moderation.epoch) == null) }

    /** Reads the vouch offers to the account again (after each scan step and each action in a block). */
    fun refreshOffers() {
        val me = myAddress ?: return
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { NodeProfilesSource(rpc(context)).offersTo(me) }.getOrNull() }?.let { allOffers = it }
        }
    }

    /** Sends a call to the profiles contract, its fees shown first. */
    val profileAction: ProfileAction = { what, detail, call -> sending.prepareProfile(what, detail) { call } }

    /** Reads [address]'s profile in the profiles contract again. */
    fun refreshProfile(address: String?) {
        val key = address?.lowercase() ?: return
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { NodeProfilesSource(rpc(context)).profiles(listOf(key)) }.getOrNull() }
                ?.let { profiles.putAll(it) }
        }
    }

    fun setScanningOn(on: Boolean) {
        scanning = on
        scanningFlag.set(on)
        SocialStore.setScanning(context, on)
    }

    fun setNotifyOn(kind: NotifyKind, on: Boolean) {
        notify = if (on) notify + kind else notify - kind
        SocialStore.setNotifyKinds(context, notify)
    }

    /** Shows the Activity: what is new now stays marked while it is open, and counts as seen. */
    fun openActivity() {
        view = SocialView.Activity
        highlightAfter = seenThrough
        markSeen()
    }

    /**
     * Shows the conversation of [key] (a message notification's tap) over the Messages list; the list alone when it is
     * one of an account that the node had before ([isChatOf]).
     */
    fun showChat(key: String) {
        stacks.getValue(SocialView.Messages).clear()
        dropClosedPageStates()
        sending.draft = null
        view = SocialView.Messages
        if (myAddress?.let { isChatOf(key, it) } != false) open(SocialPage.Chat(key))
    }

    /** Shows the page that starts a conversation or invites someone, over the Messages list (the Identity page's link). */
    fun showNewMessage() {
        stacks.getValue(SocialView.Messages).clear()
        dropClosedPageStates()
        sending.draft = null
        view = SocialView.Messages
        open(SocialPage.NewMessage)
    }

    /** Shows the Activity from a notice: its list, not a page over it nor the editor (the draft's text stays). */
    fun showActivity() {
        stacks.getValue(SocialView.Activity).clear()
        dropClosedPageStates()
        sending.draft = null
        openActivity()
    }

    /**
     * Shows the list [list] from the bottom bar, with the pages it had open (B-101); the Activity counts as seen.
     * A tap on the list already shown closes its pages, a second one takes it back to its top. You ([SocialView.Me])
     * always comes back to the account's own profile, its pages closed (owner 2026-10-17: it showed the profile opened
     * last from it).
     */
    fun showList(list: SocialView) {
        if (view == list) {
            if (pages.isEmpty()) scope.launch { listState(list).animateScrollToItem(0) }
            else {
                pages.clear()
                dropClosedPageStates()
            }
            return
        }
        if (list == SocialView.Me && stacks.getValue(list).isNotEmpty()) {
            stacks.getValue(list).clear()
            dropClosedPageStates()
        }
        if (list == SocialView.Activity) openActivity() else view = list
    }

    /** Shows the feed's own list, its pages closed: where the search's results show. */
    fun showFeedList() {
        if (view == SocialView.Feed && pages.isEmpty()) return
        view = SocialView.Feed
        pages.clear()
        dropClosedPageStates()
    }

    /** Forgets the places of the pages no list has open any more. */
    private fun dropClosedPageStates() {
        pageStates.keys.retainAll { page -> stacks.values.any { page in it } }
    }

    private fun listState(list: SocialView): LazyListState = when (list) {
        SocialView.Feed -> feedState
        SocialView.Me -> myProfileState
        SocialView.Activity -> activityState
        SocialView.Messages -> messagesState
    }

    private val viewingActivity: Boolean
        get() = seen && view == SocialView.Activity && pages.isEmpty() && sending.draft == null

    private fun markSeen() {
        val through = cache?.authorsHeight ?: return
        if (through > (seenThrough ?: Long.MIN_VALUE)) {
            seenThrough = through
            SocialStore.setSeenThrough(context, through)
        }
        announcedThrough = maxOf(announcedThrough, through)
    }

    /** Filters the feed by [filter], from its top (the place in the other list means nothing there). */
    fun filterFeed(filter: FeedFilter) {
        if (filter == feedFilter) return
        feedFilter = filter
        scope.launch { feedState.scrollToItem(0) }
    }

    fun openTopic(name: String) = open(SocialPage.Topic(name))

    fun open(page: SocialPage) {
        // A reply started in another thread would be sent there: its target goes, its text stays (as in [back]).
        if (sending.draft?.target?.let { it != PostTarget.NEW_POST } == true && leavesThread(pages, page)) sending.draft = null
        if (pages.lastOrNull() != page) pages += page
    }

    fun openProfile(address: String) {
        val lower = address.lowercase()
        // Already shown: the identity's own profile.
        if (pages.isEmpty() && view == SocialView.Me && lower == myAddress) return
        open(SocialPage.Profile(lower))
    }

    /** Opens the post, reply or comment whose page on the website [url] is, when it was read ([linkedPost]); else false. */
    fun openPostLink(url: String): Boolean {
        val id = linkedPost(url) ?: return false
        val thread = threadOf(feed, id, hiding, myAddress) ?: return false
        open(SocialPage.Thread(thread.id, id.takeIf { it != thread.id }))
        return true
    }

    fun back() {
        // A second tap on Back may come before the page is gone.
        if (pages.isEmpty()) return
        val page = pages.removeAt(pages.lastIndex)
        if (stacks.values.none { page in it }) pageStates.remove(page)
        // A reply started in the thread's bar goes with it: else, with no thread left, it showed in the full editor.
        if (page is SocialPage.Thread && sending.draft?.target?.let { it != PostTarget.NEW_POST } == true) sending.draft = null
    }

    fun pageState(page: SocialPage) = pageStates.getOrPut(page) { PageState() }

    private suspend fun show(next: SocialCache) {
        cache = next
        scannedFeed = withContext(Dispatchers.Default) { next.feed() }
        restored = true
        // What was sent is in the feed now when its block was read.
        sending.sent.scanned(next.authorsHeight)
        // The ages and states change at the validation: ask again in a new epoch.
        node?.epochStart?.let { start ->
            if (statesEpochStart != null && statesEpochStart != start) {
                states.clear()
                profiles.clear()
            }
            statesEpochStart = start
        }
        val authors = feed.flatMap { withReplies(it) }.map { it.call.author }.distinct()
        val unknown = authors.filter { it !in states }
        if (unknown.isNotEmpty()) {
            withContext(Dispatchers.IO) { runCatching { NodeSocialSource(rpc(context)).identityStates(unknown) }.getOrNull() }
                ?.let { states.putAll(it) }
        }
        // The authors, the account and the people named or followed on the phone (contacts, chats),
        // and those a text calls by their address.
        val called = withContext(Dispatchers.Default) { feed.flatMap { withReplies(it) }.flatMap { calledAddresses(it.call.message) } }
        val noProfile = (authors + listOfNotNull(myAddress) + people.keys + called).map { it.lowercase() }.distinct().filter { it !in profiles }
        if (noProfile.isNotEmpty()) {
            withContext(Dispatchers.IO) { runCatching { NodeProfilesSource(rpc(context)).profiles(noProfile) }.getOrNull() }
                ?.let { profiles.putAll(it) }
        }
        updateActivity()
        updateChats()
        // An address without a key may have signed a call since: looked up again when asked.
        messageKeys.entries.removeAll { it.value.isEmpty() }
    }

    /** The private messages of the account ([SocialChats]), read from the scan with the node's key. */
    val chats = SocialChats(context)

    /** Every conversation of the account, the latest first ([conversations]), none with a blocked account; built once per change. */
    private val allConversations: List<Conversation> by derivedStateOf {
        myAddress?.let { me ->
            val store = chats.store
            // Community moderation, while on, drops the public messages it hides (droppedByModeration).
            val lines = if (!moderation.on) store.chatLines
            else store.chatLines.filter { !droppedByModeration(it, moderation.state, moderation.epoch) }
            visibleConversations(conversations(lines, me, people, store.groupKeys), blocked)
        }.orEmpty()
    }

    /** The account's conversations, those pinned first, those of strangers in Requests, without those hidden on this phone. */
    val conversations: List<Conversation> by derivedStateOf {
        val store = chats.store
        pinnedFirst(allConversations.filter { it.key !in store.hiddenChats }, store.pinnedChats)
    }

    /** The conversations hidden on this phone ([hideChat]). */
    val hiddenConversations: List<Conversation>
        get() = allConversations.filter { it.key in chats.store.hiddenChats }

    /** The names shown in the conversation of [key]: those given to its members on this phone first. */
    fun chatNames(key: String): Map<String, String> = chats.store.chatNames(key, names)

    /** A conversation's title on this phone ([ChatStore.titleOf]). */
    fun chatTitle(conversation: Conversation): String = chats.store.titleOf(conversation, myAddress.orEmpty(), names)

    /** The conversations (not Requests, nor muted) with a message not read yet. */
    val unreadConversations: Int
        get() = conversations.count { !it.isRequest && it.key !in chats.store.mutedChats && chats.store.unreadCount(it, myAddress.orEmpty()) > 0 }

    private suspend fun updateChats() {
        val me = myAddress ?: return
        val current = cache ?: return
        val calls = current.messages
        withContext(Dispatchers.IO) {
            chats.load(me)
            // A node that does not answer, or without social_decrypt: tried again after the next scan step.
            runCatching { chats.update(calls, current.messages17, current.high, rpc(context)) }
        }
        outbox.settle(chats.store.messages, me)
        chatsRead = true
    }

    // The message a conversation opens at, once ([openMessage]): its key and the message's hash.
    private var openAt: Pair<String, String>? = null

    /** Opens the conversation of [key] at its message [hash] (one found by the search). */
    fun openMessage(key: String, hash: String) {
        openAt = key to hash
        open(SocialPage.Chat(key))
    }

    /** The message the conversation of [key], being opened, is to show; told once. */
    fun takeOpenAt(key: String): String? = openAt?.takeIf { it.first == key }?.second.also { openAt = null }

    /** Looks up the identity states of [addresses] (lowercase) not known yet; a node that does not answer leaves them unknown. */
    suspend fun lookUpStates(addresses: List<String>) {
        val todo = addresses.filter { it !in states }
        if (todo.isEmpty()) return
        withContext(Dispatchers.IO) { runCatching { NodeSocialSource(rpc(context)).identityStates(todo) }.getOrNull() }?.let { states.putAll(it) }
    }

    /** Opens the conversation of the account with [others] (lowercase), with or without messages yet. */
    fun openChat(others: List<String>) {
        val me = myAddress ?: return
        // Writing to someone again (a profile's ✉, a search) shows the conversation hidden with them.
        chats.setHidden(conversationKey(others + me), false)
        // Back then goes to the list.
        if (pages.lastOrNull() == SocialPage.NewMessage) pages.removeAt(pages.lastIndex)
        open(SocialPage.Chat(conversationKey(others + me)))
    }

    /** By address (lowercase): its public key once looked up ([findPublicKey]), "" when it has none; absent until then. */
    val messageKeys = mutableStateMapOf<String, String>()

    /** Looks up the public keys of [addresses] not known yet; a node that does not answer leaves them unknown. */
    fun lookUpKeys(addresses: List<String>) {
        val todo = addresses.map { it.lowercase() }.filter { it !in messageKeys }.distinct()
        if (todo.isEmpty()) return
        val scanned = cache
        scope.launch {
            for (address in todo) {
                val key = withContext(Dispatchers.IO) {
                    runCatching {
                        val posting = SocialPosting(rpc(context))
                        findPublicKey(
                            address, posting::publicKey, scanned?.keys.orEmpty() + chats.store.sharedKeys, scanned?.callHeightsOf(address).orEmpty(), posting::callKeysAt,
                        ).orEmpty()
                    }.getOrNull()
                } ?: continue
                messageKeys[address] = key
            }
        }
    }

    /**
     * Keeps [publicKey] for [address] (lowercase), from its owner's message code, checked against the address
     * ([messageCodeFor]): it can be written to from now on, before it signed anything.
     */
    fun addMessageCode(address: String, publicKey: String) {
        val lower = address.lowercase()
        if (addressOfPublicKey(publicKey) != lower) return
        chats.setSharedKey(lower, publicKey)
        messageKeys[lower] = publicKey
    }

    /**
     * Sends [text] to [others] (lowercase) once each one's public key is known, with the media chosen and
     * answering the message picked ([drafts]). Once its fee is accepted it leaves the field and shows in the conversation.
     */
    fun sendMessage(others: List<String>, text: String, conversation: String) = sendDraft(others, drafts.of(conversation, text), conversation)

    /** Sends [failed], which did not go, once more: the same message, its media not paid twice. */
    fun sendAgain(others: List<String>, failed: OutgoingMessage) = sendDraft(others, failed.draft, failed.conversation, again = failed.id)

    /** Puts [failed], which did not go, back in its conversation's field, unless another message is being written there. */
    fun editOutgoing(failed: OutgoingMessage) {
        if (drafts.putBack(failed.conversation, failed.draft)) outbox.remove(failed.id)
    }

    private fun sendDraft(others: List<String>, draft: ChatDraft, conversation: String, again: Long? = null) {
        // The conversation's kind (contract v7): a public message is not encrypted and needs no key.
        val kind = kindOfConversation(conversation)
        val keys = others.map { messageKeys[it].orEmpty() }
        if (kind != KIND_PUBLIC && keys.any { it.isEmpty() }) return
        val body = MessageBody(draft.text, replyToMessageId = draft.reply?.messageId?.toString().orEmpty())
        var id = again
        sending.prepareMessage(others, keys, body, kind, media = draft.media) { step ->
            val now = System.currentTimeMillis() / 1000
            if (step == SendStep.Started && again != null) outbox.startAgain(again, now)
            else if (step == SendStep.Started) {
                val mine = chats.store.messages.filter { it.from == myAddress && it.conversation == conversation }.mapTo(HashSet()) { it.hash }
                id = outbox.start(conversation, draft, now, mine)
                drafts.sent(conversation, draft)
            } else id?.let { outbox.step(it, step) }
        }
    }

    /** Likes [message] of the conversation with [others]: as on the website, an answer of [LIKE] alone, sent as a message. */
    fun likeMessage(others: List<String>, message: ChatMessage, conversation: String) {
        val kind = kindOfConversation(conversation)
        val keys = others.map { messageKeys[it].orEmpty() }
        if (!message.canAnswer || kind != KIND_PUBLIC && keys.any { it.isEmpty() }) return
        sending.prepareMessage(others, keys, MessageBody(LIKE, replyToMessageId = message.messageId.toString()), kind, likeOf = message.messageId)
    }

    /** Opens the private conversation of the account with [others] (lowercase): a new group, as on the website. */
    fun openGroupChat(others: List<String>) {
        val me = myAddress ?: return
        val key = conversationKey(others + me)
        chats.setHidden(key, false)
        // The group's form gives way to its conversation: Back then goes to the list.
        if (pages.lastOrNull() is SocialPage.GroupEdit) pages.removeAt(pages.lastIndex)
        if (pages.lastOrNull() == SocialPage.NewMessage) pages.removeAt(pages.lastIndex)
        open(SocialPage.Chat(key))
    }

    /**
     * The conversation shown, with no message yet, takes another kind ([conversationKeyOf]: private, clear or public)
     * for the same people, in place of the page shown. What is being written goes along; the new kind shows over it, and
     * again before it is sent.
     */
    fun switchChatKind(key: String, kind: String) {
        val people = peopleOfConversation(key)
        val next = SocialPage.Chat(if (kind == KIND_PRIVATE) people else "$kind:$people")
        drafts.move(key, next.key)
        val last = pages.lastIndex
        if (last >= 0 && pages[last] == SocialPage.Chat(key)) pages[last] = next else open(next)
    }

    /** Takes [conversation] out of Requests: its people (a group's admin) are marked to message ([Person.message]). */
    fun acceptChat(conversation: Conversation) {
        (conversation.group?.let { listOf(it.key.admin) } ?: conversation.others).forEach { setPerson(person(it).copy(message = true)) }
    }

    /** Where a group message stands while the newest blocks are read first ([sendGroupMessage]), by conversation key. */
    var groupSend by mutableStateOf<Pair<String, GroupSendStep>?>(null)
        private set

    /**
     * Sends [text] to the group of [conversation] with its newest key: the blocks up to the node's last one are read
     * first, so that a key message of a change is never missed (whoever it removed could read a message sealed with
     * the key before it). Not sent when they cannot be read in [GROUP_CATCH_UP_MS], or the account was removed.
     */
    fun sendGroupMessage(conversation: Conversation, text: String) {
        if (conversation.group == null || groupSend?.second == GroupSendStep.Reading) return
        val key = conversation.key
        groupSend = key to GroupSendStep.Reading
        scope.launch {
            val caughtUp = runCatching {
                val last = withContext(Dispatchers.IO) { NodeSocialSource(rpc(context)).headBlock().first }
                scanNewOnce.set(true)
                wake++
                withTimeoutOrNull(GROUP_CATCH_UP_MS) {
                    while (chats.readThrough < last) delay(1_000)
                    true
                } ?: false
            }.getOrDefault(false)
            if (!caughtUp) {
                groupSend = key to GroupSendStep.Behind
                return@launch
            }
            groupSend = null
            val latest = allConversations.firstOrNull { it.key == key }
            val group = latest?.group?.key
            if (group == null || latest.removedMe) return@launch
            val draft = ChatDraft(text)
            sending.prepareGroupMessage(group, text, chatTitle(latest), onFailed = { drafts.putBack(key, draft) }) { drafts.sent(key, draft) }
        }
    }

    /**
     * Hides [conversation] on this phone (one-to-one or a group): nobody is told, its messages still come and wait
     * there, Social settings shows it again. In a group, only its admin removes a member.
     */
    fun hideChat(conversation: Conversation) {
        chats.setHidden(conversation.key, true)
        hiddenNotices.trySend(conversation.key)
        // Its page and its details go with it.
        pages.removeAll { chatOf(it) == conversation.key }
        dropClosedPageStates()
    }

    /**
     * Creates a group ([group] null) or changes its [name] and [members], or only its key (the same name and members),
     * once each member's public key is known.
     */
    fun saveGroup(group: GroupKey?, name: String, members: List<String>) {
        val keys = members.map { messageKeys[it].orEmpty() }
        if (keys.any { it.isEmpty() }) return
        // The people removed never get the new key: once the change is sent, a notice under the key before it tells
        // them (its own fee to confirm). Someone who leaves on their own needs none.
        val removed = group?.members?.filter { it != group.admin && it !in members }.orEmpty()
        val title = name.trim().ifEmpty { group?.name.orEmpty() }
        sending.prepareGroupKey(group, name, members, keys) {
            back()
            if (group != null && removed.isNotEmpty()) sending.prepareGroupNotice(group, removed, title)
        }
    }

    /**
     * The node's account is [address] (lowercase): at the first scan step, or another one after a key import.
     * For another one, what is on its posts already is not news, and its own profile shows from the top.
     */
    private suspend fun setAccount(address: String) {
        val switched = myAddress != null
        myAddress = address
        // Opened from a notification before the account was known: it may be of the account the node had before.
        stacks.values.forEach { pages -> pages.removeAll { page -> chatOf(page)?.let { !isChatOf(it, address) } == true } }
        if (switched) {
            chatsRead = false
            // Prepared, and shown with its fee, for the account left.
            sending.confirm = null
            // A conversation of the account left would show, and send, as one with it.
            stacks.values.forEach { pages -> pages.removeAll { chatOf(it) != null } }
            // What was being written stays with its own account.
            draftsOf = null
            drafts.clear()
            outbox.clear()
            ProfileReads.clear()
            markSeen()
            highlightAfter = seenThrough
            scope.launch { myProfileState.scrollToItem(0) }
        }
        readDrafts(address)
        updateActivity()
        updateChats()
    }

    /** The activity on the identity's posts after a scan, and a notice of what is new. */
    private suspend fun updateActivity() {
        val me = myAddress ?: return
        // While Community moderation's first read holds the feed, nothing is announced: the empty feed holds no news.
        if (moderation.loading) return
        refreshOffers()
        val current = moderated
        val myName = shownNames(shownProfiles)[me]
        allActivity = withContext(Dispatchers.Default) { moderatedActivity(current, me, myName) }
        val through = cache?.authorsHeight ?: return
        if (seenThrough == null) {
            // The first scan: what is there already is not news.
            seenThrough = through
            SocialStore.setSeenThrough(context, through)
            announcedThrough = through
            return
        }
        if (viewingActivity) {
            markSeen()
            return
        }
        val news = newActivity(activity, maxOf(seenThrough!!, announcedThrough), notify)
        announcedThrough = maxOf(announcedThrough, through)
        if (news.isNotEmpty()) notices.trySend(noticeText(news) { displayName(it, names) })
    }

    /** Waits [ms], or less when a button changes, the tab is shown or hidden, a post was made or a list was pulled. */
    private suspend fun pause(ms: Long) {
        // Pulled during the step that just ended: read at once.
        if (refreshing) return
        withTimeoutOrNull(ms) { snapshotFlow { listOf(scanning, wake, seen, shown, notify, moderation.on, pullsAsked) }.drop(1).first() }
    }

    private var started = false

    /**
     * Scans while a screen of [lifecycle] is shown (see the class): the app's, or a conversation's [bubble]. Whatever the
     * number of screens, one scan runs. Returns when [lifecycle] ends.
     */
    suspend fun run(lifecycle: Lifecycle, bubble: Boolean = false) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (bubble) bubbles++ else screens++
            if (!started) {
                started = true
                scope.launch { scan() }
            }
            try {
                awaitCancellation()
            } finally {
                if (bubble) bubbles-- else screens--
            }
        }
    }

    private suspend fun scan() {
        withContext(Dispatchers.IO) { SocialStore.load(context)?.also(saver::loaded) }?.let { show(it) }
        restored = true
        // New Community moderation decisions (or its first read ended): the notifications follow the feed shown.
        scope.launch { snapshotFlow { moderated }.drop(1).collect { if (cache != null) updateActivity() } }
        snapshotFlow { screens + bubbles > 0 }.collectLatest { onScreen ->
            if (!onScreen) return@collectLatest
            try {
                while (true) {
                    // The Social tab on screen shows the news: the icon's notification goes ([SocialBadge]).
                    if (seen) SocialBadge.clear(context)
                    val pull = pullsAsked
                    val wait = try {
                        step(pull).also { stepFailed = false }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        stepFailed = true
                        scanStatus = t(R.string.social_scan_no_answer, "${e.message}")
                        10_000L
                    }
                    pullsRead = pull
                    if (wait > 0) pause(wait)
                }
            } finally {
                // The app leaves the screen, and may be stopped there: the scan's last blocks are written.
                withContext(NonCancellable + Dispatchers.IO) { saver.flush() }
            }
        }
    }

    /** One step of the scan ([run]), which reads what pull [pull] asked for; how long (ms) to wait before the next one. */
    private suspend fun step(pull: Int): Long {
        // On the Node tab, only the new blocks for the notifications; else nothing is asked.
        if (!shown && !(scanning && notify.isNotEmpty() && cache != null)) {
            return 60_000
        }
        val view = try {
            withContext(Dispatchers.IO) { readNode(rpc(context)) }
        } catch (e: IOException) {
            node = null
            nodeFailed = true
            ready = false
            scanStatus = t(R.string.social_scan_no_answer, "${e.message}")
            return 10_000
        }
        node = view
        nodeFailed = false
        // The node's account, at each step: another one after a key import (the node restarts with it).
        val address = withContext(Dispatchers.IO) { rpc(context).call("dna_getCoinbaseAddr") as String }.lowercase()
        if (address != myAddress) setAccount(address)
        // The screen was left while they were read.
        else if (draftsOf == null) readDrafts(address)
        ready = !view.syncing && !view.validation
        if (!ready) {
            scanStatus = if (view.syncing) t(R.string.social_scan_waiting_sync) else t(R.string.social_scan_paused_validation)
            return 30_000
        }
        // Community moderation's decisions, read on at most once a minute while it is on.
        moderation.syncIfDue(rpc(context), myAddress)
        val source = NodeSocialSource(rpc(context))
        val (nodeHead, headTime) = withContext(Dispatchers.IO) { source.headBlock() }
        head = nodeHead
        val current = cache
        val pulled = pull > pullsRead
        // A pull with "Scan blocks" off reads to the end; with it on, switching it off still stops the read.
        val pulledAlone = pulled && !scanningFlag.get()
        val wantsNew = scanningFlag.get() || scanNewOnce.get() || pulled
        val startWait = scanStartWait(nodeHead, headTime, System.currentTimeMillis() / 1000)
        waitsForBlocks = current == null && startWait != null
        val newBlocks = current != null && wantsNew && (current.high < nodeHead || current.authorsHeight < current.high)
        // Nothing newer: a pull's read ends here, not with the older blocks a step may read below.
        if (current != null && !newBlocks) pullsRead = pull
        when {
            current == null && wantsNew && startWait != null -> {
                scanStatus = startWait
                return 30_000
            }
            // The first time, the scan starts at the head: nothing to read yet.
            current == null && wantsNew -> {
                scanStatus = t(R.string.social_scan_starting)
                show(withContext(Dispatchers.IO) { checkNewBlocks(null, source) { saver.offer(it) } })
            }
            current == null -> {
                scanStatus = t(R.string.social_scan_select)
                return 20_000
            }
            newBlocks -> {
                scanStatus = t(R.string.social_scan_new_blocks)
                val next = withContext(Dispatchers.IO) {
                    // Hidden meanwhile, the app reads no further batch.
                    checkNewBlocks(current, source, keepGoing = { isActive && (scanningFlag.get() || scanNewOnce.get() || pulledAlone) }) { saver.offer(it) }
                }
                if (next.authorsHeight >= next.high) scanNewOnce.set(false)
                show(next)
            }
            // Once, for a scan made before the app read messages: those of the blocks already read.
            shown && current.messagesPending && scanningFlag.get() -> {
                scanStatus = t(R.string.social_scan_messages)
                show(withContext(Dispatchers.IO) { scanOlderMessages(current, source) { saver.offer(it) } })
            }
            // Once, for the posts read by a build that kept their first media only.
            shown && current.mediaToRead.isNotEmpty() && scanningFlag.get() -> {
                scanStatus = t(R.string.social_scan_media)
                show(withContext(Dispatchers.IO) { readPostMedia(current, source) { saver.offer(it) } })
            }
            // Once, beside the history: v12's calls since v7 came, so its ids count from its newest post.
            shown && current.v12TailPending && scanningFlag.get() -> {
                scanStatus = t(R.string.social_scan_history)
                show(withContext(Dispatchers.IO) { readV12Tail(current, source) { saver.offer(it) } })
            }
            shown && !current.historyDone && scanningFlag.get() -> {
                scanStatus = t(R.string.social_scan_history)
                show(withContext(Dispatchers.IO) { scanOlderBlocks(current, source) { saver.offer(it) } })
            }
            else -> {
                scanNewOnce.set(false)
                scanStatus = when {
                    !scanningFlag.get() -> t(R.string.social_scan_stopped)
                    else -> t(R.string.social_scan_up_to_date)
                }
                // A new block comes about every 20 seconds.
                return 20_000
            }
        }
        return 0
    }

    companion object {
        // It holds the application's context only.
        @SuppressLint("StaticFieldLeak")
        private var shared: SocialModel? = null

        /**
         * The app's one Social state, on the main thread: its main screen and the conversations in bubbles show the same
         * messages, and none writes over what another saved. A message being sent goes on when its screen is closed.
         * Its scope has the frames of the screen, for the lists it scrolls.
         */
        fun of(context: Context): SocialModel =
            shared ?: SocialModel(context.applicationContext, CoroutineScope(SupervisorJob() + AndroidUiDispatcher.Main)).also { shared = it }
    }
}

/** The post and all its replies. */
fun withReplies(post: SocialPost): List<SocialPost> = listOf(post) + post.replies.flatMap { withReplies(it) }

/** "0x1234…abcd". */
fun shortAddress(address: String): String = "${address.take(6)}…${address.takeLast(4)}"
