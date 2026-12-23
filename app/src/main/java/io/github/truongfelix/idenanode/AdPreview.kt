package io.github.truongfelix.idenanode

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The preview of an ad of the list: its draft on the phone, else its content on IPFS. */
@Composable
fun AdPreviewDialog(ad: MyAd, onClose: () -> Unit) {
    val context = LocalContext.current
    val content by produceState<AdContent?>(null, ad) {
        value = withContext(Dispatchers.IO) {
            val draft = ad.draft
            if (draft != null) {
                val store = adStore(context)
                AdContent(draft.title, draft.desc, draft.url, store.thumb(draft.id), store.media(draft.id))
            } else {
                runCatching { (IpfsStore.cached(context, ad.cid) ?: IpfsStore.fetch(context, ad.cid))?.let(::decodeAd) }.getOrNull()
                    ?: AdContent(ad.title, ad.desc, "", ad.thumb, null)
            }
        }
    }
    val shown = content
    if (shown == null) {
        AppDialog(onDismissRequest = onClose, confirmButton = {}, text = { BusyLine() })
    } else {
        AdContentPreview(shown, onClose)
    }
}

/** [content] as the banner and the feed show it, what is not written yet named by its field. */
@Composable
fun AdLinePreview(content: AdContent, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(Modifier.heightIn(min = AD_BANNER_HEIGHT).padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            AdLine(AdContent(content.title.ifBlank { t(R.string.ads_field_title) }, content.desc.ifBlank { t(R.string.ads_field_description) }, content.url, content.thumb, content.media))
        }
    }
}

/** Whether [url] is one of the desktop app's own links, which this app does not open ([adLink]). */
fun isDesktopLink(url: String): Boolean = url.trim().startsWith("dna:", ignoreCase = true)

/** How [content] shows: in the banner, then opened (its picture, text and link). */
@Composable
fun AdContentPreview(content: AdContent, onClose: () -> Unit) {
    val small = MaterialTheme.typography.bodySmall
    AppDialog(
        onDismissRequest = onClose,
        title = { Text(t(R.string.ads_preview)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(t(R.string.ads_preview_in_banner), style = small)
                AdLinePreview(content)
                Text(t(R.string.ads_preview_opened), style = small)
                if (content.media != null) {
                    AdImage(content.media, maxSide = 1080, Modifier.fillMaxWidth().heightIn(max = 280.dp).clip(RoundedCornerShape(8.dp)), ContentScale.Fit)
                }
                Text(content.title.ifBlank { t(R.string.ads_field_title) }, style = MaterialTheme.typography.titleMedium)
                if (content.desc.isNotEmpty()) Text(content.desc)
                if (content.url.isNotEmpty()) Text(content.url, fontFamily = FontFamily.Monospace, style = small)
                if (isDesktopLink(content.url)) QuietText(t(R.string.ads_desktop_link), style = small)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(t(R.string.common_close)) } },
    )
}
