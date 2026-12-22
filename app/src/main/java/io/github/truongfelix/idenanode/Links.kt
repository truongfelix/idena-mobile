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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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

// No spaces, quotes, controls or invisible direction marks; no "\", which browsers read as "/".
private val ADDRESS = Regex("https?://[^\\s\\\\<>\"\\p{Cntrl}\\p{Cf}]+", RegexOption.IGNORE_CASE)
private val HOST = Regex("^(?=.{1,253}$)[a-z0-9_-]+(\\.[a-z0-9_-]+)+$")

/** The longest web address made a link: a longer one is left as text. */
private const val MAX_ADDRESS = 2_048

/** The longest site and port of an address: a name has at most 253 characters. */
private const val MAX_AUTHORITY = 260

/** The most links in one text (or part of a long one): what follows is left as text. */
const val MAX_LINKS = 50

/**
 * The http and https addresses of [text], the first [MAX_LINKS] at most. The punctuation after one is the sentence's, a
 * closing bracket too unless the address opened it. One that hides its site ("https://bank.com@other.com"), names none
 * or is longer than [MAX_ADDRESS] is left as text.
 */
fun webLinks(text: String): List<WebLink> = ADDRESS.findAll(text).mapNotNull { match ->
    if (match.range.last - match.range.first >= MAX_ADDRESS) return@mapNotNull null
    val address = withoutPunctuation(match.value)
    val from = address.indexOf("://") + 3
    val to = address.indexOfAny(charArrayOf('/', '?', '#'), from).let { if (it < 0) address.length else it }
    if (to - from > MAX_AUTHORITY) return@mapNotNull null
    val authority = address.substring(from, to)
    if ('@' in authority) return@mapNotNull null
    val port = authority.substringAfter(':', "")
    if (':' in authority && (port.isEmpty() || port.length > 5 || !port.all { it in '0'..'9' })) return@mapNotNull null
    val host = runCatching { IDN.toASCII(authority.substringBefore(':')).lowercase() }.getOrNull()?.takeIf(HOST::matches) ?: return@mapNotNull null
    val shown = address.substring(0, from).lowercase() + host + (if (port.isEmpty()) "" else ":$port") + address.substring(to)
    WebLink(match.range.first, match.range.first + address.length, host, shown)
}.take(MAX_LINKS).toList()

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
    ADDRESS.findAll(text.substring(from, minOf(text.length, most + "https://x".length)))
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
 * [text] with its web addresses to tap ([webLinks]): the dialog first ([OpenLinkDialog]). A very long text would stop
 * the screen while it is laid out: a preview ([maxLines]) takes its beginning only, the whole text shows by parts
 * ([textPart]), the next one on a tap.
 */
@Composable
fun LinkedText(text: String, style: TextStyle, maxLines: Int = Int.MAX_VALUE) {
    if (maxLines < Int.MAX_VALUE) {
        LinkedPart(remember(text) { text.substring(0, textPart(text, 0, PREVIEW_PART)) }, style, maxLines)
        return
    }
    val first = remember(text) { textPart(text, 0) }
    if (first == text.length) {
        LinkedPart(text, style)
        return
    }
    var parts by remember(text) { mutableStateOf(listOf(text.substring(0, first))) }
    var end by remember(text) { mutableIntStateOf(first) }
    Column {
        parts.forEach { LinkedPart(it.removeSuffix("\n"), style) }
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
private fun LinkedPart(text: String, style: TextStyle, maxLines: Int = Int.MAX_VALUE) {
    val links = remember(text) { webLinks(text) }
    if (links.isEmpty()) {
        Text(text, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
        return
    }
    var opening by remember(text) { mutableStateOf<WebLink?>(null) }
    val color = MaterialTheme.colorScheme.primary
    val shown = remember(text, color) {
        val styles = TextLinkStyles(SpanStyle(color = color, textDecoration = TextDecoration.Underline))
        buildAnnotatedString {
            var at = 0
            for (link in links) {
                append(text, at, link.start)
                withLink(LinkAnnotation.Clickable(link.address, styles) { opening = link }) { append(text, link.start, link.end) }
                at = link.end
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
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t(R.string.link_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(link.host, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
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
