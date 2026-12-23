package io.github.truongfelix.idenanode

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The banner's height: the screen keeps the room for it. */
val AD_BANNER_HEIGHT = 56.dp

/** How long each item of the banner shows. */
private const val ROTATION_MS = 10_000L

/** What the banner rotates: the ads, then the developer's note. */
private sealed interface BannerItem {
    class Ad(val ad: ChainAd) : BannerItem
    data object DevNote : BannerItem
}

/**
 * The banner at the foot of the pages (Identity, Wallet, Node): the approved Idena ads for this identity in turn, and the
 * developer's note. A tap opens the item.
 */
@Composable
fun AdBanner(ads: List<ChainAd>, modifier: Modifier = Modifier) {
    val items = remember(ads) { bannerItems(ads) }
    var index by remember(items) { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<BannerItem?>(null) }
    LaunchedEffect(items) {
        while (items.size > 1) {
            delay(ROTATION_MS)
            index = (index + 1) % items.size
        }
    }
    // Taller with large fonts, so that its two lines stay whole.
    Surface(modifier.fillMaxWidth().heightIn(min = AD_BANNER_HEIGHT), color = MaterialTheme.colorScheme.surfaceVariant) {
        Crossfade(items[index % items.size], label = "ad") { item -> BannerRow(item) { open = item } }
    }
    ItemDialog(open) { open = null }
}

/**
 * The ad shown in the Social feed after each [POSTS_PER_AD] posts: the ads and the developer's note in
 * turn, [number] being the ad's place in the feed (0 the first). A tap opens it.
 */
@Composable
fun FeedAd(ads: List<ChainAd>, number: Int, modifier: Modifier = Modifier) {
    val items = remember(ads) { bannerItems(ads) }
    val item = items[number % items.size]
    var open by remember { mutableStateOf(false) }
    Surface(
        modifier.fillMaxWidth().heightIn(min = AD_BANNER_HEIGHT).clip(RoundedCornerShape(12.dp)),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) { BannerRow(item) { open = true } }
    if (open) ItemDialog(item) { open = false }
}

private fun bannerItems(ads: List<ChainAd>): List<BannerItem> = ads.map { BannerItem.Ad(it) } + BannerItem.DevNote

/** One item of the banner on one line: its image, title and line, and what it is. */
@Composable
private fun BannerRow(item: BannerItem, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = AD_BANNER_HEIGHT).clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (item) {
            is BannerItem.Ad -> AdLine(item.ad.content)
            BannerItem.DevNote -> {
                Box(
                    Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Outlined.Build, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer) }
                // The ads' place: anyone can publish an ad here.
                BannerText(DEV_NOTE_TITLE, DEV_NOTE_LINE, t(R.string.ads_label_ads))
            }
        }
    }
}

@Composable
private fun ItemDialog(item: BannerItem?, onDismiss: () -> Unit) {
    when (item) {
        is BannerItem.Ad -> AdDialog(item.ad, onDismiss)
        BannerItem.DevNote -> DevNoteDialog(onDismiss)
        null -> {}
    }
}

/** An ad on one line, in the banner and in the form's preview: its thumbnail, title and line, and that it is an ad. */
@Composable
internal fun RowScope.AdLine(content: AdContent) {
    AdImage(content.thumb, maxSide = 160, Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)))
    BannerText(content.title, content.desc, t(R.string.ads_label_ad))
}

/** Whether the fonts leave no room for a third text on a line: at 1.3 already, unlike [largeFonts]. */
@Composable
@ReadOnlyComposable
internal fun wideFonts(): Boolean = LocalDensity.current.fontScale > 1.15f

/** [title] and [line], with the [label] at the right, or before the line with [wideFonts], so that the title keeps its room. */
@Composable
private fun RowScope.BannerText(title: String, line: String, label: String) {
    val inLine = wideFonts()
    Column(Modifier.weight(1f).padding(start = 12.dp, end = if (inLine) 0.dp else 12.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            if (inLine) "$label · $line" else line,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (!inLine) Label(label)
}

@Composable
internal fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** An ad's image, decoded off the main thread at most [maxSide] pixels; a plain box while missing. */
@Composable
internal fun AdImage(bytes: ByteArray?, maxSide: Int, modifier: Modifier, contentScale: ContentScale = ContentScale.Crop) {
    val image by produceState<ImageBitmap?>(null, bytes) {
        value = bytes?.let { withContext(Dispatchers.Default) { decodeScaled(it, maxSide) } }
    }
    val decoded = image
    if (decoded != null) {
        Image(decoded, contentDescription = null, modifier = modifier, contentScale = contentScale)
    } else {
        Box(modifier.background(MaterialTheme.colorScheme.outlineVariant))
    }
}

/** An ad: its image, text and link, who paid for it; the link opens only from the dialog every link goes through ([OpenLinkDialog]). */
@Composable
internal fun AdDialog(ad: ChainAd, onDismiss: () -> Unit) {
    val link = adLink(ad.content.url)
    val opens = remember(link) { link?.let(::adWebLink) }
    var opening by remember { mutableStateOf(false) }
    if (opening && opens != null) {
        OpenLinkDialog(opens) { opening = false }
        return
    }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(ad.content.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (ad.content.media != null) {
                    AdImage(
                        ad.content.media, maxSide = 1080,
                        Modifier.fillMaxWidth().heightIn(max = 280.dp).clip(RoundedCornerShape(8.dp)),
                        contentScale = ContentScale.Fit,
                    )
                }
                if (ad.content.desc.isNotEmpty()) Text(ad.content.desc)
                link?.let { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                Text(
                    t(R.string.ads_paid_by, ad.author.take(8), ad.author.takeLast(4), idna(ad.burnt)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            if (opens != null) TextButton(onClick = { opening = true }) { Text(t(R.string.ads_open_link)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(t(R.string.common_close)) } },
    )
}

val DEV_NOTE_TITLE: String get() = t(R.string.ads_dev_note_title)
val DEV_NOTE_LINE: String get() = t(R.string.ads_dev_note_line)

/** The package this app belongs to: its GitHub repositories (their names say what each one is). */
private val PACKAGE = listOf(
    "truongfelix/idena-go",
    "truongfelix/idena-desktop",
    "truongfelix/idena-mobile",
    "truongfelix/idena-profile",
)

/** The original code and the contributors, direct and indirect, with what the package owes them. */
private val CREDITS: List<Pair<String, String>>
    get() = listOf(
        "idena-network" to t(R.string.ads_credit_idena_network),
        "ubiubi18" to t(R.string.ads_credit_ubiubi18),
        "N3CR0M4NC3R-dev/idena.social" to t(R.string.ads_credit_social),
    )

/**
 * The developer's note: a community package, not the original team's; its repositories, the credits, the
 * dev's view on mining and reported flips, an invitation to help, and the avatars' credits.
 */
@Composable
private fun DevNoteDialog(onDismiss: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(DEV_NOTE_TITLE) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(t(R.string.ads_dev_note_community), fontWeight = FontWeight.Medium)
                Column { PACKAGE.forEach { GitHubLink(it) } }
                Text(t(R.string.ads_dev_note_thanks), style = MaterialTheme.typography.bodyMedium)
                CREDITS.forEach { (path, what) -> GitHubLink(path, what) }
                HorizontalDivider()
                Text(t(R.string.ads_dev_note_belief))
                Text(
                    t(R.string.ads_dev_note_proposal),
                    fontWeight = FontWeight.Medium,
                )
                COMMUNITY.forEach { (name, url) -> Link(name, url) }
                HorizontalDivider()
                Text(t(R.string.ads_dev_note_help))
                Text(
                    t(R.string.ads_dev_note_avatars),
                    style = MaterialTheme.typography.bodySmall,
                    color = muted,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(t(R.string.common_close)) } },
    )
}

/** Where the community talks (idena.social is the Social tab). */
internal val COMMUNITY = listOf(
    "Telegram" to "https://t.me/IdenaNetworkPublic",
    "Discord" to "https://discord.com/invite/idena-community-634481767352369162",
)

/** [name] as a link to [url], with the address under it. */
@Composable
private fun Link(name: String, url: String) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().clickable { openInBrowser(context, url) }) {
        Text(name, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
        Text(url.removePrefix("https://"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A GitHub account or repository ([path]) as a link, with [what] it is under it if given. */
@Composable
private fun GitHubLink(path: String, what: String? = null) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().clickable { openInBrowser(context, "https://github.com/$path") }) {
        Text(path, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
        what?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** Opens [url] in the browser; nothing happens if the phone has no browser. */
private fun openInBrowser(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}
