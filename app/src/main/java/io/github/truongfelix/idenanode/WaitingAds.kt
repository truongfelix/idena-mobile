package io.github.truongfelix.idenanode

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** How long each ad shows, the most burnt first, as the desktop app's (useRotateAds). */
private val AD_TURNS_MS = listOf(10_000L, 7_000L, 5_000L)

/** How long the ad at [index] shows before the next. */
fun adTurnMs(index: Int): Long = AD_TURNS_MS[index.coerceIn(AD_TURNS_MS.indices)]

/**
 * The approved ads while the validator waits (before the short session, and after the answers), as the desktop app's
 * ValidationAdPromotion: one large card at a time, in turn, with a swipe or the arrows to change it. Without an ad, the
 * line of the app's other banners ([FeedAd]: the developer's note, in the ads' place). A tap opens the ad here; its
 * link leaves the app only from there.
 */
@Composable
fun WaitingAds(ads: List<ChainAd>, modifier: Modifier = Modifier) {
    if (ads.isEmpty()) {
        FeedAd(ads, 0, modifier)
        return
    }
    val pager = rememberPagerState { ads.size }
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf<ChainAd?>(null) }
    // Each ad gets its whole turn, also after a swipe; none passes while one is open.
    LaunchedEffect(pager.settledPage, ads.size, open) {
        while (ads.size > 1 && open == null) {
            delay(adTurnMs(pager.settledPage))
            if (pager.isScrollInProgress) continue
            try {
                pager.animateScrollToPage((pager.settledPage + 1) % ads.size)
            } catch (e: CancellationException) {
                // A finger took the pager over: the turns go on, unless this effect itself ended.
                ensureActive()
            }
        }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HorizontalPager(pager, pageSpacing = 12.dp, verticalAlignment = Alignment.Top) { page ->
            ads.getOrNull(page)?.let { ad -> WaitingAd(ad) { open = ad } }
        }
        if (ads.size > 1) {
            fun turn(by: Int) = scope.launch { pager.animateScrollToPage((pager.currentPage + by + ads.size) % ads.size) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { turn(-1) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = t(R.string.ads_previous)) }
                ads.indices.forEach { i ->
                    val color = if (i == pager.currentPage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                    Box(Modifier.padding(horizontal = 4.dp).size(8.dp).background(color, CircleShape))
                }
                IconButton(onClick = { turn(1) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = t(R.string.ads_next)) }
            }
        }
    }
    open?.let { AdDialog(it) { open = null } }
}

/** One ad as a card: its picture, title, description and link, who sponsors it and what was burnt for it. */
@Composable
private fun WaitingAd(ad: ChainAd, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onOpen), color = colors.surfaceContainerHigh) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            (ad.content.media ?: ad.content.thumb)?.let {
                AdImage(it, maxSide = 720, Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Fit)
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (wideFonts()) Label(t(R.string.ads_label_ad))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(ad.content.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!wideFonts()) Label(t(R.string.ads_label_ad))
                }
                // Two lines whatever the text: the card keeps its height from one ad to the next.
                Text(ad.content.desc, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    adLink(ad.content.url).orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val sponsor = @Composable { modifier: Modifier ->
                AdFact(t(R.string.ads_sponsored_by), modifier) {
                    Avatar(ad.author, 18.dp)
                    FactText(shortAddress(ad.author))
                }
            }
            val burnt = @Composable { modifier: Modifier -> AdFact(t(R.string.ads_burnt_last_day), modifier) { FactText(idna(ad.burnt)) } }
            // One under the other when side by side would cut them.
            if (wideFonts()) {
                sponsor(Modifier.fillMaxWidth())
                burnt(Modifier.fillMaxWidth())
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    sponsor(Modifier.weight(1f))
                    burnt(Modifier.weight(1f))
                }
            }
            Text(t(R.string.ads_watching), style = MaterialTheme.typography.bodySmall, color = Health.Good.color())
        }
    }
}

@Composable
private fun AdFact(label: String, modifier: Modifier, value: @Composable () -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { value() }
    }
}

@Composable
private fun FactText(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
