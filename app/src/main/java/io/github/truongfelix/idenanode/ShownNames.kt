package io.github.truongfelix.idenanode

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// The names shown outside Social (History, oracle votings), as the desktop's useShownName: the name given in Social on
// this phone, else the name claimed in the profiles contract while its holder is in good standing.

private fun rpc(context: Context) = NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context))

/**
 * The names of [addresses] (lowercase) from the People list ([people], by lowercase address) and the [profiles] read
 * for them: only those with a name.
 */
fun namesFor(addresses: Collection<String>, people: Map<String, Person>, profiles: Collection<ContractProfile>): Map<String, String> {
    val all = mergedNames(peopleNames(people), shownNames(profiles))
    return addresses.map { it.lowercase() }.distinct().mapNotNull { a -> all[a]?.let { a to it } }.toMap()
}

/** [address] as a line shows it: its name and the short address ("@alice · 0xaaaa…0001"), " (you)" when it is [me]. */
fun namedAddress(address: String, names: Map<String, String>, me: String?): String {
    val short = shortAddress(address)
    val shown = names[address.lowercase()]?.let { "$it · $short" } ?: short
    return if (address.equals(me, ignoreCase = true)) t(R.string.socialb_title_you, shown) else shown
}

/** How many profiles one request asks for: the node refuses a request over 2 MB, and each profile is several reads in it. */
internal const val PROFILES_AT_ONCE = 200

/**
 * Adds to [known] the profiles of those of [addresses] it does not have, [PROFILES_AT_ONCE] by one [read], and calls
 * [onPart] after each. A read that fails ends it: what was read stays, the rest is asked for the next time.
 */
internal inline fun readProfiles(
    addresses: Collection<String>,
    known: MutableMap<String, ContractProfile>,
    read: (List<String>) -> Map<String, ContractProfile>,
    onPart: () -> Unit,
) {
    for (part in addresses.filter { it !in known }.chunked(PROFILES_AT_ONCE)) {
        known += runCatching { read(part) }.getOrElse { return }
        onPart()
    }
}

/**
 * The names to show for [addresses], read once per set (the People list and the profiles contract, through the
 * app's own node); empty while they are read. When the node does not answer, those given on the phone show, and the
 * other addresses alone.
 */
@Composable
fun rememberShownNames(addresses: Collection<String>): Map<String, String> = namesOf(addresses, keep = false)

/** As [rememberShownNames], for a list that grows: an address whose profile was read is not asked for again. */
@Composable
internal fun rememberKeptNames(addresses: Collection<String>): Map<String, String> = namesOf(addresses, keep = true)

@Composable
private fun namesOf(addresses: Collection<String>, keep: Boolean): Map<String, String> {
    val context = LocalContext.current
    val key = addresses.map { it.lowercase() }.distinct().sorted()
    val kept = remember { ConcurrentHashMap<String, ContractProfile>() }
    val names by produceState(emptyMap<String, String>(), key) {
        if (key.isEmpty()) return@produceState
        val before = value
        value = withContext(Dispatchers.IO) {
            val people = runCatching { SocialStore.people(context) }.getOrDefault(emptyMap())
            // Only the addresses without a name given on the phone need the contract.
            val local = peopleNames(people)
            val profiles: MutableMap<String, ContractProfile> = if (keep) kept else HashMap()
            val source = NodeProfilesSource(rpc(context))
            readProfiles(key.filter { it !in local }, profiles, source::profiles) {
                ensureActive()
                // As they come; the names shown before stay until all are read.
                value = before + namesFor(key, people, profiles.values)
            }
            namesFor(key, people, profiles.values)
        }
    }
    return names
}
