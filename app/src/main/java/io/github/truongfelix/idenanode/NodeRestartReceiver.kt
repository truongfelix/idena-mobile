package io.github.truongfelix.idenanode

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock

/**
 * Restarts the node for its watchdog (NodeWatch.kt), in the app's main process: the node's process, which found its
 * node stopped, cannot restart itself, as the restart ends it ([NodeService.restart]). In the background, Android 12+
 * lets an app start a foreground service only in some cases; one of them is an exact alarm, so an alarm set before the
 * stop starts the node when the restart itself may not.
 */
class NodeRestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_START) {
            // Nothing when sync was switched off meanwhile; a node that runs goes on.
            NodeService.startAgain(context)
            return
        }
        val pending = goAsync()
        startSoon(context, NodeService.RESTART_TIMEOUT_MS + 10_000)
        NodeService.restart(context) { pending.finish() }
    }

    companion object {
        private const val ACTION_START = "io.github.truongfelix.idenanode.START_AGAIN"

        /** Has an alarm start the node ([NodeService.startAgain]) in [inMs], once: it sets no other one. */
        fun startSoon(context: Context, inMs: Long) {
            val manager = context.getSystemService(AlarmManager::class.java)
            val start = PendingIntent.getBroadcast(
                context, 6, Intent(context, NodeRestartReceiver::class.java).setAction(ACTION_START),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val at = SystemClock.elapsedRealtime() + inMs
            // Without the permission (Android 12, taken back by the user) the start may be refused.
            val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()
            if (exact) manager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, start)
            else manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, start)
        }
    }
}
