package io.github.truongfelix.idenanode

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import io.github.truongfelix.idenanode.go.mobile.Mobile
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private fun rpc(context: Context) = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))

/** What the editor writes: the action's name, the editor's title, what it answers and that text. */
data class Draft(val what: String, val title: String, val target: PostTarget, val answering: PostCall?)

/** What the editor holds: its text, its image, whether the text goes on IPFS, and the topic typed. */
data class EditorContent(val text: String, val image: ImageDraft?, val textOnIpfs: Boolean, val topic: String = "")

/**
 * What the editor gets back when the post it sent ([sent]; null for a like or a tip) is dropped by the node or
 * refused by the contract: the post, if the editor holds no text and no image by then ([text], [image]); null when
 * it holds something, which stays. The editor does not open: as after Cancel, the next post starts from it.
 */
fun contentToPutBack(sent: EditorContent?, text: String, image: ImageDraft?): EditorContent? =
    sent?.takeIf { text.isBlank() && image == null }

/**
 * What the editor keeps ([now]) once the node took the post [sent]: what was typed or chosen since. The topic and the
 * place of the text go with what stays.
 */
fun contentAfterSending(sent: EditorContent, now: EditorContent): EditorContent {
    val text = if (now.text == sent.text) "" else now.text
    val image = now.image.takeIf { it !== sent.image }
    return if (text.isBlank() && image == null) EditorContent(text, null, false, if (now.topic == sent.topic) "" else now.topic)
    else now.copy(text = text, image = image)
}

/** What the report of a failed send says of the editor's post ([sent]), put back or not; null for a like or a tip. */
fun putBackNote(sent: EditorContent?, putBack: Boolean): String? = when {
    sent == null -> null
    putBack -> t(R.string.social_draft_back)
    else -> t(R.string.social_draft_not_back)
}

/**
 * The media chosen for a post: a picture's encodings at the offered sizes (longer side in pixels) and the chosen size,
 * or a file sent as it is ([asIs]: a moving picture, a video, a sound; one size, [AS_IS]). [type] is what the post
 * declares; [note] says what became of the file (a moving picture too large, sent still).
 */
data class ImageDraft(val sizes: Map<Int, ByteArray>, val chosen: Int, val type: String = SocialSending.IMAGE_TYPE, val note: String? = null) {
    val bytes: ByteArray
        get() = sizes.getValue(chosen)

    /** Whether it is a file sent as it is, not a picture encoded by the app. */
    val isAsIs: Boolean
        get() = chosen == AS_IS

    /** What the IPFS file is ([ipfsFileName]): "image", "video" or "audio". */
    val what: String
        get() = when (kindOfType(type)) {
            MediaKind.VIDEO -> "video"
            MediaKind.AUDIO -> "audio"
            else -> "image"
        }

    companion object {
        /** The size key of a file sent as it is. */
        const val AS_IS = 0

        fun asIs(bytes: ByteArray, type: String) = ImageDraft(mapOf(AS_IS to bytes), AS_IS, type)
    }
}

/**
 * A file stored on IPFS before a post: the text or the image, its CID and the node's fee for storing it;
 * no fee when the app [stored] it already (a try whose post failed).
 */
class IpfsFile(val what: String, val bytes: ByteArray, val cid: String, val fee: BigDecimal, val stored: Boolean = false) {
    /** [what] as the texts name it, in the app's language. */
    val shownName: String
        get() = ipfsFileName(what)
}

/** A file stored on IPFS ([IpfsFile.what]: text, image, picture) as the texts name it, in the app's language. */
fun ipfsFileName(what: String): String = when (what) {
    "text" -> t(R.string.social_file_text)
    "image" -> t(R.string.social_file_image)
    "picture" -> t(R.string.social_file_picture)
    "video" -> t(R.string.social_file_video)
    "audio" -> t(R.string.social_file_audio)
    else -> what
}

/**
 * A paid action waiting for the user's confirmation, with the node's fee estimates: the files to store on
 * IPFS first ([files]), then the call.
 */
class PendingPost(
    val what: String,
    val call: SocialCall,
    val from: String,
    val fee: PostFee,
    val detail: String?,
    val files: List<IpfsFile> = emptyList(),
    /** For the editor's post: its draft and what it held (they leave the editor, and come back if the send fails). */
    val sentDraft: Draft? = null,
    val content: EditorContent? = null,
    /** For a like or an unlike ([like] false): the post, reply or comment it likes or no longer likes. */
    val likeOf: Long? = null,
    val like: Boolean = true,
    /** For a profile call from a vouched member: the extra amount it sends, burned by the contract. */
    val memberExtra: MemberExtra? = null,
    /** Run once the node took it: a message's text then leaves its conversation. */
    val onSent: () -> Unit = {},
    /** For a message: puts it back in its conversation when the send fails after that; whether there was room. */
    val onFailed: (() -> Boolean)? = null,
    /** For a message of contract v7: its kind ([KIND_PRIVATE], [KIND_CLEAR], [KIND_PUBLIC]), who can read it. */
    val privacy: String? = null,
    /** For a like of a message: that message's id (messages are numbered apart from posts). */
    val messageLikeOf: Long? = null,
    /** For a message, encrypted anew at each try: what makes it the same message ([SocialPosting.send]). */
    val sendKey: String? = null,
    /** Told where it stands once confirmed: a message shows it in its conversation. */
    val onStep: (SendStep) -> Unit = {},
    /** Asked once its fee is accepted: whether it is still to be sent. */
    val starts: () -> Boolean = { true },
) {
    val totalFee: BigDecimal
        get() = fee.fee + files.sumOf { it.fee }
}

/**
 * Writing to idena.social for the Social tab ([SocialModel.sending]): the editor's draft and the paid
 * actions, one at a time, each shown with the node's fees before it is sent. [onInBlock] runs once a sent
 * action is in a block: the model then reads the new blocks.
 */
class SocialSending(private val context: Context, private val scope: CoroutineScope, private val onInBlock: () -> Unit) {
    // The editor: its draft, text, image and whether the text goes on IPFS.
    var draft by mutableStateOf<Draft?>(null)
    var draftText by mutableStateOf("")
    var draftImage by mutableStateOf<ImageDraft?>(null)
    var textOnIpfs by mutableStateOf(false)

    /** The topic typed for a new post ([typedTopic]); blank for none. */
    var draftTopic by mutableStateOf("")

    /** Whether the editor holds a text or a media. */
    val hasDraft: Boolean
        get() = draftText.isNotBlank() || draftImage != null

    /** Empties the editor, which stays open. */
    fun discardDraft() = show(EditorContent("", null, false))

    private val content: EditorContent
        get() = EditorContent(draftText, draftImage, textOnIpfs, draftTopic)

    init {
        scope.launch { keepDraft(DraftStore(context)) }
    }

    /** Puts back the draft kept on the phone, then keeps each change of it: while one is written only the newest waits. */
    private suspend fun keepDraft(store: DraftStore) = coroutineScope {
        val saved = withContext(Dispatchers.IO) { store.load() }
        // Written before the draft was read (moments): that stays.
        if (!hasDraft) show(saved.copy(topic = draftTopic.ifEmpty { saved.topic }))
        launch {
            snapshotFlow { content.copy(image = null) }.collect { now ->
                withContext(Dispatchers.IO) { runCatching { store.saveText(now) }.onFailure { android.util.Log.w("SocialSending", "draft: $it") } }
            }
        }
        launch {
            var written = saved.image
            snapshotFlow { draftImage }.collect { now ->
                if (now === written) return@collect
                withContext(Dispatchers.IO) { runCatching { store.saveMedia(now) }.onFailure { android.util.Log.w("SocialSending", "draft: $it") } }
                written = now
            }
        }
    }

    // Paid actions: one at a time, a confirmation, and what happened to the last one.
    var busy by mutableStateOf(false)
        private set

    /** An action asked with an empty balance: the screen explains how to get iDNA ([NoIdnaDialog], B-131) until closed. */
    var noIdna by mutableStateOf(false)
    var confirm by mutableStateOf<PendingPost?>(null)

    /** The last paid action while it runs, and for a while after (the status bar shows it). */
    var sendStatus by mutableStateOf<String?>(null)
        private set

    /** What happened to the last paid action, kept for the details. */
    var lastAction by mutableStateOf<String?>(null)
        private set
    private var clearStatus: Job? = null

    /** The actions sent and not read by the scan yet: a like's pill stays off until the scan reads it. */
    val sent = SentList()

    /**
     * The paid actions sent and waiting for their block (B-81): the same action cannot be sent again meanwhile (its dry
     * run does not see the first, and the contract would refuse the second in the block, its fee lost).
     */
    var inFlight by mutableStateOf<List<InFlight>>(emptyList())
        private set

    /** Whether [call] (the same action, [actionKey]) waits for its block. */
    fun waiting(call: SocialCall): Boolean = actionKey(call).let { key -> inFlight.any { actionKey(it.call) == key } }

    /** Whether any call of [method] to the profiles contract waits for its block. */
    fun waitingMethod(method: String): Boolean = inFlight.any { it.call.contract == PROFILE_CONTRACT && it.call.method == method }

    /** The files this app stored on IPFS: a retry does not store and pay them again, after a restart either. */
    private val stored = StoredFiles(File(context.filesDir, "social/stored_files"))

    /** Shows [text] as the action's status; once the action is over, for [keepMs] only. */
    private fun report(text: String?, keepMs: Long? = null) {
        clearStatus?.cancel()
        sendStatus = text
        if (text != null) lastAction = text
        if (text != null && keepMs != null) {
            clearStatus = scope.launch {
                delay(keepMs)
                if (sendStatus == text) sendStatus = null
            }
        }
    }

    /** Asks the node for the fee of [call], then for the user's confirmation; [detail] tells what it does. */
    fun prepare(what: String, call: SocialCall, detail: String? = null) = prepareCall(what, detail) { call }

    /**
     * As [prepare], the call made by [makeCall] inside the preparation: a call it refuses (a post id that is not a v7
     * one, [v17PostId]) is reported, never thrown on the screen's thread.
     */
    fun prepareCall(what: String, detail: String? = null, makeCall: () -> SocialCall) = prepareWith(what) { posting, from ->
        val call = makeCall()
        PendingPost(what, call, from, posting.estimate(from, call), detail)
    }

    /**
     * A like (or a post without files): [message] answering [target]. On contract v7 a like is a call of its own
     * ([SocialPosting.like]), never a "❤️" reply, which would show there as a reply.
     */
    fun preparePost(what: String, message: String, target: PostTarget) {
        val likeOf = target.replyTo.takeIf { message == LIKE }
        prepareWith(what) { posting, from ->
            val call = if (likeOf != null) SocialPosting.like(likeOf) else SocialPosting.post(makePostArgument(message, target.replyTo, target.channel))
            PendingPost(what, call, from, posting.estimate(from, call), null, likeOf = likeOf)
        }
    }

    /** Takes back the account's like of v7 post, reply or comment [postId] (contract v7's unlike). */
    fun prepareUnlike(postId: Long) {
        val what = t(R.string.social_what_unlike)
        prepareWith(what) { posting, from ->
            val call = SocialPosting.like(postId, like = false)
            PendingPost(what, call, from, posting.estimate(from, call), null, likeOf = postId, like = false)
        }
    }

    /** Deletes the account's own v7 post, reply or comment [postId]; what that means is shown with the fee. */
    fun prepareDelete(postId: Long) =
        prepareCall(t(R.string.social_what_delete), t(R.string.social_delete_detail)) { SocialPosting.deletePost(postId) }

    /**
     * A message [body] to [recipients] (lowercase, the account left out) in the website's format of contract v7
     * ([messageContent]): [kind] private (recipients hidden), clear (recipients shown) or public; the two private kinds
     * need the recipients' public [keys] in the same order ([findPublicKey]). Sent with no coins.
     * [likeOf]: it is a like of the message of that id. [media] is stored on IPFS first, encrypted unless public, with its
     * own fee. Once its fee is accepted, [starts] says whether it is still to be sent, and [onStep] is told where it stands.
     */
    fun prepareMessage(recipients: List<String>, keys: List<String>, body: MessageBody, kind: String = KIND_PRIVATE, likeOf: Long? = null, media: ChatMedia? = null, starts: () -> Boolean = { true }, onStep: (SendStep) -> Unit = {}) {
        val what = if (likeOf != null) t(R.string.social_what_like) else if (kind == KIND_PUBLIC) t(R.string.social_what_public_message) else t(R.string.social_what_message)
        prepareWith(what) { posting, from ->
            val me = from.lowercase()
            val others = recipients.filter { it != me }.ifEmpty { listOf(me) }
            var full = body
            var files = emptyList<IpfsFile>()
            if (media != null) {
                val (bytes, password) = media.stored(kind)
                val file = ipfsFile(posting, from, media.image.what, bytes)
                files = listOf(file)
                full = body.copy(media = "ipfs://${file.cid}", mediaType = media.image.type, mediaPassword = password)
            }
            val content = messageContent(kind, me, others, keys, full, ::ownPublicKey) { k, participants, plain -> Mobile.encryptMessage(k.toLong(), participants, plain) }
            val call = SocialPosting.message17(content, kind == KIND_PUBLIC)
            val detail = if (kind == KIND_PUBLIC) tp(R.plurals.social_public_message_detail, others.size, others.size)
            else tp(R.plurals.social_message_detail, others.size, others.size)
            val fee = posting.estimate(from, call)
            if (files.isNotEmpty()) {
                // Every transaction may take up to twice its fee: the balance must cover them all.
                val most = fee.maxFee + files.sumOf { it.fee * BigDecimal(2) }
                val balance = posting.balance(from)
                if (balance < most) throw IOException(balanceText(most, balance))
            }
            // Of the media, its content: encrypted again, its file is another.
            val key = "message:$kind:$others:$body:${media?.image?.bytes?.contentHashCode()}"
            PendingPost(what, call, from, fee, detail, files, privacy = kind, messageLikeOf = likeOf, sendKey = key, onStep = onStep, starts = starts)
        }
    }

    /** The account's own public key (65 bytes, hex), from the phone's node key; null when it cannot be read. */
    private fun ownPublicKey(): String? = runCatching { NodeKeys.files(context).read() }.getOrNull()?.let { key ->
        try {
            Mobile.privateKeyPublicKey(key).ifEmpty { null }
        } finally {
            key.fill(0)
        }
    }

    /**
     * The editor's post: its text, on IPFS when [textOnIpfs], and its image, stored on IPFS. Each file is
     * a storeToIpfs transaction before the post, with its own fee; all fees are shown before sending.
     */
    fun prepareDraft() {
        val current = draft ?: return
        val content = content
        val text = content.text.trim()
        val image = content.image
        val textFile = textOnIpfs && text.isNotEmpty()
        // A new post may go in a topic: its channel.
        val channel = if (current.target != PostTarget.NEW_POST || content.topic.isBlank()) current.target.channel
        else typedTopic(content.topic)?.let(::topicChannel)
        prepareWith(current.what) { posting, from ->
            if (current.target == PostTarget.NEW_POST && content.topic.isNotBlank() && channel == null) {
                throw IOException(t(R.string.social_error_topic_name, content.topic.trim()))
            }
            val files = ArrayList<IpfsFile>()
            fun file(what: String, bytes: ByteArray) = ipfsFile(posting, from, what, bytes).also { files += it }
            val message = if (textFile) "ipfs://" + file("text", text.toByteArray(Charsets.UTF_8)).cid else text
            val media = image?.let { "ipfs://" + file(it.what, it.bytes).cid }
            val call = SocialPosting.post(
                makePostArgument(message, current.target.replyTo, channel, media, image?.type),
            )
            val fee = posting.estimate(from, call)
            // Every transaction may take up to twice its fee: the balance must cover them all.
            val most = fee.maxFee + files.sumOf { it.fee * BigDecimal(2) } + BigDecimal(call.amount)
            val balance = posting.balance(from)
            if (balance < most) throw IOException(balanceText(most, balance))
            PendingPost(current.what, call, from, fee, null, files, sentDraft = current, content = content)
        }
    }

    /** A file to store on IPFS from [from] before a call: its CID and fee; no fee when this app stored it already. */
    private fun ipfsFile(posting: SocialPosting, from: String, what: String, bytes: ByteArray): IpfsFile {
        if (bytes.size > MAX_IPFS_FILE) {
            throw IOException(t(R.string.social_error_too_large, ipfsFileName(what), bytes.size / 1000, MAX_IPFS_FILE / 1000))
        }
        val cid = posting.cid(bytes)
        return if (stored.has(cid, NodeTxLookup(context))) IpfsFile(what, bytes, cid, BigDecimal.ZERO, stored = true)
        else IpfsFile(what, bytes, cid, posting.estimateStore(from, cid, bytes.size))
    }

    /** Why a paid action cannot be sent: up to [most] iDNA needed, more than the [balance]. */
    private fun balanceText(most: BigDecimal, balance: BigDecimal): String =
        t(R.string.social_error_balance, "${most.setScale(2, java.math.RoundingMode.UP)}", "${balance.setScale(2, java.math.RoundingMode.DOWN)}")

    /**
     * A call to the profiles contract ([ProfileCalls]) made by [makeCall] with the "ipfs://" reference of [picture]
     * (a WebP from [encodePicture]), stored on IPFS first with its own fee, as a post's image. A vouched member's call
     * sends the extra amount the contract reads ([NodeProfilesSource.memberExtra]). A first dry run sizes the
     * callbacks' gas ([callbackGas], [keepStateGas]), a second gives the fee; the max fee covers what the callbacks
     * reserve ([profileFee]). [detail] tells what it does.
     */
    fun prepareProfile(what: String, detail: String?, picture: ByteArray? = null, makeCall: (picture: String?) -> SocialCall) =
        prepareWith(what) { posting, from ->
            val files = listOfNotNull(picture?.let { ipfsFile(posting, from, "picture", it) })
            var call = makeCall(files.firstOrNull()?.let { "ipfs://${it.cid}" })
            val extra = if (memberPays(call)) NodeProfilesSource(rpc(context)).memberExtra(from, posting.feePerGas().toBigInteger()) else null
            extra?.let { call = call.copy(amount = it.amount) }
            var receipt = posting.estimateReceipt(from, call)
            val gas = callbackGas(receipt)
            val keepGas = keepStateGas(receipt)
            if (gas != null || keepGas != null) {
                call = withCallbackGas(call, gas, keepGas)
                receipt = posting.estimateReceipt(from, call)
            }
            val fee = profileFee(receipt)
            // Every transaction may take up to twice its fee: the balance must cover them all, and the extra amount.
            val most = fee.maxFee + files.sumOf { it.fee * BigDecimal(2) } + BigDecimal(call.amount)
            val balance = posting.balance(from)
            if (balance < most) throw IOException(balanceText(most, balance))
            PendingPost(what, call, from, fee, detail, files, memberExtra = extra)
        }

    /**
     * A call to the moderation contract ([ModerationCalls]): a first dry run (a refusal there, the contract's reason
     * in a callback included, shows and nothing is sent) sizes the callbacks' gas ([withSizedCallbacks]), a second
     * gives the fee; the max fee covers what the callbacks reserve ([profileFee]). [detail] tells what it does.
     */
    fun prepareModeration(what: String, detail: String?, call: SocialCall, onSent: () -> Unit = {}) =
        prepareWith(what) { posting, from ->
            val first = posting.estimateReceipt(from, call)
            val sized = withSizedCallbacks(call, first)
            val receipt = if (sized === call) first else posting.estimateReceipt(from, sized)
            val fee = profileFee(receipt)
            val balance = posting.balance(from)
            if (balance < fee.maxFee) throw IOException(balanceText(fee.maxFee, balance))
            PendingPost(what, sized, from, fee, detail, emptyList(), onSent = onSent)
        }

    fun prepareWith(what: String, build: (SocialPosting, String) -> PendingPost) {
        busy = true
        report(null)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val rpc = rpc(context)
                    val posting = SocialPosting(rpc)
                    val from = rpc.call("dna_getCoinbaseAddr") as String
                    if (noIdna(posting.balance(from))) throw NoIdnaException()
                    build(posting, from)
                }
            }
            busy = false
            result.onSuccess { confirm = it }.onFailure {
                if (it is NoIdnaException) noIdna = true else report(socialFailureText(what, it), ERROR_KEEP_MS)
            }
        }
    }

    /**
     * Runs [action] (the editor of a new post) unless the balance is empty: then explains how to get iDNA first, so
     * that nothing is written for nothing (B-131). A balance the node does not give lets [action] run: sending then
     * says what went wrong.
     */
    fun whenFunded(action: () -> Unit) {
        scope.launch {
            val balance = withContext(Dispatchers.IO) {
                runCatching {
                    val rpc = rpc(context)
                    SocialPosting(rpc).balance(rpc.call("dna_getCoinbaseAddr") as String)
                }.getOrNull()
            }
            if (noIdna(balance)) noIdna = true else action()
        }
    }

    /**
     * Sends a confirmed action: its files to IPFS first (those not stored yet), then the call; then waits for
     * its block ([waitForBlock]) and has the new blocks scanned. A send the node drops, or the contract
     * refuses, is reported.
     */
    fun send(pending: PendingPost) {
        if (!pending.starts()) return
        busy = true
        pending.onStep(SendStep.Started)
        scope.launch {
            // What is said of a first try whose answer was lost, found now: sent, and not again.
            var first: String? = null
            val hash = withContext(Dispatchers.IO) {
                runCatching {
                    val posting = SocialPosting(rpc(context))
                    // The files have their own fees: not paid for a call that is not sent again.
                    val files = pending.files.filter { !it.stored }
                    val again = files.isNotEmpty() && posting.firstTry(pending.from, pending.call, pending.fee.maxFee, pending.sendKey) != null
                    for (file in if (again) emptyList() else files) {
                        withContext(Dispatchers.Main) { report(t(R.string.social_send_storing, pending.what, file.shownName)) }
                        val cid = posting.add(file.bytes)
                        if (cid != file.cid) throw IOException(t(R.string.social_error_other_cid, file.shownName, cid))
                        IpfsStore.put(context, cid, file.bytes)
                        stored.add(cid, posting.store(cid))
                    }
                    posting.sendOnce(pending.from, pending.call, pending.fee.maxFee, pending.sendKey) { first = it.message }
                }
            }.getOrElse {
                busy = false
                val reason = socialFailureText(pending.what, it)
                report(reason, ERROR_KEEP_MS)
                pending.onStep(SendStep.Failed(reason, unsure = it is SendUnsure || it is SendRepeated || it is SendHeld))
                return@launch
            }
            busy = false
            inFlight = inFlight + InFlight(pending.what, pending.call, hash)
            pending.onStep(SendStep.Taken(hash))
            pending.onSent()
            pending.content?.let { leaveEditor(pending.sentDraft, it) }
            sent.add(hash, pending.likeOf, pending.like, pending.messageLikeOf)
            val found = first?.let { t(R.string.voting_action_result, pending.what, it) }
            report(found ?: t(R.string.social_send_waiting, pending.what, hash.take(10)))
            val block = withContext(Dispatchers.IO) { waitForBlock(NodeTxLookup(context), hash) }
            inFlight = inFlight.filter { it.hash != hash }
            // Stored by earlier transactions of the account: a block holds them too.
            if (block != null) stored.inBlock(pending.files.map { it.cid })
            val note = if (block == null || block.error != null) putBack(pending) else null
            when {
                block == null -> {
                    sent.remove(hash)
                    val dropped = t(R.string.social_send_dropped, pending.what, note ?: t(R.string.social_send_try_again))
                    report(dropped, ERROR_KEEP_MS)
                    pending.onStep(SendStep.Failed(dropped, unsure = false))
                }
                block.error != null -> {
                    sent.remove(hash)
                    val refused = t(R.string.social_send_contract_refused, pending.what, "${block.error}")
                    report(listOfNotNull(refused, note).joinToString(" "), ERROR_KEEP_MS)
                    pending.onStep(SendStep.Failed(refused, unsure = false))
                }
                else -> {
                    sent.inBlock(hash, block.height)
                    pending.onStep(SendStep.InBlock)
                    report(found ?: t(R.string.social_send_in_block, pending.what), DONE_KEEP_MS)
                    onInBlock()
                }
            }
        }
    }

    /** Waits for the block of the message [hash], sent before the app was closed: in a block, or why it did not go. */
    suspend fun followMessage(hash: String, public: Boolean): SendStep {
        val what = t(if (public) R.string.social_what_public_message else R.string.social_what_message)
        val block = withContext(Dispatchers.IO) { waitForBlock(NodeTxLookup(context), hash) }
        return when {
            block == null -> SendStep.Failed(t(R.string.social_send_dropped, what, t(R.string.social_send_try_again)), unsure = false)
            block.error != null -> SendStep.Failed(t(R.string.social_send_contract_refused, what, "${block.error}"), unsure = false)
            else -> SendStep.InBlock
        }
    }

    /** The node took the post [sent] of the editor: the editor closes, unless something else was written since. */
    private fun leaveEditor(from: Draft?, sent: EditorContent) {
        val left = contentAfterSending(sent, content)
        if (draft == from && left.text.isBlank() && left.image == null) draft = null
        show(left)
    }

    private fun show(content: EditorContent) {
        draftText = content.text
        draftImage = content.image
        textOnIpfs = content.textOnIpfs
        draftTopic = content.topic
    }

    /** Puts what failed ([pending]) back where it was written, if there is room; what the report says of it. */
    private fun putBack(pending: PendingPost): String? {
        pending.onFailed?.let { return if (it()) t(R.string.social_message_back) else t(R.string.social_message_not_back) }
        val back = contentToPutBack(pending.content, draftText, draftImage)
        back?.let(::show)
        return putBackNote(pending.content, back != null)
    }

    companion object {
        /** The type of the pictures the app encodes (a file sent as it is keeps its own, [ImageDraft.type]). */
        const val IMAGE_TYPE = "image/webp"

        /** How long the status bar shows a refusal, and a done action. */
        private const val ERROR_KEEP_MS = 120_000L
        private const val DONE_KEEP_MS = 30_000L
    }
}

/**
 * What the status bar says of [what], which failed with [error] before it was with the node, or without its answer. Only
 * the node and the contract refuse: the app's own reasons (the balance, a file too large) are said alone.
 */
fun socialFailureText(what: String, error: Throwable): String {
    val text = sendFailureText(error) { it }
    return if (error is RpcError || error is ContractRefusal) t(R.string.social_send_refused, what, text) else t(R.string.voting_action_result, what, text)
}

/**
 * The last files stored on IPFS, each with its storage's transaction, kept in [file], one a line; a file that cannot be
 * read counts as none.
 */
class StoredFiles(private val file: File) {
    private val kept by lazy {
        runCatching { file.readLines() }.getOrDefault(emptyList()).map { it.split(' ') }.filter { it.size == 2 }.associateTo(LinkedHashMap()) { it[0] to it[1] }
    }

    /**
     * Whether [cid] is stored: not once the node, synced, no longer knows its transaction, never seen in a block. One seen
     * there stays: the node may not find it later (its block's file missing).
     */
    @Synchronized
    fun has(cid: String, lookup: TxLookup): Boolean {
        val hash = kept[cid] ?: return false
        if (hash == IN_BLOCK) return true
        // Synced is asked first: until then the node may not have taken its waiting transactions back.
        val (synced, tx) = runCatching { lookup.synced() to lookup.transaction(hash) }.getOrElse { return true }
        if (tx == null && !synced) return true
        if (tx == null) kept.remove(cid)
        else if (tx.optString("blockHash").removePrefix("0x").any { it != '0' }) kept[cid] = IN_BLOCK
        else return true
        save()
        return tx != null
    }

    /** The files [cids] are in a block: what was sent after them is. */
    @Synchronized
    fun inBlock(cids: List<String>) {
        val known = cids.filter { it in kept }
        if (known.isEmpty()) return
        known.forEach { kept[it] = IN_BLOCK }
        save()
    }

    /** Keeps [cid], stored by the transaction [hash], the last of [MOST]; it counts until the app is closed even when it cannot be written. */
    @Synchronized
    fun add(cid: String, hash: String) {
        kept[cid] = hash
        while (kept.size > MOST) kept.remove(kept.keys.first())
        save()
    }

    private fun save() {
        runCatching {
            file.parentFile?.mkdirs()
            writeWhole(file) { out -> out.writeText(kept.entries.joinToString("\n") { "${it.key} ${it.value}" }) }
        }.onFailure { android.util.Log.w("SocialSending", "stored files: $it") }
    }

    private companion object {
        const val MOST = 200

        /** In place of the transaction, once a block holds it. */
        const val IN_BLOCK = "mined"
    }
}

/** A paid action sent and waiting for its block: what it is (the confirmation's title), its call, its transaction. */
data class InFlight(val what: String, val call: SocialCall, val hash: String)

/**
 * A sent action: its transaction, and for a like the post it likes (an unlike: [like] false); [height] is its block
 * once known. [messageLikeOf]: for a like in a conversation, the message it likes.
 */
data class Sent(val hash: String, val likeOf: Long?, val height: Long? = null, val like: Boolean = true, val messageLikeOf: Long? = null)

/**
 * The actions sent and not read by the scan yet ([SocialSending.sent]). A like or unlike stays here from its send
 * until the scan has read its block, so that its pill shows it at once; a send dropped or refused leaves at once.
 */
class SentList {
    var items by mutableStateOf<List<Sent>>(emptyList())
        private set

    // The block the scan has read through.
    private var scannedThrough = Long.MIN_VALUE

    /** The posts, replies and comments of a like or unlike in this list: liked (true) or not, by the last one sent. */
    val likes: Map<Long, Boolean>
        get() = items.mapNotNull { sent -> sent.likeOf?.let { it to sent.like } }.toMap()

    /** The messages of a like in this list, by id. */
    val messageLikes: Set<Long>
        get() = items.mapNotNullTo(HashSet()) { it.messageLikeOf }

    fun add(hash: String, likeOf: Long?, like: Boolean = true, messageLikeOf: Long? = null) {
        items = items + Sent(hash, likeOf, like = like, messageLikeOf = messageLikeOf)
    }

    fun remove(hash: String) {
        items = items.filter { it.hash != hash }
    }

    /** [hash] is in block [height]: it leaves once the scan has read that block (now, if it has). */
    fun inBlock(hash: String, height: Long) {
        items = items.map { if (it.hash == hash) it.copy(height = height) else it }
        scanned(scannedThrough)
    }

    /** The scan has read the blocks through [height]. */
    fun scanned(height: Long) {
        scannedThrough = height
        if (items.any { it.height != null && it.height <= height }) items = items.filter { it.height == null || it.height > height }
    }
}

/**
 * The content of a message of contract v7 from [me] to [others] (lowercase; [me] alone for a note to oneself) in the
 * website's format: a public one written here ([encodePublicMessage]); a private or clear one encrypted by [encrypt]
 * (the node library's EncryptMessage: kind byte, participants JSON, body) for each participant's key, the account's own
 * first ([ownKey], checked against [me]) so that it reads what it sent, then [keys] in the order of [others].
 */
fun messageContent(
    kind: String,
    me: String,
    others: List<String>,
    keys: List<String>,
    body: MessageBody,
    ownKey: () -> String?,
    encrypt: (Int, String, ByteArray) -> ByteArray,
): ByteArray {
    val participants = listOf(me) + others
    if (kind == KIND_PUBLIC) return encodePublicMessage(participants, body)
    if (keys.size != others.size || keys.any { it.isEmpty() }) throw IOException(t(R.string.social_error_no_key))
    val own = ownKey()?.takeIf { addressOfPublicKey(it) == me } ?: throw IOException(t(R.string.social_error_own_key))
    val list = JSONArray(participants.mapIndexed { i, address -> JSONObject().put("address", address).put("pubkey", if (i == 0) own else keys[i - 1]) })
    val plain = bodyJson(body, if (kind == KIND_PRIVATE) participants else null)
    return encrypt(kindByte(kind), list.toString(), plain.toByteArray(Charsets.UTF_8))
}

/** Thrown when a paid action is asked with an empty balance: the screen explains instead of an error. */
class NoIdnaException : IOException("no iDNA")

/** Whether [balance] (iDNA; null when unknown) cannot pay any fee: the screen then explains how to get iDNA (B-131). */
fun noIdna(balance: BigDecimal?): Boolean = balance != null && balance.signum() <= 0
