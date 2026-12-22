package io.github.truongfelix.idenanode

import android.content.Context
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.io.File

/*
 * The welcome of someone new, in place of the main screen until they finish it: what Idena is, what the app does, and
 * what the first start needs, then the account. It only leads to the Key card (KeyCard.kt), which makes or imports it.
 */

/** How the person leaves the welcome. */
enum class WelcomeChoice { CreateAccount, ImportKey, LookAround }

/** Whether the welcome shows: only without a key on the phone, and until it was [finished] once. */
fun welcomeDue(hasKey: Boolean, finished: Boolean): Boolean = !hasKey && !finished

/** Whether the node panel is open when the main screen first shows: without a key, unless the person looks around. */
fun panelOpenAtStart(hasKey: Boolean, choice: WelcomeChoice?): Boolean = !hasKey && choice != WelcomeChoice.LookAround

/** Remembers that the welcome was finished, in a small file as [NodeSettings]. */
object Welcome {
    private fun finishedFile(context: Context) = File(context.filesDir, "welcome_finished")

    fun due(context: Context): Boolean = welcomeDue(NodeSettings.hasKey(context), finishedFile(context).exists())

    /** On a full storage the welcome only shows again at the next start. */
    fun finish(context: Context) {
        runCatching { finishedFile(context).createNewFile() }.onFailure { Log.w("Welcome", "Not remembered: $it") }
    }
}

private const val PAGES = 3

/** The three pages, one swipe or Next apart; Back returns to the previous one, and leaves the app from the first. */
@Composable
fun WelcomeScreen(modifier: Modifier = Modifier, onDone: (WelcomeChoice) -> Unit) {
    val pager = rememberPagerState { PAGES }
    val scope = rememberCoroutineScope()
    BackHandler(enabled = pager.currentPage > 0) { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }
    Column(modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalPager(pager, Modifier.weight(1f)) { page ->
            val next = { scope.launch { pager.animateScrollToPage(page + 1) }; Unit }
            when (page) {
                0 -> IdenaPage(next, onDone)
                1 -> AppPage(next, onDone)
                else -> StartPage(onDone)
            }
        }
        PageDots(pager.currentPage)
    }
}

@Composable
private fun IdenaPage(onNext: () -> Unit, onDone: (WelcomeChoice) -> Unit) = WelcomePage(
    t(R.string.welcome_idena_title),
    actions = { NextActions(onNext, onDone) },
    mark = true,
) {
    Text(t(R.string.welcome_idena_text), style = MaterialTheme.typography.bodyLarge)
    Point(Icons.Outlined.Person, t(R.string.welcome_anonymous_title), t(R.string.welcome_anonymous_text))
    Point(Icons.Outlined.Face, t(R.string.welcome_human_title), t(R.string.welcome_human_text))
}

@Composable
private fun AppPage(onNext: () -> Unit, onDone: (WelcomeChoice) -> Unit) = WelcomePage(
    t(R.string.welcome_app_title),
    actions = { NextActions(onNext, onDone) },
) {
    Point(Icons.Outlined.Home, t(R.string.welcome_node_title), t(R.string.welcome_node_text))
    Point(Icons.Outlined.Email, t(R.string.welcome_social_title), t(R.string.welcome_social_text))
    Point(Icons.Outlined.CheckCircle, t(R.string.welcome_validation_title), t(R.string.welcome_validation_text))
}

@Composable
private fun StartPage(onDone: (WelcomeChoice) -> Unit) = WelcomePage(
    t(R.string.welcome_start_title),
    actions = {
        Button(onClick = { onDone(WelcomeChoice.CreateAccount) }, Modifier.fillMaxWidth()) { Text(t(R.string.welcome_create)) }
        OutlinedButton(onClick = { onDone(WelcomeChoice.ImportKey) }, Modifier.fillMaxWidth()) { Text(t(R.string.welcome_have_key)) }
        LookAround(onDone)
        Text(
            t(R.string.welcome_look_around_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    },
) {
    Point(painterResource(R.drawable.ic_storage), t(R.string.welcome_storage_title), t(R.string.welcome_storage_text))
    Point(Icons.Outlined.DateRange, t(R.string.welcome_time_title), t(R.string.welcome_time_text))
    Point(Icons.Outlined.Lock, t(R.string.welcome_key_title), t(R.string.welcome_key_text))
}

/**
 * A page: the Idena [mark] on the first, its [title], what it says, and its buttons at the foot of the screen, or
 * after the text where that does not fit (large fonts, a phone on its side): the page then scrolls.
 */
@Composable
private fun WelcomePage(title: String, actions: @Composable () -> Unit, mark: Boolean = false, body: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().semantics { paneTitle = title }, contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .widthIn(max = 480.dp)
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.padding(top = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                if (mark) {
                    Icon(painterResource(R.drawable.ic_idena), contentDescription = null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                body()
            }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) { actions() }
        }
    }
}

@Composable
private fun Point(icon: ImageVector, title: String, text: String) = Point(rememberVectorPainter(icon), title, text)

/** One thing to know: its icon, its name and a line about it, read together by TalkBack. */
@Composable
private fun Point(icon: Painter, title: String, text: String) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(Modifier.size(40.dp).background(colors.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, Modifier.size(22.dp), tint = colors.onPrimaryContainer)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun NextActions(onNext: () -> Unit, onDone: (WelcomeChoice) -> Unit) {
    Button(onClick = onNext, Modifier.fillMaxWidth()) { Text(t(R.string.welcome_next)) }
    LookAround(onDone)
}

@Composable
private fun LookAround(onDone: (WelcomeChoice) -> Unit) =
    TextButton(onClick = { onDone(WelcomeChoice.LookAround) }) { Text(t(R.string.welcome_look_around)) }

/** Where the person is among the pages: a dot each, read as "Page 1 of 3". */
@Composable
private fun PageDots(page: Int) {
    val colors = MaterialTheme.colorScheme
    val label = t(R.string.welcome_page, page + 1, PAGES)
    Row(Modifier.padding(top = 8.dp, bottom = 16.dp).semantics { contentDescription = label }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(PAGES) { Box(Modifier.size(8.dp).background(if (it == page) colors.primary else colors.outlineVariant, CircleShape)) }
    }
}
