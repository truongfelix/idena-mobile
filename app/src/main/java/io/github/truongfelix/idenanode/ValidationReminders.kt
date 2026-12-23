package io.github.truongfelix.idenanode

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/*
 * The reminders of the validation: a day, an hour and ten minutes before it, saying what is not ready (the node off or
 * syncing, flips missing). The node's service keeps what it last read ([ReminderPlan]); an alarm of Android then rings
 * whether the node runs or not, wakes the phone and asks the node again. A restart of the phone, which forgets alarms,
 * sets them again. On unless switched off on the Identity page; only for an identity that can take part.
 */

/** When a reminder shows, [before] the validation; in their order in time. */
enum class ReminderStep(val before: Duration) {
    Day(Duration.ofHours(24)),
    Hour(Duration.ofHours(1)),
    Soon(Duration.ofMinutes(10)),
}

/** What the reminders need of the node's last answer: when the validation starts, and the identity's flips. */
data class ReminderPlan(val start: Instant, val identityState: String, val requiredFlips: Int, val madeFlips: Int) {
    val missingFlips: Int
        get() = maxOf(0, requiredFlips - madeFlips)

    /** Whether the identity can take part; an invitation not accepted, or no identity, has no validation to miss. */
    val takesPart: Boolean
        get() = identityState in setOf("Candidate", "Newbie", "Verified", "Human", "Suspended", "Zombie")

    fun toJson(): JSONObject = JSONObject().put("start", start.epochSecond).put("state", identityState).put("required", requiredFlips).put("made", madeFlips)

    companion object {
        fun fromJson(json: JSONObject) =
            ReminderPlan(Instant.ofEpochSecond(json.getLong("start")), json.getString("state"), json.getInt("required"), json.getInt("made"))

        /** From the node's [status]; null while it says nothing sure: an old state (fast sync), or the validation runs. */
        fun of(status: NodeStatus): ReminderPlan? {
            if (status.accountPending || status.period != "None") return null
            val start = parseValidationTime(status.nextValidation) ?: return null
            return ReminderPlan(start, status.identityState, status.requiredFlips, status.madeFlips)
        }
    }
}

/** The last reminder shown: its [step], for the validation at [start]. */
data class ReminderTold(val start: Instant, val step: ReminderStep)

/**
 * The reminder to show at [now]: the latest one whose time has come, unless it was shown ([told]) or the validation
 * began. One missed (the phone was off) shows late, but never after a later one.
 */
fun dueReminder(now: Instant, plan: ReminderPlan, told: ReminderTold?): ReminderStep? {
    if (!plan.takesPart || !now.isBefore(plan.start)) return null
    val step = ReminderStep.entries.lastOrNull { !now.isBefore(plan.start - it.before) } ?: return null
    return step.takeUnless { told != null && told.start == plan.start && told.step >= step }
}

/** When the next alarm rings: [now] for a reminder already due, else the next one's time; null when none is left. */
fun nextReminderAt(now: Instant, plan: ReminderPlan, told: ReminderTold?): Instant? {
    if (!plan.takesPart) return null
    if (dueReminder(now, plan, told) != null) return now
    return ReminderStep.entries.map { plan.start - it.before }.firstOrNull { it.isAfter(now) }
}

/** The later of two notes of a reminder shown: the file's, and this process's, which a full storage does not lose. */
fun laterTold(a: ReminderTold?, b: ReminderTold?): ReminderTold? =
    listOfNotNull(a, b).maxWithOrNull(compareBy({ it.start }, { it.step }))

/**
 * When the alarm rings after a reminder was dealt with at [now]: the time wanted ([at]), but not at once for one still
 * due then, which failed: it must not ring for ever.
 */
fun alarmAfterRun(now: Instant, at: Instant): Instant = if (at.isAfter(now)) at else now + Duration.ofMinutes(5)

/**
 * How long after a validation the next one's date may stay unknown before it is said: the node reads it once it runs
 * again in the new epoch, and a node switched off since never does.
 */
val NEXT_UNKNOWN_AFTER: Duration = Duration.ofDays(3)

/**
 * Whether to say at [now] that the next date is unknown: once per validation ([toldStart], the last one said), and only
 * when the node will not read it by itself: Sync is off, or a full storage keeps the node off ([keptOffByStorage]).
 */
fun nextUnknownDue(now: Instant, plan: ReminderPlan, toldStart: Instant?, syncOn: Boolean, storageFull: Boolean = false): Boolean =
    plan.takesPart && (!syncOn || storageFull) && toldStart != plan.start && !now.isBefore(plan.start + NEXT_UNKNOWN_AFTER)

/** When to look at [nextUnknownDue]: its time, then once a day (Sync may be on now, and off later); null once said. */
fun nextUnknownAt(now: Instant, plan: ReminderPlan, toldStart: Instant?): Instant? = when {
    !plan.takesPart || toldStart == plan.start -> null
    now.isBefore(plan.start + NEXT_UNKNOWN_AFTER) -> plan.start + NEXT_UNKNOWN_AFTER
    else -> now + Duration.ofDays(1)
}

/**
 * Whether [now] is around the validation at [start], from three hours before it to two after: a node that may not run
 * for long, or that stopped, is then tried all the same, and at once.
 */
fun aroundValidation(now: Instant, start: Instant): Boolean =
    !now.isBefore(start - Duration.ofHours(3)) && now.isBefore(start + Duration.ofHours(2))

/**
 * Whether a full storage keeps the node off with sync on ([syncOn]), without the [room] a start needs: it does not run
 * ([runs]), or its process was [started] just now, only to refuse the start.
 */
fun keptOffByStorage(syncOn: Boolean, room: Boolean, runs: Boolean, started: Boolean): Boolean = syncOn && !room && (started || !runs)

/** How the node is when a reminder shows. */
enum class ReminderNode { Off, StorageFull, Starting, Syncing, Ready }

/** The reminder's text: when the validation starts ([at]), then what is not ready, else what to do. */
fun reminderText(step: ReminderStep, plan: ReminderPlan, node: ReminderNode, at: String): String = listOfNotNull(
    t(R.string.reminder_starts, at),
    plan.missingFlips.takeIf { it > 0 }?.let { tp(R.plurals.reminder_flips, it, it) },
    when (node) {
        ReminderNode.Off -> t(R.string.reminder_node_off)
        ReminderNode.StorageFull -> t(R.string.node_storage_full)
        ReminderNode.Starting -> t(R.string.reminder_node_starting)
        ReminderNode.Syncing -> t(R.string.reminder_node_syncing)
        ReminderNode.Ready -> if (step == ReminderStep.Soon) t(R.string.reminder_open_now) else t(R.string.reminder_keep_sync)
    },
).joinToString(" ")

/** The reminders' alarm, files and notification (see the top of this file). */
object ValidationReminders {
    private const val TAG = "ValidationReminders"
    private const val CHANNEL_ID = "validation"
    private const val NOTIFICATION_ID = 5
    const val ACTION_REMIND = "io.github.truongfelix.idenanode.REMIND_VALIDATION"

    /** The extra of the notification's tap: [MainActivity] opens the Identity page, with the validation and the flips. */
    const val EXTRA_SHOW_IDENTITY = "showIdentity"

    /** How long the node may take to answer: Android gives an alarm's receiver about ten seconds. */
    private const val NODE_ANSWER_MS = 6_000L

    private fun dir(context: Context) = File(context.filesDir, "reminders").also { it.mkdirs() }
    private fun planFile(context: Context) = File(dir(context), "plan.json")
    private fun toldFile(context: Context) = File(dir(context), "told")
    private fun nextToldFile(context: Context) = File(dir(context), "next_told")
    private fun offFile(context: Context) = File(dir(context), "off")

    fun isOn(context: Context): Boolean = !offFile(context).exists()

    /** Whether Android lets the reminders show: the app's notifications, and their channel once it is made. */
    fun allowed(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        return manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Switches the reminders on or off, at once. */
    fun setOn(context: Context, on: Boolean) {
        if (on) offFile(context).delete() else offFile(context).createNewFile()
        if (!on) context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        arm(context)
    }

    /** [write], or nothing on a full storage: a reminder shows all the same. */
    private fun tryWrite(file: File, text: String) {
        runCatching { write(file, text) }.onFailure { Log.w(TAG, "${file.name}: $it") }
    }

    // What this process showed: known even when the phone has no room for the files.
    @Volatile private var toldNow: ReminderTold? = null
    @Volatile private var nextToldNow: Instant? = null

    private fun write(file: File, text: String) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(file)
    }

    private fun plan(context: Context): ReminderPlan? = runCatching { ReminderPlan.fromJson(JSONObject(planFile(context).readText())) }.getOrNull()

    /** [aroundValidation] now, for the validation the node last told; false while none is known. */
    fun aroundValidation(context: Context): Boolean =
        plan(context)?.let { it.takesPart && aroundValidation(Instant.now(), it.start) } == true

    private fun told(context: Context): ReminderTold? = laterTold(
        toldNow,
        runCatching {
            val (start, step) = toldFile(context).readText().trim().split(' ')
            ReminderTold(Instant.ofEpochSecond(start.toLong()), ReminderStep.valueOf(step))
        }.getOrNull(),
    )

    /** The validation after which the unknown next date was last said ([nextUnknownDue]). */
    private fun nextTold(context: Context): Instant? =
        listOfNotNull(nextToldNow, runCatching { Instant.ofEpochSecond(nextToldFile(context).readText().trim().toLong()) }.getOrNull()).maxOrNull()

    // The plan the service last kept, in its process: written, and the alarm set, only when it changes.
    private var kept: ReminderPlan? = null

    /** The node's service read [status]: keeps what the reminders need, and sets the alarm when it changed. */
    @Synchronized
    fun update(context: Context, status: NodeStatus) {
        val plan = ReminderPlan.of(status) ?: return
        if (plan == kept) return
        write(planFile(context), plan.toJson().toString())
        kept = plan
        arm(context)
    }

    private fun alarm(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 5, Intent(context, ValidationReminderReceiver::class.java).setAction(ACTION_REMIND),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Sets the alarm of the next reminder, in place of the one set before; none when switched off. */
    fun arm(context: Context) = arm(context, plan(context)) { _, at -> at }

    private fun arm(context: Context, plan: ReminderPlan?, moment: (now: Instant, at: Instant) -> Instant) {
        val manager = context.getSystemService(AlarmManager::class.java)
        val now = Instant.now()
        val at = if (isOn(context)) plan?.let {
            nextReminderAt(now, it, told(context)) ?: nextUnknownAt(now, it, nextTold(context))
        }?.let { moment(now, it) } else null
        if (at == null) {
            manager.cancel(alarm(context))
            return
        }
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
        // Without the permission Android may ring some minutes late, never early.
        if (exact) manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), alarm(context))
        else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), alarm(context))
    }

    /**
     * The alarm rang, or the phone restarted: shows the reminder due, if any, and sets the next alarm. [nodeStarted]: the
     * node was started just now, and has not answered yet. Off the main thread.
     */
    @Synchronized
    fun run(context: Context, nodeStarted: Boolean = false) {
        val saved = plan(context)
        var plan = saved
        try {
            if (saved == null) return
            val syncOn = NodeSettings.isSyncEnabled(context)
            val storageFull = keptOffByStorage(syncOn, NodeService.hasRoom(context), NodeService.processRuns(context), nodeStarted)
            if (isOn(context) && nextUnknownDue(Instant.now(), saved, nextTold(context), syncOn, storageFull)) {
                Txt.refresh(context)
                // Noted first: never said twice.
                nextToldNow = saved.start
                tryWrite(nextToldFile(context), saved.start.epochSecond.toString())
                postNextUnknown(context, storageFull)
                return
            }
            if (!isOn(context) || dueReminder(Instant.now(), saved, told(context)) == null) return
            Txt.refresh(context)
            val status = readNode(context)
            // The node's own word when it gives one: the flips made since, or another time.
            plan = status?.let(ReminderPlan::of) ?: saved
            if (plan != saved) tryWrite(planFile(context), plan.toJson().toString())
            val step = dueReminder(Instant.now(), plan, told(context)) ?: return
            val node = when {
                status == null -> when {
                    storageFull -> ReminderNode.StorageFull
                    // Just started, by this reminder or with the phone, say: it answers in a while.
                    nodeStarted || NodeService.isStarting(context) -> ReminderNode.Starting
                    else -> ReminderNode.Off
                }
                status.syncing -> ReminderNode.Syncing
                else -> ReminderNode.Ready
            }
            // Noted first: a notification that fails must not ring again at once, for ever.
            toldNow = ReminderTold(plan.start, step)
            tryWrite(toldFile(context), "${plan.start.epochSecond} ${step.name}")
            post(context, step, plan, node)
        } finally {
            arm(context, plan, ::alarmAfterRun)
        }
    }

    private fun readNode(context: Context): NodeStatus? {
        val executor = Executors.newSingleThreadExecutor()
        return try {
            executor.submit<NodeStatus> { NodeRpc(NodeSettings.RPC_PORT, NodeSettings.apiKey(context)).status() }.get(NODE_ANSWER_MS, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            Log.i(TAG, "no answer from the node: $e")
            null
        } finally {
            executor.shutdownNow()
        }
    }

    private fun makeChannel(manager: NotificationManager) {
        val channel = NotificationChannel(CHANNEL_ID, t(R.string.reminder_channel), NotificationManager.IMPORTANCE_HIGH)
        channel.description = t(R.string.reminder_channel_description)
        channel.setShowBadge(false)
        manager.createNotificationChannel(channel)
    }

    /** The reminders' channel, made; null when the person silenced it. */
    fun channel(context: Context): String? {
        makeChannel(context.getSystemService(NotificationManager::class.java))
        return CHANNEL_ID.takeIf { allowed(context) }
    }

    private fun openIdentity(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 5, Intent(context, MainActivity::class.java).putExtra(EXTRA_SHOW_IDENTITY, true),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Sync is off since the last validation, or the storage is full ([storageFull]): only the node can tell when the next one is. */
    private fun postNextUnknown(context: Context, storageFull: Boolean) {
        val manager = context.getSystemService(NotificationManager::class.java)
        makeChannel(manager)
        val text = t(if (storageFull) R.string.node_storage_full else R.string.reminder_next_unknown_text)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_idena)
            .setContentTitle(t(R.string.reminder_next_unknown_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(openIdentity(context))
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    private fun post(context: Context, step: ReminderStep, plan: ReminderPlan, node: ReminderNode) {
        val manager = context.getSystemService(NotificationManager::class.java)
        makeChannel(manager)
        val at = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(plan.start)
        val text = reminderText(step, plan, node, at)
        val now = Instant.now()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_idena)
            .setContentTitle(t(R.string.reminder_title, timeUntil(now.minusSeconds(LATE_SECONDS), plan.start)))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openIdentity(context))
            .setAutoCancel(true)
            // Gone once the validation began: the app then shows it.
            .setTimeoutAfter(Duration.between(now, plan.start).toMillis())
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    /** An alarm rings a moment late: "in 24 h", not "in 23 h". */
    private const val LATE_SECONDS = 30L
}

/**
 * The alarm of the reminders, and what makes Android forget it: a restart of the phone, an update of the app. These two
 * end the node too: it starts again, and at a reminder too when it does not run, in time for the validation.
 */
class ValidationReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(ValidationReminders.ACTION_REMIND, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val pending = goAsync()
        Thread({
            try {
                // The phone restarted, an update ended the node, or an exact alarm: Android lets these start it in the background.
                val app = context.applicationContext
                val ran = NodeService.processRuns(app)
                val started = NodeService.startAgain(app) && !ran
                ValidationReminders.run(app, nodeStarted = started)
            } catch (e: Exception) {
                Log.w("ValidationReminders", "reminder: $e")
            } finally {
                pending.finish()
            }
        }, "validation-reminder").start()
    }
}
