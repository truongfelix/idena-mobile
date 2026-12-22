package io.github.truongfelix.idenanode

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppActivity() {
    // The taps on the Social notification ([SocialBadge]): each opens the Social tab's Notifications.
    private var showActivity by mutableIntStateOf(0)
    // The taps on the node's notification ([NodeService]): each opens the Node page.
    private var showNode by mutableIntStateOf(0)
    // The taps on a validation reminder ([ValidationReminders]): each opens the Identity page.
    private var showIdentity by mutableIntStateOf(0)
    // The tap on a message notification ([ChatNotifications]): the conversation to open, and a count for each tap.
    private var showChat by mutableStateOf<Pair<Int, String>?>(null)

    private fun takeChat(intent: Intent) {
        intent.getStringExtra(ChatNotifications.EXTRA_OPEN_CHAT)?.let { showChat = ((showChat?.first ?: 0) + 1) to it }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // The opening screen stays until the first frame; the screen itself has the theme of the others.
        setTheme(R.style.Theme_IdenaNode)
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.getBooleanExtra(SocialBadge.EXTRA_SHOW_ACTIVITY, false)) showActivity++
        if (savedInstanceState == null && intent.getBooleanExtra(ReleaseCheck.EXTRA_SHOW_RELEASE, false)) ReleaseUi.shown = true
        if (savedInstanceState == null && intent.getBooleanExtra(NodeService.EXTRA_SHOW_NODE, false)) showNode++
        if (savedInstanceState == null && intent.getBooleanExtra(ValidationReminders.EXTRA_SHOW_IDENTITY, false)) showIdentity++
        if (savedInstanceState == null) takeChat(intent)
        // The setting before the first frame: the question never shows to someone who answered it.
        ReleaseUi.on = ReleaseCheck.setting(this)
        setContent {
            AppTheme {
                Scaffold { padding ->
                    var welcome by rememberSaveable { mutableStateOf(Welcome.due(this)) }
                    var choice by remember { mutableStateOf<WelcomeChoice?>(null) }
                    if (welcome) {
                        WelcomeScreen(Modifier.padding(padding)) {
                            Welcome.finish(this)
                            choice = it
                            welcome = false
                        }
                    } else {
                        MainScreen(showActivity, showNode, showIdentity, showChat, choice, Modifier.padding(padding))
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(SocialBadge.EXTRA_SHOW_ACTIVITY, false)) showActivity++
        if (intent.getBooleanExtra(ReleaseCheck.EXTRA_SHOW_RELEASE, false)) ReleaseUi.shown = true
        if (intent.getBooleanExtra(NodeService.EXTRA_SHOW_NODE, false)) showNode++
        if (intent.getBooleanExtra(ValidationReminders.EXTRA_SHOW_IDENTITY, false)) showIdentity++
        takeChat(intent)
    }
}

@Composable
private fun MainScreen(showActivity: Int, showNode: Int, showIdentity: Int, showChat: Pair<Int, String>?, welcomeChoice: WelcomeChoice?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    // Social is the app; Identity, Wallet and Node are pages over it, opened from a menu that slides from the right.
    // Without a key it starts on Identity (B-101), its Key card ready for who comes from the welcome to it.
    val hasKey = remember { NodeSettings.hasKey(context) }
    var page by rememberSaveable { mutableStateOf(startPage(hasKey, welcomeChoice)) }
    val menu = rememberDrawerState(DrawerValue.Closed)
    // The Social state lives while the app runs, so that its notifications work while a page is open.
    val scope = rememberCoroutineScope()
    val social = remember { SocialModel(context.applicationContext, scope) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val notices = remember { SnackbarHostState() }
    // The node's state, for the menu, its pages and the title row.
    val node = remember { NodeModel(context.applicationContext) }
    val setSync = rememberSetSync(node)
    // The Idena ads, in the Social feed and at the foot of the pages.
    val ads = remember { AdsModel.of(context) }
    val keep = remember { PageKeep(welcomeChoice, RouterPortModel(context.applicationContext), scope) }
    var socialInfo by remember { mutableStateOf(false) }
    val menuOpen = menu.targetValue == DrawerValue.Open
    // The menu's offset once it rests closed; the menu is shown from the first pixel a swipe moves it.
    var closedOffset by remember { mutableFloatStateOf(Float.NaN) }
    LaunchedEffect(menu) {
        snapshotFlow { if (menu.currentValue == DrawerValue.Closed && menu.targetValue == DrawerValue.Closed && !menu.isAnimationRunning) menu.currentOffset else Float.NaN }
            .collect { if (!it.isNaN()) closedOffset = it }
    }
    val menuShown by remember {
        derivedStateOf {
            menu.targetValue == DrawerValue.Open || menu.currentValue == DrawerValue.Open || menu.isAnimationRunning ||
                !closedOffset.isNaN() && menu.currentOffset > closedOffset + 0.5f
        }
    }

    fun show(next: AppPage) {
        // The keyboard of a field left behind.
        focus.clearFocus()
        page = next
        scope.launch { menu.close() }
    }

    // An app update, a force stop or Android ends the node without switching sync off: start it again at each return to
    // the app, before the first read. The service ignores the start when the node already runs.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { NodeService.startAgain(context) }
    }
    LaunchedEffect(social) { social.run(lifecycle) }
    LaunchedEffect(node) { node.run(lifecycle) }
    LaunchedEffect(ads) { ads.run(lifecycle) }
    val onSocial = page == AppPage.Social && !menuOpen
    LaunchedEffect(onSocial, socialInfo) {
        // The reading's details show it going on: the whole scan runs under them too.
        social.visible = onSocial || socialInfo
        node.nodeTabVisible = !onSocial
    }
    LaunchedEffect(showActivity) {
        if (showActivity > 0) {
            show(AppPage.Social)
            social.showActivity()
        }
    }
    // A notification's page from its top, where what it tells of is, not from the place it was left at.
    LaunchedEffect(showNode) {
        if (showNode > 0) {
            show(AppPage.Node)
            keep.scroll(AppPage.Node).scrollTo(0)
        }
    }
    LaunchedEffect(showIdentity) {
        if (showIdentity > 0) {
            show(AppPage.Identity)
            keep.scroll(AppPage.Identity).scrollTo(0)
        }
    }
    LaunchedEffect(showChat) {
        showChat?.let {
            show(AppPage.Social)
            social.showChat(it.second)
        }
    }
    LaunchedEffect(social) {
        for (key in social.hiddenNotices) {
            val result = notices.showSnackbar(t(R.string.chat_hidden_notice), actionLabel = t(R.string.chat_hidden_undo), duration = SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) social.chats.setHidden(key, false)
        }
    }
    LaunchedEffect(social) {
        for (notice in social.notices) {
            val result = notices.showSnackbar(notice, actionLabel = t(R.string.node_notice_view), withDismissAction = true, duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) {
                show(AppPage.Social)
                social.showActivity()
            }
        }
    }

    // The app's text a bit larger than Material's defaults (the validation screens keep them).
    MaterialTheme(typography = MaterialTheme.typography.scaled(1.12f)) {
        // A drawer opens from the start side: the right side is the start of a right-to-left layout, and both the
        // menu and the screen are laid out left to right again inside it.
        val direction = LocalLayoutDirection.current
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            ModalNavigationDrawer(
                drawerState = menu,
                // A swipe to the left opens the menu, where nothing under the finger scrolls sideways (the chips'
                // rows, a zoomed picture take it first); the system's Back gesture keeps the screen's edges.
                gesturesEnabled = true,
                drawerContent = {
                    CompositionLocalProvider(LocalLayoutDirection provides direction) {
                        // Laid out left to right again: the screen's side of the menu is its start, rounded, and
                        // its outer side, the end, keeps clear of the system bars.
                        ModalDrawerSheet(
                            Modifier.fillMaxWidth(0.86f),
                            drawerShape = RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp),
                            windowInsets = WindowInsets.systemBars.only(WindowInsetsSides.Vertical + WindowInsetsSides.End),
                        ) {
                            // The drawer composes its content while closed too: the menu only while it shows.
                            if (menuShown) AppMenu(node, social, onPage = ::show, onClose = { scope.launch { menu.close() } })
                        }
                    }
                },
            ) {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    Box(modifier.fillMaxSize()) {
                        Covered(page != AppPage.Social) {
                            SocialHome(node, social, ads.ads, setSync, onMenu = { focus.clearFocus(); scope.launch { menu.open() } }, onPage = ::show)
                        }
                        if (page != AppPage.Social) {
                            AppPageView(page, node, social, ads.ads, keep, setSync, onReading = { socialInfo = true }, onPage = ::show)
                        }
                    }
                }
            }
        }
        // Added after Social's own Back, and again each time there is something to close: it comes first.
        appBack(menuOpen, page)?.let { back ->
            BackHandler {
                when (back) {
                    AppBack.CloseMenu -> scope.launch { menu.close() }
                    is AppBack.Show -> show(back.page)
                }
            }
        }
        // The Social notices over the menu and its scrim too: above a page's ad banner, or the Social bar.
        Box(modifier.fillMaxSize()) {
            SnackbarHost(notices, Modifier.align(Alignment.BottomCenter).padding(bottom = if (page == AppPage.Social) SOCIAL_BAR_HEIGHT else AD_BANNER_HEIGHT))
        }
        node.state.status?.takeUnless { it.accountPending }?.let { key(it.address) { MiningDialog(keep.mining(it.address), scope) { node.refresh() } } }
        if (socialInfo) SocialInfoDialog(social, node.view?.peers) { socialInfo = false }
        ReleaseDialogs(remember { NodeSettings.hasKey(context) })
    }
}

/** [content], kept as it is but neither drawn nor touched nor read aloud while [covered] by a page. */
@Composable
private fun Covered(covered: Boolean, content: @Composable () -> Unit) {
    Box(
        Modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) { if (!covered) placeable.place(0, 0) }
        },
    ) { content() }
}

/** Social with the app's title row over it: the node's dot, the menu, and one strip while something needs the person ([titleNotice]). */
@Composable
private fun SocialHome(node: NodeModel, social: SocialModel, ads: List<ChainAd>, setSync: (Boolean) -> Unit, onMenu: () -> Unit, onPage: (AppPage) -> Unit) {
    var guideShown by remember { mutableStateOf(false) }
    val state = node.state
    // A conversation, a thread or the editor keeps its room: the flips to make are told over the lists only.
    val onList = social.pages.isEmpty() && social.sending.draft == null
    val notice = if (!node.state.isRead) null else titleNotice(
        validationOpen = node.validationOpen,
        health = node.bar.health,
        hasKey = state.hasKey,
        syncEnabled = state.syncEnabled,
        guideShown = guideShown,
        flipsMissing = if (onList) node.flipsMissing else 0,
        untilValidation = state.status?.let { parseValidationTime(it.nextValidation) }?.let { Duration.between(Instant.now(), it) },
    )
    val titleBar: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
            TitleRow(node, onNode = { onPage(AppPage.Node) }, onMenu = onMenu)
            notice?.let { TitleStrip(it, node, onSync = { setSync(true) }, onPage = onPage) }
            // Everything sent and waiting for its block, one line (B-81).
            InFlightLine(social.sending.inFlight)
            social.sending.sendStatus?.let {
                Text(
                    it,
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    val quota = node.flipQuota?.takeIf { it.missing > 0 }
    // The way to Idena Social while it has nothing to show (B-128); the time spent on its step.
    val guideInput = node.guideInput()
    val step = guideStep(guideInput)
    val stepSince = remember(step) { SystemClock.elapsedRealtime() }
    val stepMs = SystemClock.elapsedRealtime() - stepSince
    val guide = syncGuide(guideInput, stepMs)
    CompositionLocalProvider(LocalOpenIdentity provides { onPage(AppPage.Identity) }) {
        SocialScreen(
            social, ads, titleBar, Modifier.fillMaxSize(),
            myTask = quota?.let { { FlipsDueCard(it) } },
            guide = {
                DisposableEffect(Unit) {
                    guideShown = true
                    onDispose { guideShown = false }
                }
                SyncGuideCard(guide, state, stepMs / 60_000, onSync = { setSync(true) }, onPage = onPage)
            },
        )
    }
}

/** The [page] over Social, in its frame, the ad banner at its foot. */
@Composable
private fun AppPageView(
    page: AppPage,
    node: NodeModel,
    social: SocialModel,
    ads: List<ChainAd>,
    keep: PageKeep,
    setSync: (Boolean) -> Unit,
    onReading: () -> Unit,
    onPage: (AppPage) -> Unit,
) {
    val context = LocalContext.current
    val ready = node.state.status?.takeUnless { it.accountPending }
    if (page == AppPage.Wallet) NetworkReads(node, keep)
    if (page == AppPage.Node || page == AppPage.Advanced) RouterPortReads(node, keep.routerPort)
    PageFrame(
        page.title,
        keep.scroll(page),
        onBack = { page.parent?.let(onPage) },
        status = { if (page != AppPage.Node) NodeDot(node, withWord = !largeFonts() && page != AppPage.Advanced) { onPage(AppPage.Node) } },
        footer = { AdBanner(ads) },
    ) {
        when (page) {
            AppPage.Social -> Unit
            AppPage.Identity -> IdentityPage(node, social, keep, setSync, onPage)
            AppPage.Wallet -> WalletPage(node, social, keep, setSync)
            AppPage.Node -> NodePage(node, keep, setSync, onReading, onPage)
            AppPage.Invitations -> PageCard {
                if (ready == null) Text(t(R.string.menu_after_sync), style = MaterialTheme.typography.bodyMedium)
                else key(ready.address) { InvitationsSection(ready, social.people, keep.invites(ready.address), keep.scope) { keep.scope.launch { node.refresh() } } }
            }
            AppPage.Advanced -> AdvancedSettings(
                node.state,
                delegation = { DelegationSection(it, keep.mining(it.address)) },
                routerPort = { onUsePort ->
                    RouterPortRow(keep.routerPort, node.state.syncEnabled, ready?.let { parseValidationTime(it.nextValidation) }, onUsePort)
                },
                onChanged = { node.optionsChanged() },
                onRestart = { NodeService.restart(context) },
            )
        }
    }
}

private val AppPage.title: String
    get() = when (this) {
        AppPage.Social -> "Idena"
        AppPage.Identity -> t(R.string.profile_identity)
        AppPage.Wallet -> t(R.string.wallet_title)
        AppPage.Node -> t(R.string.node_tab_node)
        AppPage.Invitations -> t(R.string.wallet_invite_invitations)
        AppPage.Advanced -> t(R.string.node_advanced_settings)
    }

/**
 * The router port row's reads: on Wi-Fi when the page shows, the router found before, else a search by the node
 * process (followed every 15 s); then the router's state every minute.
 */
@Composable
private fun RouterPortReads(node: NodeModel, routerPort: RouterPortModel) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val state = node.state
    LaunchedEffect(state.syncEnabled, state.network) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            routerPort.refresh(state.syncEnabled, search = true)
            while (true) {
                delay(if (routerPort.state is RouterPortState.Searching) 15_000L else 60_000L)
                routerPort.refresh(state.syncEnabled, search = false)
            }
        }
    }
}

/**
 * The APY's network data reads every identity: every 10 minutes, once the node is synced; the last read is kept while
 * the Wallet page is closed, so that opening it again does not read it before its 10 minutes. The node's state is read at
 * each turn (one captured once would stay the first one).
 */
@Composable
private fun NetworkReads(node: NodeModel, keep: PageKeep) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(Unit) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            readEveryTenMinutes(
                ready = { node.state.status?.let { !it.syncing && !it.accountPending } == true },
                last = { keep.network?.let { keep.networkAt } },
                now = SystemClock::elapsedRealtime,
                pause = { delay(it) },
                read = {
                    withContext(Dispatchers.IO) {
                        runCatching { NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context)).networkRewards() }.getOrNull()
                    }?.let {
                        keep.network = it
                        keep.networkAt = SystemClock.elapsedRealtime()
                    }
                },
            )
        }
    }
}

/** On my Social profile while required flips are missing: what happens without them, and Make a flip. */
@Composable
private fun FlipsDueCard(quota: FlipQuota) {
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                tp(R.plurals.profile_flips_missing, quota.missing, quota.missing, quota.missingOutcomeLabel),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            if (quota.canMake) Button(onClick = { context.startActivity(Intent(context, FlipActivity::class.java)) }) { Text(t(R.string.profile_make_flip)) }
        }
    }
}

/** Every text style [factor] times larger, font size and line height. */
private fun Typography.scaled(factor: Float): Typography {
    fun TextStyle.scaled() = copy(
        fontSize = if (fontSize.isSpecified) fontSize * factor else fontSize,
        lineHeight = if (lineHeight.isSpecified) lineHeight * factor else lineHeight,
    )
    return Typography(
        displayLarge = displayLarge.scaled(), displayMedium = displayMedium.scaled(), displaySmall = displaySmall.scaled(),
        headlineLarge = headlineLarge.scaled(), headlineMedium = headlineMedium.scaled(), headlineSmall = headlineSmall.scaled(),
        titleLarge = titleLarge.scaled(), titleMedium = titleMedium.scaled(), titleSmall = titleSmall.scaled(),
        bodyLarge = bodyLarge.scaled(), bodyMedium = bodyMedium.scaled(), bodySmall = bodySmall.scaled(),
        labelLarge = labelLarge.scaled(), labelMedium = labelMedium.scaled(), labelSmall = labelSmall.scaled(),
    )
}

/** The app's colors: light or dark as the phone's setting (the themes keep the phone's forced dark off). */
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors, content = content)
}

@Composable
internal fun Field(name: String, value: String, color: Color = Color.Unspecified) {
    Row {
        Text(name, Modifier.width(96.dp), style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

/**
 * Reads every 10 minutes while [ready] (asked at each turn: a value captured once would stay the first one), else
 * looks again after 30 s; [last] is when the kept value was read (null: none yet), so that a restart waits out its 10
 * minutes. Runs until cancelled.
 */
internal suspend fun readEveryTenMinutes(
    ready: () -> Boolean,
    last: () -> Long?,
    now: () -> Long,
    pause: suspend (Long) -> Unit,
    read: suspend () -> Unit,
) {
    while (true) {
        if (ready()) {
            val wait = (last() ?: Long.MIN_VALUE / 2) + 10 * 60_000L - now()
            if (wait > 0) {
                pause(wait)
                continue
            }
            read()
            pause(10 * 60_000L)
        } else {
            pause(30_000L)
        }
    }
}

/** "57%": a share (stake kept, APY) as a percentage, rounded down so it never shows more than it is. */
internal fun percent(share: Double): String = "${(share * 100 + 1e-9).toLong()}%"

/** An iDNA amount with all its decimals, for the confirmation of its payment: [idna] cuts them. */
internal fun exactIdna(amount: BigDecimal): String = amount.stripTrailingZeros().toPlainString() + " iDNA"

/** Formats an iDNA amount from the node (a decimal string) with at most 4 decimals. */
internal fun idna(amount: String): String = try {
    BigDecimal(amount).setScale(4, RoundingMode.DOWN).stripTrailingZeros().toPlainString() + " iDNA"
} catch (e: NumberFormatException) {
    amount
}
