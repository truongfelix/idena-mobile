package io.github.truongfelix.idenanode

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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

/**
 * The http and https addresses of [text]. The punctuation after one is the sentence's, a closing bracket too unless
 * the address opened it. One that hides its site ("https://bank.com@other.com") or names none is left as text.
 */
fun webLinks(text: String): List<WebLink> = ADDRESS.findAll(text).mapNotNull { match ->
    val address = withoutPunctuation(match.value)
    val from = address.indexOf("://") + 3
    val to = address.indexOfAny(charArrayOf('/', '?', '#'), from).let { if (it < 0) address.length else it }
    val authority = address.substring(from, to)
    if ('@' in authority) return@mapNotNull null
    val port = authority.substringAfter(':', "")
    if (':' in authority && (port.isEmpty() || port.length > 5 || !port.all { it in '0'..'9' })) return@mapNotNull null
    val host = runCatching { IDN.toASCII(authority.substringBefore(':')).lowercase() }.getOrNull()?.takeIf(HOST::matches) ?: return@mapNotNull null
    val shown = address.substring(0, from).lowercase() + host + (if (port.isEmpty()) "" else ":$port") + address.substring(to)
    WebLink(match.range.first, match.range.first + address.length, host, shown)
}.toList()

private fun withoutPunctuation(address: String): String {
    var end = address.length
    while (end > 0) {
        val last = address[end - 1]
        val opening = when (last) {
            ')' -> '('
            ']' -> '['
            '}' -> '{'
            else -> null
        }
        val part = address.substring(0, end)
        val drop = if (opening != null) part.count { it == last } > part.count { it == opening } else last in ".,;:!?'*…»”’"
        if (!drop) break
        end--
    }
    return address.substring(0, end)
}

/** [text] with its web addresses to tap ([webLinks]): the dialog first ([OpenLinkDialog]). */
@Composable
fun LinkedText(text: String, style: TextStyle, maxLines: Int = Int.MAX_VALUE) {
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
