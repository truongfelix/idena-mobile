package io.github.truongfelix.idenanode

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

/** One conversation in a bubble over the other apps ([ChatBubbles]): the same as in the app, with the same state ([SocialModel.of]). */
class BubbleActivity : AppActivity() {
    override fun onStart() {
        super.onStart()
        shown++
        SocialBadge.setBubbleShown(this, true)
    }

    override fun onStop() {
        shown--
        SocialBadge.setBubbleShown(this, shown > 0)
        super.onStop()
    }

    private companion object {
        /** The bubbles on screen: the next one starts before the last one stops. */
        var shown = 0
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val key = intent.getStringExtra(ChatNotifications.EXTRA_OPEN_CHAT) ?: return finish()
        setContent {
            PageTheme {
                Scaffold { padding -> BubbleChat(remember { SocialModel.of(this) }, key, Modifier.padding(padding).fillMaxSize()) }
            }
        }
    }
}

/** The conversation of [key] alone: its details, and everything else, are in the app. */
@Composable
fun BubbleChat(model: SocialModel, key: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // As the app does at each return: Android may have ended the node meanwhile.
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { NodeService.startAgain(context) } }
    LaunchedEffect(model) { model.run(lifecycle, bubble = true) }
    val list = remember(key) { LazyListState() }
    val vouched by remember(model) { derivedStateOf(structuralEqualityPolicy()) { vouchedMembers(model.profiles.values) } }
    val me = model.myAddress
    CompositionLocalProvider(LocalNames provides model.names, LocalPictures provides shownPictures(model.shownProfiles), LocalVouched provides vouched) {
        Column(modifier) {
            when {
                me == null -> BusyLine(modifier = Modifier.padding(16.dp))
                // The bubble of an account the node had before.
                !isChatOf(key, me) -> EmptyNote(t(R.string.chat_other_account), Modifier.padding(horizontal = 16.dp))
                else -> {
                    ChatView(
                        model, key, list, canSend = model.ready && !model.sending.busy, onBack = {}, Modifier.weight(1f).fillMaxWidth(),
                        bubble = true, onDetails = { openInApp(context, key) },
                    )
                    // Why nothing can be sent, or what became of what was: the app says it under its title.
                    (if (model.ready) model.sending.sendStatus else model.scanStatus)?.let {
                        Text(
                            it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        SendConfirmation(model.sending)
        if (model.sending.noIdna) NoIdnaDialog(me) { model.sending.noIdna = false }
    }
}

private fun openInApp(context: Context, key: String) =
    context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(ChatNotifications.EXTRA_OPEN_CHAT, key))
