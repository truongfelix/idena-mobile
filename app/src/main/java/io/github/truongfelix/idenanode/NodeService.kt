package io.github.truongfelix.idenanode

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.truongfelix.idenanode.go.mobile.Mobile
import java.io.File
import java.net.ConnectException
import java.text.NumberFormat
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The node's notification: its block and peers, what it says it does while it syncs, the step of its start while
 * only its first RPC answers ([startPhase] not null), or that it does not answer, after [PEER_GRACE_MS].
 */
fun notificationText(status: NodeStatus?, startPhase: StartPhase?, runningForMs: Long?): String {
    if (status == null) {
        return when {
            startPhase != null -> startLabel(startPhase, runningForMs)
            runningForMs == null || runningForMs < PEER_GRACE_MS -> StartPhase.Starting.label
            else -> t(R.string.status_no_answer)
        }
    }
    val format = NumberFormat.getIntegerInstance()
    val block = when {
        status.syncing && status.message.isNotEmpty() -> status.message
        status.syncing && status.highestBlock > 0 -> t(R.string.node_notification_syncing, format.format(status.currentBlock), format.format(status.highestBlock))
        else -> t(R.string.node_notification_block, format.format(status.currentBlock))
    }
    return tp(R.plurals.node_notification_peers, status.peers, block, status.peers)
}

/**
 * Runs the node in the `:node` process while sync is switched on, as a foreground service: it keeps
 * running when the user leaves the app or locks the phone. Stopping ends the process, which is how
 * the node stops (the desktop app ends the node process the same way); the node's databases recover
 * from their journals at the next start.
 */
class NodeService : Service() {

    private val executor = Executors.newSingleThreadExecutor()
    private val routerExecutor = Executors.newSingleThreadExecutor()
    private val searchExecutor = Executors.newSingleThreadExecutor()
    private val socialExecutor = Executors.newSingleThreadExecutor()
    // The notification's reads: the node's start runs on [executor] until the node runs.
    private val statusExecutor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var started = false
    // A read of a node that takes connections but does not answer waits for its timeouts: one read at a time.
    private val reading = AtomicBoolean(false)
    // The watchdog ([NodeWatch]), from the node's start; [freezeHandled] once it found the node stopped, until it
    // answers again; [restarting] once it asked the app for the restart that ends this process.
    private var watch: NodeWatch? = null
    @Volatile private var freezeHandled = false
    @Volatile private var restarting = false
    // The RPC key of this start, once its RPC is open. The service reads its own node with it, not through the app's
    // file: a file not written must not make the watchdog restart a node that runs.
    @Volatile private var openKey: String? = null
    // On the main thread: what the notification says.
    private var shownText = StartPhase.Starting.label
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // The key of the process before; this start's comes once its RPC is open.
        NodeSettings.clearApiKey(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopNode()
            return START_NOT_STICKY
        }
        // Before anything else: Android ends an app whose service, started for the foreground, stops without it.
        if (!startInForeground(notification(shownText)) && !started) {
            // Restarted by Android in the background, where it may refuse: the alarm's start is allowed.
            val delay = startAgainDelayMs(NodeSettings.runningForMs(this), ValidationReminders.aroundValidation(this))
            NodeRestartReceiver.startSoon(this, delay)
            stopSelf()
            return START_NOT_STICKY
        }
        // Switched on again while its process ends: Android starts the service again in a new one.
        if (stopping) return if (NodeSettings.isSyncEnabled(this)) START_STICKY else START_NOT_STICKY
        // A null intent is Android restarting the service after ending its process. Without a key the
        // node would create a random one that the app cannot back up: it does not start.
        if (!NodeSettings.isSyncEnabled(this) || !NodeSettings.hasKey(this)) {
            stopNode()
            return START_NOT_STICKY
        }
        if (!started) {
            started = true
            acquireLocks()
            watch = NodeWatch(SystemClock.uptimeMillis())
            executor.execute { runNode() }
            handler.post(updateNotification)
        }
        if (intent?.action == ACTION_ROUTER_SEARCH) searchExecutor.execute { RouterSearch.run(this) }
        if (intent?.action == ACTION_REPORT) {
            thread(name = "node-report") {
                runCatching { NodeReports.write(this, "Made from the app.", NodeReports.collectGoroutines(this)) }
                    .onFailure { Log.w(TAG, "Node report: $it") }
            }
        }
        return START_STICKY
    }

    private fun runNode() {
        val dir = NodeSettings.nodeDir(this)
        dir.mkdirs()
        val nearValidation = ValidationReminders.aroundValidation(this)
        NodeSettings.startErrorFile(this).delete()
        getSystemService(NotificationManager::class.java).cancel(FAILED_NOTIFICATION_ID)
        trimLog(nodeLogFile(this))
        // The screens count the wait for a first peer from here.
        NodeSettings.markStarting(this)
        // The screen compares them with the user's choices: a change applies from the next start.
        val options = NodeSettings.options(this)
        NodeSettings.setRunningOptions(this, options)
        val apiKey = NodeSettings.newApiKey()
        val log = nodeLogFile(this)
        val logStart = log.length()
        val starting = AtomicBoolean(true)
        thread(name = "node-rpc-key") {
            // The first RPC opens long before the start ends: the app follows the start through it.
            while (starting.get() && !rpcOpened(readFrom(log, logStart).orEmpty())) Thread.sleep(500)
            if (starting.get()) giveApiKey(apiKey)
        }
        val error = try {
            // A node short of storage ends its process as it writes, without a word, and Android starts it again.
            if (!storageAllowsStart(dir.usableSpace, nearValidation)) STORAGE_FULL
            else startNode(dir, NodeSettings.nodeConfig(apiKey, options))
        } catch (e: Exception) {
            "$e"
        } finally {
            starting.set(false)
        }
        if (error.isNotEmpty()) {
            Log.e(TAG, "Node start failed: $error")
            // Without storage sync stays on: the start is tried again later. Any other failure turns it off.
            val retried = isStorageFull(error)
            val text = startErrorText(error, syncOn = retried)
            if (retried) {
                NodeSettings.startRefused(this, text)
                NodeRestartReceiver.startSoon(this, storageRetryDelayMs(nearValidation))
            } else {
                NodeSettings.startFailed(this, text)
            }
            // The person may not be in the app, after a restart of the phone say.
            runCatching { notifyFailedStart(text, syncOff = !retried, nearValidation) }.onFailure { Log.w(TAG, "Failed start: $it") }
            handler.post { stopNode() }
            return
        }
        giveApiKey(apiKey)
        handler.postDelayed(routerUpkeep, ROUTER_UPKEEP_FIRST_MS)
        handler.postDelayed(socialCheck, SOCIAL_CHECK_FIRST_MS)
        handler.postDelayed(releaseCheck, RELEASE_CHECK_FIRST_MS)
        handler.postDelayed(logTrim, LOG_TRIM_INTERVAL_MS)
    }

    /** Lets the app's calls use [key]: only once the node holds the RPC port, so that nothing else ever gets it. */
    private fun giveApiKey(key: String) {
        openKey = key
        runCatching { NodeSettings.setApiKey(this, key) }.onFailure { Log.w(TAG, "RPC key: $it") }
    }

    /** Starts the node with its key ([NodeKeys]); the error, empty once the node runs. */
    private fun startNode(dir: File, config: String): String {
        val key = try {
            readAgain(KEY_READ_WAITS_MS) { NodeKeys.files(this).read() } ?: return t(R.string.node_no_key)
        } catch (e: Exception) {
            return t(R.string.node_key_not_read, "${e.message ?: e}")
        }
        return try {
            Mobile.start(dir.absolutePath, config, key)
        } finally {
            key.fill(0)
        }
    }

    /** The Social news on the app's icon while the app is not on screen ([SocialBadge]). */
    private val socialCheck: Runnable = object : Runnable {
        override fun run() {
            socialExecutor.execute {
                runCatching { SocialBadge.check(this@NodeService) }.onFailure { Log.w(TAG, "Social check: $it") }
            }
            handler.postDelayed(this, SOCIAL_CHECK_INTERVAL_MS)
        }
    }

    /** New versions, once turned on: GitHub asked once a day ([ReleaseCheck]). */
    private val releaseCheck: Runnable = object : Runnable {
        override fun run() {
            socialExecutor.execute {
                runCatching { ReleaseCheck.runIfDue(this@NodeService, ReleaseCheck.DAILY_MS) }.onFailure { Log.w(TAG, "Release check: $it") }
            }
            handler.postDelayed(this, RELEASE_CHECK_INTERVAL_MS)
        }
    }

    /** Keeps the node's log small while it runs for weeks ([trimOpenLog]). */
    private val logTrim: Runnable = object : Runnable {
        override fun run() {
            socialExecutor.execute { trimOpenLog(nodeLogFile(this@NodeService)) }
            handler.postDelayed(this, LOG_TRIM_INTERVAL_MS)
        }
    }

    /** Keeps the router opening the user made in the app ([RouterPortUpkeep]) while the node runs. */
    private val routerUpkeep: Runnable = object : Runnable {
        override fun run() {
            routerExecutor.execute {
                runCatching { RouterPortUpkeep.run(this@NodeService) }.onFailure { Log.w(TAG, "Router port upkeep: $it") }
            }
            handler.postDelayed(this, ROUTER_UPKEEP_INTERVAL_MS)
        }
    }

    /**
     * Refreshes the notification with the start's step, then the sync progress, from the node's start on; its reads
     * are the watchdog's ([NodeWatch]).
     */
    private val updateNotification: Runnable = object : Runnable {
        override fun run() {
            if (reading.compareAndSet(false, true)) {
                statusExecutor.execute {
                    try {
                        read()
                    } finally {
                        reading.set(false)
                    }
                }
            }
            handler.postDelayed(this, UPDATE_INTERVAL_MS)
        }

        private fun read() {
            Txt.refresh(this@NodeService)
            // Not written before (no room), or lost: without it the app cannot reach a node that runs.
            openKey?.let { if (!stopping && !NodeSettings.hasApiKey(this@NodeService, it)) giveApiKey(it) }
            val rpc = NodeRpc(NodeSettings.RPC_PORT) { openKey ?: throw ConnectException("The node's RPC is not open") }
            val status = runCatching { rpc.status() }.getOrNull()
            val startPhase = if (status == null) readStartPhase(this@NodeService, rpc) else null
            val now = SystemClock.uptimeMillis()
            val answered = status != null || startPhase != null
            watch?.let { if (answered) it.answered(now) else it.failed() }
            if (answered && !restarting) freezeHandled = false
            val silentFor = watch?.takeIf { !freezeHandled && it.frozen(now) }?.silentFor(now)
            if (silentFor != null) {
                freezeHandled = true
                thread(name = "node-freeze") { handleFreeze(silentFor) }
            }
            if (status != null) {
                runCatching { ValidationReminders.update(this@NodeService, status) }.onFailure { Log.w(TAG, "Validation reminder: $it") }
            }
            val text = if (restarting) t(R.string.node_restarting_frozen) else notificationText(status, startPhase, NodeSettings.runningForMs(this@NodeService))
            handler.post {
                // A read that ends after the stop would bring the notification back, for good.
                if (!stopping) {
                    shownText = text
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
                }
            }
        }
    }

    /**
     * The node did not answer for [silentFor] ms: writes a node report, then has the app restart the node
     * ([NodeRestartReceiver]: this process ends with it), unless it restarted it [MAX_RESTARTS] times lately.
     */
    private fun handleFreeze(silentFor: Long) {
        val now = System.currentTimeMillis()
        val allowed = restartAllowed(now, NodeReports.restarts(this))
        val minutes = silentFor / 60_000
        val why = "The node had not answered for $minutes min. " +
            if (allowed) "The app restarted it." else "The app did not restart it: it had restarted it $MAX_RESTARTS times in ${RESTART_WINDOW_MS / 3_600_000} h."
        Log.w(TAG, why)
        runCatching { NodeReports.write(this, why, NodeReports.collectGoroutines(this), now) }.onFailure { Log.w(TAG, "Node report: $it") }
        if (allowed) {
            restarting = true
            runCatching { NodeReports.recordRestart(this, now) }
            sendBroadcast(Intent(this, NodeRestartReceiver::class.java))
        }
    }

    private fun stopNode() {
        handler.removeCallbacks(updateNotification)
        handler.removeCallbacks(routerUpkeep)
        handler.removeCallbacks(socialCheck)
        handler.removeCallbacks(releaseCheck)
        handler.removeCallbacks(logTrim)
        releaseLocks()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
        if (started) {
            // The node cannot be stopped inside its process: end the process. The next start runs in
            // a new one.
            stopping = true
            // A start asked for from now on is one of a new process ([startAgain]).
            NodeSettings.clearApiKey(this)
            handler.postDelayed({
                getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
                Process.killProcess(Process.myPid())
            }, 300)
        }
    }

    /** False when Android refuses: from the background, but for the cases it lists (Android 12+). */
    private fun startInForeground(notification: Notification): Boolean {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        return runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type) }
            .onFailure { Log.w(TAG, "Not in the foreground: $it") }.isSuccess
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "IdenaNode:sync")
            .apply { acquire() }
        // Keeps Wi-Fi awake with the screen off; mobile data does not need a lock.
        wifiLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "IdenaNode:sync")
            .apply { acquire() }
    }

    private fun releaseLocks() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wifiLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        wifiLock = null
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        // The channel of 0.1.74 and earlier counted the node's notification on the app's icon; a channel's badge
        // cannot be changed once made.
        manager.deleteNotificationChannel(OLD_CHANNEL_ID)
        val channel = NotificationChannel(CHANNEL_ID, t(R.string.node_channel_name), NotificationManager.IMPORTANCE_LOW)
        channel.description = t(R.string.node_channel_description)
        // The icon counts the Social news only.
        channel.setShowBadge(false)
        manager.createNotificationChannel(channel)
        SocialBadge.createChannel(this)
        ChatNotifications.createChannel(this)
    }

    private fun openNodePage(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).putExtra(EXTRA_SHOW_NODE, true),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * Says that the node did not start, and why ([text]), until a tap or its next start; near a validation ([urgent])
     * with a sound, as the reminders.
     */
    private fun notifyFailedStart(text: String, syncOff: Boolean, urgent: Boolean) {
        val channel = if (urgent) ValidationReminders.channel(this) else null
        val notification = NotificationCompat.Builder(this, channel ?: CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_idena)
            .setContentTitle(t(if (syncOff) R.string.node_failed_title else R.string.node_refused_title))
            .setPriority(if (urgent) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openNodePage())
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(FAILED_NOTIFICATION_ID, notification)
    }

    private fun notification(text: String): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, NodeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_idena)
            .setContentTitle(t(R.string.node_notification_title))
            .setContentText(text)
            .setContentIntent(openNodePage())
            .addAction(0, t(R.string.node_notification_stop), stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    companion object {
        /** The extra of the notification's tap: [MainActivity] opens the Node page. */
        const val EXTRA_SHOW_NODE = "showNode"
        private const val TAG = "IdenaNode"
        private const val CHANNEL_ID = "node_status"
        private const val OLD_CHANNEL_ID = "node"
        private const val NOTIFICATION_ID = 1
        private const val FAILED_NOTIFICATION_ID = 7

        /** The waits between the reads of the node key at a start. */
        private val KEY_READ_WAITS_MS = listOf(1_000L, 3_000L, 10_000L)

        // Once a started node stops, until its process ends. Of the process, not of one service: Android may make
        // another service in this process meanwhile, whose start would find the port taken and switch sync off.
        @Volatile private var stopping = false

        private const val UPDATE_INTERVAL_MS = 15_000L
        private const val ROUTER_UPKEEP_FIRST_MS = 60_000L
        private const val ROUTER_UPKEEP_INTERVAL_MS = 5 * 60_000L
        private const val SOCIAL_CHECK_FIRST_MS = 3 * 60_000L
        private const val SOCIAL_CHECK_INTERVAL_MS = 10 * 60_000L
        private const val RELEASE_CHECK_FIRST_MS = 5 * 60_000L
        private const val RELEASE_CHECK_INTERVAL_MS = 60 * 60_000L
        private const val LOG_TRIM_INTERVAL_MS = 60 * 60_000L
        const val ACTION_STOP = "io.github.truongfelix.idenanode.STOP"
        const val ACTION_ROUTER_SEARCH = "io.github.truongfelix.idenanode.ROUTER_SEARCH"
        const val ACTION_REPORT = "io.github.truongfelix.idenanode.REPORT"

        /** Asks the running node's process for a node report ([NodeReports]); nothing without a node process. */
        fun makeReport(context: Context) {
            if (!processRuns(context)) return
            context.startService(Intent(context, NodeService::class.java).setAction(ACTION_REPORT))
        }

        /** Asks the running node's process to look for the router of this Wi-Fi ([RouterSearch]). */
        fun searchRouter(context: Context) {
            if (!NodeSettings.isSyncEnabled(context) || !NodeSettings.hasKey(context)) return
            ContextCompat.startForegroundService(context, Intent(context, NodeService::class.java).setAction(ACTION_ROUTER_SEARCH))
        }

        /** Starts the node; does nothing without a key (the screen keeps the switch off then). */
        fun start(context: Context) {
            if (!NodeSettings.hasKey(context)) return
            // Else the last start, days ago perhaps, makes the screens say that the node does not answer.
            if (!NodeSettings.isSyncEnabled(context) || !processRuns(context)) NodeSettings.markStarting(context)
            runCatching { NodeSettings.setSyncEnabled(context, true) }.onFailure {
                NodeSettings.startFailed(context, startErrorText("$it", syncOn = false))
                return
            }
            ContextCompat.startForegroundService(context, Intent(context, NodeService::class.java))
        }

        /**
         * Starts the node where it should run and may not: after a restart of the phone, an update of the app, a stop by
         * Android. Only with sync on, which it never changes; a node that runs is left alone. Whether Android let it start.
         */
        fun startAgain(context: Context): Boolean {
            if (!NodeSettings.isSyncEnabled(context) || !NodeSettings.hasKey(context)) return false
            val runs = processRuns(context)
            // It gave its key: it runs. Asked at each return to the app, a busy one might not answer Android in time.
            if (runs && NodeSettings.hasApiKey(context)) return true
            // Refused before for lack of storage, and said so: not tried again, nor said again, before there is room.
            if (storageRefuses(context) && NodeSettings.startErrorFile(context).exists()) {
                NodeRestartReceiver.startSoon(context, storageRetryDelayMs(ValidationReminders.aroundValidation(context)))
                return false
            }
            if (!runs) NodeSettings.markStarting(context)
            return runCatching { ContextCompat.startForegroundService(context, Intent(context, NodeService::class.java)) }
                .onFailure { Log.w(TAG, "Node start: $it") }.isSuccess
        }

        /** Whether the node does not run and the phone has no room for its start ([storageAllowsStart]). */
        fun storageRefuses(context: Context): Boolean = !hasRoom(context) && !processRuns(context)

        /** Whether the phone has the room a start needs now ([storageAllowsStart]). */
        fun hasRoom(context: Context): Boolean =
            storageAllowsStart(NodeSettings.nodeDir(context).usableSpace, ValidationReminders.aroundValidation(context))

        fun stop(context: Context) {
            NodeSettings.setSyncEnabled(context, false)
            // Of a start refused with sync on: switched off, the node is stopped, not failing.
            NodeSettings.startErrorFile(context).delete()
            context.startService(Intent(context, NodeService::class.java).setAction(ACTION_STOP))
        }

        /**
         * Restarts the node, for a setting it reads at its start or a node that stopped answering: ends the node
         * process with sync left on, waits until the process is gone (ends it if its stop did not), then starts the
         * node in a new one; [done] runs after.
         */
        fun restart(context: Context, done: () -> Unit = {}) {
            val app = context.applicationContext
            NodeSettings.markStarting(app)
            thread(name = "node-restart") {
                try {
                    // A stop sent with no node process would start one just to stop nothing.
                    if (processRuns(app)) app.startService(Intent(app, NodeService::class.java).setAction(ACTION_STOP))
                    val deadline = SystemClock.elapsedRealtime() + RESTART_TIMEOUT_MS
                    while (processRuns(app) && SystemClock.elapsedRealtime() < deadline) Thread.sleep(200)
                    nodeProcessPid(app)?.let {
                        Log.w(TAG, "The node process did not stop: ending it")
                        Process.killProcess(it)
                        Thread.sleep(1_000)
                    }
                    // Refused in the background with the battery optimization on: the watchdog's alarm starts it then
                    // ([NodeRestartReceiver]). Sync switched off meanwhile stays off.
                    startAgain(app)
                } finally {
                    done()
                }
            }
        }

        /** How long a restart may take before it starts the node: the wait for the process to end, and its killing. */
        const val RESTART_TIMEOUT_MS = 15_000L

        /** Whether the node's process runs: without it nothing of the app's listens on the RPC port. */
        fun processRuns(context: Context): Boolean = nodeProcessPid(context) != null

        /**
         * Whether the node's process is surely gone: Android's list names the app's own process and not the node's. A list
         * it does not give is no reason to refuse a call to a node that may run, during a validation say.
         */
        fun processGone(context: Context): Boolean {
            val names = runCatching {
                context.getSystemService(ActivityManager::class.java).runningAppProcesses?.associate { it.pid to it.processName }
            }.getOrNull()
            return surelyGone(names, Process.myPid(), context.packageName + ":node")
        }

        /** [processGone] from the [names] of the processes Android lists, by pid; [me] is this one. */
        internal fun surelyGone(names: Map<Int, String>?, me: Int, node: String): Boolean =
            names != null && me in names && node !in names.values

        /** Whether the node started a short while ago, and may not answer yet. */
        fun isStarting(context: Context): Boolean =
            NodeSettings.isSyncEnabled(context) && processRuns(context) && NodeSettings.runningForMs(context).let { it != null && it < PEER_GRACE_MS }

        private fun nodeProcessPid(context: Context): Int? =
            context.getSystemService(ActivityManager::class.java).runningAppProcesses
                ?.firstOrNull { it.processName == context.packageName + ":node" }?.pid
    }
}
