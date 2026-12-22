package io.github.truongfelix.idenanode

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CoroutineScope

/*
 * Where the app is: Social, or one of the pages the menu opens over it (Identity, Wallet, Node), or a page of those
 * (the invitations, the advanced settings). The menu slides from the right over any of them.
 */

/** A page over Social; [parent] is where Back goes. */
enum class AppPage(val parent: AppPage?) {
    Social(null),
    Identity(Social),
    Wallet(Social),
    Node(Social),
    Invitations(Identity),
    Advanced(Node),
}

/** The page shown when the main screen first shows: without a key, Identity to make or import one, unless the person looks around. */
fun startPage(hasKey: Boolean, choice: WelcomeChoice?): AppPage =
    if (!hasKey && choice != WelcomeChoice.LookAround) AppPage.Identity else AppPage.Social

/** Opens the Identity page, from the own profile in Social; null where there is none to open. */
val LocalOpenIdentity = staticCompositionLocalOf<(() -> Unit)?> { null }

/** What Back does before Social's own Back: close the menu, then leave the page. */
sealed interface AppBack {
    data object CloseMenu : AppBack
    data class Show(val page: AppPage) : AppBack
}

/** Back's step with the menu open or not over [page]; null on Social, which has its own. */
fun appBack(menuOpen: Boolean, page: AppPage): AppBack? = when {
    menuOpen -> AppBack.CloseMenu
    else -> page.parent?.let { AppBack.Show(it) }
}

/**
 * What the pages keep while they are not shown: their places, the network's rewards read last and when, the router port,
 * and the mining change, the transaction and the invitations under way, followed in [scope] (the main screen's) whatever page is shown.
 * [keyStart]: what the Key card starts with, once.
 */
class PageKeep(keyStart: WelcomeChoice?, val routerPort: RouterPortModel, val scope: CoroutineScope) {
    var keyStart by mutableStateOf(keyStart)
    private val scrolls = AppPage.entries.associateWith { ScrollState(0) }
    var network by mutableStateOf<NetworkRewards?>(null)
    var networkAt = 0L
    val mining = StateByAccount { MiningActionState() }
    val wallet = StateByAccount { WalletActionState() }
    val invites = StateByAccount { InviteActionState() }

    fun scroll(page: AppPage): ScrollState = scrolls.getValue(page)
}

/** One state per account: after a change of key, nothing asked or told for the account before shows. */
class StateByAccount<T>(private val create: () -> T) {
    private val states = mutableMapOf<String, T>()

    operator fun invoke(address: String): T = states.getOrPut(address.lowercase(), create)
}
