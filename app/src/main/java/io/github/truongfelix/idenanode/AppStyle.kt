package io.github.truongfelix.idenanode

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties

/*
 * How the app looks: one scale of texts, one corner per kind of element, and the parts every screen is made of (its
 * header, its dialogs, what it shows while it loads, when it fails and when it is empty).
 *
 * Texts: titleLarge a page's or a dialog's title, titleMedium a section's or a card's, titleSmall a name or a line that
 * stands out, bodyLarge the text read, bodyMedium a second text, bodySmall a note, labelLarge the buttons.
 * Spaces: 4, 8, 12, 16 and 24 dp. A page keeps 16 dp at its sides, its parts 12 dp apart, a card 16 dp inside.
 * Buttons: one filled button a page (its main action), outlined ones beside it, text ones in dialogs and for what is
 * asked seldom; what deletes, blocks or ends something is written in the error color ([dangerText], [dangerOutlined]).
 */

private fun text(size: Double, line: Int, weight: FontWeight = FontWeight.Normal, spacing: Double = 0.0) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = spacing.sp)

/** The text of a page's or a dialog's title. */
private val PageTitle = text(22.0, 28, FontWeight.Medium)

/** The app's texts, a bit larger than Material's. A dialog takes its title from headlineSmall: the same as a page's. */
internal val AppTypography = Typography(
    headlineMedium = text(28.0, 36, FontWeight.Medium),
    headlineSmall = PageTitle,
    titleLarge = PageTitle,
    titleMedium = text(18.0, 26, FontWeight.Medium),
    titleSmall = text(16.0, 22, FontWeight.Medium),
    bodyLarge = text(18.0, 26, spacing = 0.1),
    bodyMedium = text(16.0, 22, spacing = 0.1),
    bodySmall = text(13.5, 18, spacing = 0.2),
    labelLarge = text(16.0, 22, FontWeight.Medium),
    labelMedium = text(13.5, 18, FontWeight.Medium, 0.2),
    labelSmall = text(12.5, 18, FontWeight.Medium, 0.2),
)

/** Pictures and fields 8 dp, cards and strips 12 dp, sheets and bubbles 16 dp, dialogs 24 dp. */
internal val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/** The look of every screen but the validation's, which keeps Material's texts and shapes ([AppTheme]). */
@Composable
fun PageTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors, shapes = AppShapes, typography = AppTypography, content = content)
}

/**
 * The top of every page: Back, the [title], and what stands at the right ([actions]), which goes under the title with
 * large fonts ([actionsBelow]) so that neither is cut. [closes]: a cross, for what is left as a whole.
 */
@Composable
fun PageHeader(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    closes: Boolean = false,
    actionsBelow: Boolean = false,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                if (closes) Icon(Icons.Filled.Close, contentDescription = t(R.string.common_close))
                else Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = t(R.string.common_back))
            }
            Text(
                title, Modifier.weight(1f).padding(horizontal = 4.dp).semantics { heading() },
                style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (!actionsBelow) actions?.invoke(this)
        }
        if (actionsBelow && actions != null) {
            Row(Modifier.align(Alignment.End).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
        }
    }
}

/**
 * A screen of its own (the History, the votings, the ads, the flips): its header, which stays, then its parts 12 dp
 * apart, which scroll with [scroll] when given. [closes]: a cross in place of the arrow, where Back means one step back.
 */
@Composable
fun ScreenFrame(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    scroll: ScrollState? = null,
    closes: Boolean = false,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    PageFade(Unit, modifier.fillMaxSize().semantics { paneTitle = title }, atFirst = true) {
        // The screen already keeps clear of the system bars; the keyboard covers none of its fields.
        Column(Modifier.fillMaxSize().consumeWindowInsets(WindowInsets.systemBars).imePadding()) {
            PageHeader(title, onClose, closes = closes, actionsBelow = largeFonts(), actions = actions)
            Column(
                Modifier.weight(1f).fillMaxWidth().then(if (scroll != null) Modifier.verticalScroll(scroll) else Modifier)
                    .padding(start = 16.dp, end = 16.dp, bottom = if (scroll != null) 16.dp else 0.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
    }
}

/** A card of a list or of a page; a tap on it does [onClick] when given. */
@Composable
fun AppCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    if (onClick != null) Card(onClick, modifier, colors = colors, content = content) else Card(modifier, colors = colors, content = content)
}

/** The title of a section of a page, or of a card. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
}

/** A second text, or a note ([MaterialTheme.typography]'s bodySmall), in the quiet color. */
@Composable
fun QuietText(text: String, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyMedium) {
    Text(text, modifier, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** What a list or a page says when there is nothing in it. */
@Composable
fun EmptyNote(text: String, modifier: Modifier = Modifier) = QuietText(text, modifier.fillMaxWidth().padding(vertical = 12.dp))

/** Something is read or sent: a small wheel, with what is done beside it ([text]). */
@Composable
fun BusyLine(text: String = t(R.string.social_scan_loading), modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().padding(vertical = 12.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        QuietText(text)
    }
}

/** Something could not be read: why ([text]), and "Try again". */
@Composable
fun ErrorNote(text: String, modifier: Modifier = Modifier, onRetry: (() -> Unit)?) {
    Column(modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        onRetry?.let { OutlinedButton(onClick = it) { Text(t(R.string.common_try_again)) } }
    }
}

/** ⓘ beside a setting: [description] is what a screen reader says. */
@Composable
fun InfoButton(description: String, onClick: () -> Unit) {
    IconButton(onClick) { Icon(Icons.Outlined.Info, contentDescription = description, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
}

/** An outlined button that opens a menu of choices: the choice made ([text]), and an arrow. */
@Composable
fun MenuButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick, modifier, enabled = enabled, contentPadding = PaddingValues(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
        Text(text, Modifier.weight(1f, fill = false))
        Icon(Icons.Filled.ArrowDropDown, contentDescription = null, Modifier.padding(start = 4.dp).size(20.dp))
    }
}

/** A text button that stands in a page: its text starts at the page's edge, as what is above it. */
@Composable
fun LinkButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick, modifier, enabled = enabled, shape = MaterialTheme.shapes.small, contentPadding = PaddingValues(vertical = 8.dp)) { Text(text) }
}

/** A text button that folds and unfolds what is under it. */
@Composable
fun FoldButton(text: String, open: Boolean, onClick: () -> Unit) {
    // A screen reader says whether it is unfolded.
    val folds = Modifier.semantics { if (open) collapse { onClick(); true } else expand { onClick(); true } }
    TextButton(onClick, folds, shape = MaterialTheme.shapes.small, contentPadding = PaddingValues(vertical = 8.dp)) {
        Text(text)
        Icon(if (open) AppIcons.Fold else AppIcons.Unfold, contentDescription = null, Modifier.padding(start = 4.dp).size(20.dp))
    }
}

/** A text button that deletes, blocks or ends something. */
@Composable
fun dangerText(): ButtonColors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)

/** [dangerText] for the one button of several questions, some of which end something ([danger]). */
@Composable
fun confirmColors(danger: Boolean): ButtonColors = if (danger) dangerText() else ButtonDefaults.textButtonColors()

/** An outlined button that deletes, blocks or ends something. */
@Composable
fun dangerOutlined(): ButtonColors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)

/**
 * The app's dialog: a title, a text that scrolls when it is longer than the screen ([scrolls] false: it holds a list,
 * which does it itself), and its buttons at the right, the one that closes it first.
 */
@Composable
fun AppDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    scrolls: Boolean = true,
    properties: DialogProperties = DialogProperties(),
) = AlertDialog(
    onDismissRequest = onDismissRequest,
    confirmButton = confirmButton,
    modifier = modifier,
    dismissButton = dismissButton,
    title = title,
    properties = properties,
    text = text?.let { content -> if (scrolls) ({ Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) { content() } }) else content },
)

/** How long a page takes to appear. */
private const val PAGE_MS = 150

/**
 * [content] appears softly each time [page] changes, also the first time when [atFirst]: one short fade for every page,
 * the page left being gone at once. With the phone's animations removed it is there at once.
 */
@Composable
fun PageFade(page: Any?, modifier: Modifier = Modifier, atFirst: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    val first = remember { page }
    var moved by remember { mutableStateOf(atFirst) }
    if (page != first) moved = true
    val shown = remember(page) { Animatable(if (moved && ValueAnimator.areAnimatorsEnabled()) 0f else 1f) }
    LaunchedEffect(shown) { shown.animateTo(1f, tween(PAGE_MS)) }
    Box(modifier.graphicsLayer { alpha = shown.value }, content = content)
}
