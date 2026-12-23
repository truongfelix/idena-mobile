package io.github.truongfelix.idenanode

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import java.net.IDN

/*
 * The web addresses in posts and messages. Anyone can write one, so a tap never opens it at once: a dialog names the
 * site and shows the whole address first, and nothing is loaded before (no preview).
 */

/**
 * A web address in a text, at [start] until [end]: its site ([host], as browsers look it up: foreign letters that
 * imitate others show as "xn--…") and the [address] to open.
 */
data class WebLink(val start: Int, val end: Int, val host: String, val address: String)

// The rules of the desktop app (renderer/screens/social/links.js), to find the same links.
// No spaces, quotes, controls or invisible direction marks; no "\", which browsers read as "/".
private const val REST = """[^\s\\<>"\p{Cntrl}\p{Cf}]"""

// The endings that make a site of a name written without "https://". Not those that are also a file's ("README.md"); a
// name ending as a word does ("thanks.it works", "casa.es grande") needs a path after it.
private const val SITE_ENDINGS = "com|org|net|io|dev|app|social|info|xyz|ai|gg|tv|eu|co\\.uk|uk|fr|ru|ua|pt|nl|ch|jp|site|online|tech|" +
    "wiki|today|news|blog|cloud|network|finance|foundation|edu|gov"
private const val WORD_ENDINGS = "me|be|ly|to|it|us|de|es|co"
private const val LABELS = """(?:[a-z0-9](?:[a-z0-9\-]{0,61}[a-z0-9])?\.){1,10}"""

// Not the end of something else: an e-mail address, a path, a name in other letters.
private const val ALONE = """(?<![\p{L}\p{N}\p{M}@./:_\\\p{Cf}\-])"""
private const val NAME_ENDS = """(?![\p{L}\p{N}\p{M}@_\-]|\.[\p{L}\p{N}])"""

private val ADDRESS = Regex(
    "https?://$REST+" +
        "|$ALONE(?:www\\.$LABELS[a-z]{2,63}|$LABELS(?:$SITE_ENDINGS))$NAME_ENDS(?::\\d{2,5}(?!\\d))?(?:[/?#]$REST*)?" +
        "|$ALONE$LABELS(?:$WORD_ENDINGS)/$REST+",
    RegexOption.IGNORE_CASE,
)
private val HOST = Regex("^(?=.{1,253}$)[a-z0-9_-]+(\\.[a-z0-9_-]+)+$")

/** The longest web address made a link: a longer one is left as text. */
private const val MAX_ADDRESS = 2_048

/** The longest site and port of an address: a name has at most 253 characters. */
private const val MAX_AUTHORITY = 260

/** The most links in one text (or part of a long one): what follows is left as text. */
const val MAX_LINKS = 50

/**
 * The http and https addresses of [text], the first [MAX_LINKS] at most, and those written without either ("www.idena.io",
 * "idena.io/guide"), which open with https. The punctuation after one is the sentence's, a
 * closing bracket too unless the address opened it. One that hides its site ("https://bank.com@other.com"), names none
 * or is longer than [MAX_ADDRESS] is left as text.
 */
fun webLinks(text: String): List<WebLink> = ADDRESS.findAll(text).mapNotNull { match ->
    if (match.range.last - match.range.first >= MAX_ADDRESS) return@mapNotNull null
    val written = withoutPunctuation(match.value)
    val address = if (written.startsWith("http://", ignoreCase = true) || written.startsWith("https://", ignoreCase = true)) written else "https://$written"
    val from = address.indexOf("://") + 3
    val to = address.indexOfAny(charArrayOf('/', '?', '#'), from).let { if (it < 0) address.length else it }
    if (to - from > MAX_AUTHORITY) return@mapNotNull null
    val authority = address.substring(from, to)
    if ('@' in authority) return@mapNotNull null
    val port = authority.substringAfter(':', "")
    if (':' in authority && (port.isEmpty() || port.length > 5 || !port.all { it in '0'..'9' })) return@mapNotNull null
    val host = runCatching { IDN.toASCII(authority.substringBefore(':')).lowercase() }.getOrNull()?.takeIf(HOST::matches) ?: return@mapNotNull null
    val shown = address.substring(0, from).lowercase() + host + (if (port.isEmpty()) "" else ":$port") + address.substring(to)
    WebLink(match.range.first, match.range.first + written.length, host, shown)
}.take(MAX_LINKS).toList()

/** The longest link shown whole; a longer one keeps its site and the beginning of the rest. */
private const val MAX_LABEL = 40

/**
 * How [link] shows in a text: the site it opens, without "https://" nor a "/" alone after it, and a long one cut;
 * its [whole] address in a text that can be selected, where it is copied as it shows.
 */
fun linkLabel(link: WebLink, whole: Boolean = false): String {
    if (whole) return link.address
    val label = link.address.removePrefix("https://").let { if (it.indexOf('/') == it.length - 1) it.dropLast(1) else it }
    // The site's end says whose it is: never cut.
    val least = label.indexOf(link.host) + link.host.length
    return if (label.length <= maxOf(MAX_LABEL, least)) label else label.takeWhole(maxOf(MAX_LABEL, least)) + "…"
}

/**
 * The names claimed in the profiles contract, as a text calls people by them: the address of a name ([addressOf], without its
 * "@", lowercase) and the name of an address ([nameOf], "@alice"); [open] shows a profile.
 * [openPost] opens the post an address leads to; false when it is none, or not read yet: the browser then opens it.
 */
data class Mentions(val addressOf: Map<String, String>, val nameOf: Map<String, String>, val open: (String) -> Unit, val openPost: (String) -> Boolean = { false })

/** Who and what a text can lead to in the app ([Mentions]); null where no page can open: names and addresses stay as text there. */
val LocalMentions = compositionLocalOf<Mentions?> { null }

/** An account called in a text, at [start] until [end], shown as [label]. */
data class Mention(val start: Int, val end: Int, val address: String, val label: String)

// "@name", "@0x…" or an address alone (40 digits: a transaction's hash has 64), as the desktop app's mentions.js.
private val MENTION = Regex("""(?<![\p{L}\p{N}_@./])(?:@?(0x[0-9a-f]{40})|@([a-z0-9_]{3,20}))(?![\p{L}\p{N}_@])""", RegexOption.IGNORE_CASE)

/** Whether [text] calls the account [me] (lowercase): "@" and its claimed [name] ("@alice", or null) or its address. */
fun mentionsAccount(text: String, me: String, name: String?): Boolean = '@' in text && MENTION.findAll(text).any {
    it.value.startsWith("@") && (it.value.drop(1).equals(me, ignoreCase = true) || it.value.equals(name, ignoreCase = true))
}

/** The accounts [text] calls by "@" and their address, lowercase, the first ones: their claimed names show there. */
fun calledAddresses(text: String): List<String> = if ("@0x" !in text) emptyList()
else MENTION.findAll(text).filter { it.value.startsWith("@") }.map { it.groupValues[1].lowercase() }.filter { it.isNotEmpty() }.take(MAX_CALLED).toList()

/** The most accounts of one text whose profile is read: a text can hold thousands of addresses. */
private const val MAX_CALLED = 10

/**
 * The accounts [text] calls, outside its [links], the first [MAX_LINKS]: by a name someone claimed, or by their address,
 * which shows as their claimed name after an "@" and stays as written without.
 */
fun mentionsIn(text: String, links: List<WebLink>, addressOf: Map<String, String>, nameOf: Map<String, String>): List<Mention> {
    var link = 0
    return MENTION.findAll(text).mapNotNull { match ->
        val start = match.range.first
        val end = match.range.last + 1
        while (link < links.size && links[link].end <= start) link++
        if (link < links.size && links[link].start < end) return@mapNotNull null
        val written = match.groupValues[1].lowercase()
        val address = written.ifEmpty { addressOf[match.groupValues[2].lowercase()] ?: return@mapNotNull null }
        val named = if (written.isNotEmpty() && match.value.startsWith("@")) nameOf[address] else null
        Mention(start, end, address, named ?: match.value)
    }.take(MAX_LINKS).toList()
}

private const val BRACKETS = "()[]{}"

/** [address] without the punctuation at its end, read once: the brackets are counted first, then one less for each dropped. */
private fun withoutPunctuation(address: String): String {
    val brackets = IntArray(BRACKETS.length)
    for (c in address) BRACKETS.indexOf(c).let { if (it >= 0) brackets[it]++ }
    var end = address.length
    while (end > 0) {
        val last = address[end - 1]
        val bracket = BRACKETS.indexOf(last)
        val closing = bracket >= 0 && bracket % 2 == 1
        val drop = if (closing) brackets[bracket] > brackets[bracket - 1] else last in ".,;:!?'*…»”’"
        if (!drop) break
        if (closing) brackets[bracket]--
        end--
    }
    return address.substring(0, end)
}

/** The characters of a text laid out at once: a longer one shows by parts of this size ([textPart]). */
const val TEXT_PART = 10_000

/** The lines (as written) of a text laid out at once. */
private const val PART_LINES = 400

/**
 * Where the part of [text] starting at [from] ends: at most [limit] characters and [PART_LINES] lines. A cut goes to
 * the last space or line end near it, so that no word and no link ([MAX_ADDRESS]) is cut in two, else before the link
 * it would cut (its beginning alone could lead elsewhere), else between two whole characters.
 */
fun textPart(text: String, from: Int, limit: Int = TEXT_PART): Int {
    val most = minOf(text.length.toLong(), from.toLong() + limit).toInt()
    var lines = 0
    for (i in from until most) if (text[i] == '\n' && ++lines == PART_LINES) return i + 1
    if (most == text.length) return most
    val nearest = maxOf(from + limit / 2, most - MAX_ADDRESS - 100)
    for (i in most downTo nearest + 1) if (text[i - 1].isWhitespace()) return i
    ADDRESS.findAll(text.substring(from, minOf(text.length, most + MAX_AUTHORITY)))
        .firstOrNull { from + it.range.last >= most }?.let { from + it.range.first }
        ?.let { if (it in nearest until most) return it }
    return if (text[most - 1].isHighSurrogate() && most - 1 > from) most - 1 else most
}

/** The first [max] characters of a text of any length on one line, for a preview. */
fun previewLine(text: String, max: Int = 300): String {
    val line = StringBuilder()
    for (c in text) {
        if (!c.isWhitespace()) line.append(c) else if (line.isNotEmpty() && line.last() != ' ') line.append(' ')
        if (line.length == max) break
    }
    if (line.isNotEmpty() && line.last().isHighSurrogate()) line.setLength(line.length - 1)
    return line.trim().toString()
}

/**
 * [text] with its web addresses to tap ([webLinks]): the dialog first ([OpenLinkDialog]); and the accounts it calls
 * ([mentionsIn]), whose profile a tap opens. A very long text would stop
 * the screen while it is laid out: a preview ([maxLines]) takes its beginning only, the whole text shows by parts
 * ([textPart]), the next one on a tap. [selectable]: links show whole ([linkLabel]).
 */
@Composable
fun LinkedText(text: String, style: TextStyle, maxLines: Int = Int.MAX_VALUE, selectable: Boolean = false) {
    if (maxLines < Int.MAX_VALUE) {
        LinkedPart(remember(text) { text.substring(0, textPart(text, 0, PREVIEW_PART)) }, style, maxLines, selectable)
        return
    }
    val first = remember(text) { textPart(text, 0) }
    if (first == text.length) {
        LinkedPart(text, style, selectable = selectable)
        return
    }
    var parts by remember(text) { mutableStateOf(listOf(text.substring(0, first))) }
    var end by remember(text) { mutableIntStateOf(first) }
    Column {
        parts.forEach { LinkedPart(it.removeSuffix("\n"), style, selectable = selectable) }
        if (end < text.length) DisableSelection {
            TextButton(onClick = {
                val next = textPart(text, end)
                parts = parts + text.substring(end, next)
                end = next
            }) { Text(t(R.string.social_text_show_more)) }
        }
    }
}

/** The beginning of a text looked at for a preview of a few lines: far more than they hold, a link at their end whole. */
private const val PREVIEW_PART = 5_000

@Composable
private fun LinkedPart(text: String, style: TextStyle, maxLines: Int = Int.MAX_VALUE, selectable: Boolean = false) {
    val links = remember(text) { webLinks(text) }
    val people = LocalMentions.current
    val called = remember(text, people?.addressOf, people?.nameOf) { people?.let { mentionsIn(text, links, it.addressOf, it.nameOf) }.orEmpty() }
    if (links.isEmpty() && called.isEmpty()) {
        Text(text, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
        return
    }
    var opening by remember(text) { mutableStateOf<WebLink?>(null) }
    val color = MaterialTheme.colorScheme.primary
    val openProfile by rememberUpdatedState(people?.open)
    val openPost by rememberUpdatedState(people?.openPost)
    val shown = remember(text, color, called, selectable) {
        val styles = TextLinkStyles(SpanStyle(color = color, textDecoration = TextDecoration.Underline))
        val names = TextLinkStyles(SpanStyle(color = color, fontWeight = FontWeight.Medium))
        buildAnnotatedString {
            var at = 0
            for (item in (links + called).sortedBy { if (it is WebLink) it.start else (it as Mention).start }) when (item) {
                is WebLink -> {
                    append(text, at, item.start)
                    withLink(LinkAnnotation.Clickable(item.address, styles) { if (openPost?.invoke(item.address) != true) opening = item }) { append(linkLabel(item, whole = selectable)) }
                    at = item.end
                }
                is Mention -> {
                    append(text, at, item.start)
                    withLink(LinkAnnotation.Clickable(item.address, names) { openProfile?.invoke(item.address) }) { append(item.label) }
                    at = item.end
                }
            }
            append(text, at, text.length)
        }
    }
    Text(shown, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    opening?.let { OpenLinkDialog(it) { opening = null } }
}

/** Asks before [link] opens in the browser: its site in bold, then the whole address. */
@Composable
fun OpenLinkDialog(link: WebLink, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(t(R.string.link_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(link.host, style = MaterialTheme.typography.titleMedium)
                Text(
                    link.address,
                    Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(t(R.string.link_warning), style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.address)).addCategory(Intent.CATEGORY_BROWSABLE)) }
            }) { Text(t(R.string.link_open)) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { clipboard.setText(AnnotatedString(link.address)); onDismiss() }) { Text(t(R.string.chat_copy)) }
                TextButton(onClick = onDismiss) { Text(t(R.string.common_cancel)) }
            }
        },
    )
}
