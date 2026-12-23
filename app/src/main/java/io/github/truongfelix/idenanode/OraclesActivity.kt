package io.github.truongfelix.idenanode

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign

/** The two lists of the Oracles section: the votings, and the ads, which votings review. */
enum class OraclesList(val title: Int) { Votings(R.string.voting_title_list), Ads(R.string.ads_my_ads) }

/** Oracles, opened from the Identity page: the oracle votings and the identity's ads, side by side as on the desktop app. */
class OraclesActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PageTheme {
                Scaffold { padding -> OraclesScreen(onClose = { finish() }, modifier = Modifier.padding(padding)) }
            }
        }
    }
}

@Composable
fun OraclesScreen(onClose: () -> Unit, modifier: Modifier = Modifier) {
    var shown by rememberSaveable { mutableStateOf(OraclesList.Votings) }
    // Each list comes back as it was left: its filter, its message.
    val kept = rememberSaveableStateHolder()
    val tabs: @Composable () -> Unit = { OraclesTabs(shown) { shown = it } }
    kept.SaveableStateProvider(shown) {
        when (shown) {
            OraclesList.Votings -> OracleVotingsScreen(tabs, onClose, modifier)
            OraclesList.Ads -> MyAdsScreen(tabs, onClose, modifier)
        }
    }
}

@Composable
private fun OraclesTabs(shown: OraclesList, onShow: (OraclesList) -> Unit) {
    TabRow(selectedTabIndex = shown.ordinal, containerColor = MaterialTheme.colorScheme.background) {
        OraclesList.entries.forEach { list ->
            Tab(selected = list == shown, onClick = { onShow(list) }, text = { Text(t(list.title), textAlign = TextAlign.Center) }, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
