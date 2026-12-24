package io.github.truongfelix.idenanode

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import java.security.MessageDigest

/*
 * Conversations in bubbles, as Messenger's: a round picture that floats over the other apps, a tap opens the conversation
 * there ([BubbleActivity]). They are Android's own, from version 11 on: a bubble is a conversation's notification shown
 * another way, which the person allows in the phone's settings, and it asks no permission to draw over the other apps.
 * Android asks two things for it: a shortcut for the conversation, and a screen that fits in the bubble.
 */
object ChatBubbles {
    private const val SHORTCUT = "chat-"

    /** The side of an adaptive icon in pixels, and of the picture inside it that no phone's shape cuts. */
    private const val ICON = 324
    private const val FACE = 200

    /** The height asked for the open conversation, in dp; the phone gives what it has. */
    private const val HEIGHT = 640

    /** Whether this Android has bubbles. Some makers leave them out: Android then shows a notification instead. */
    fun supported(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !context.getSystemService(ActivityManager::class.java).isLowRamDevice

    /** The name of the shortcut of the conversation of [key], which names the people in it: only its hash is given. */
    fun shortcutId(key: String): String =
        SHORTCUT + MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).take(16).joinToString("") { "%02x".format(it) }

    /** Opens [conversation] in a bubble; when the phone does not let the app show one, opens the setting that does. */
    fun open(context: Context, model: SocialModel, conversation: Conversation) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (!allowed(context, conversation.key)) {
            Toast.makeText(context, t(R.string.chat_bubble_allow), Toast.LENGTH_LONG).show()
            val app = Intent(Settings.ACTION_APP_NOTIFICATION_BUBBLE_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            try {
                context.startActivity(app)
            } catch (_: ActivityNotFoundException) {
                runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }
            }
            return
        }
        val messages = conversation.messages.filter { !it.isLike }.ifEmpty { conversation.messages }
        runCatching { ChatNotifications.openBubble(context, chatNotice(model.chats.store, conversation, messages, model.myAddress.orEmpty(), model.names)) }
            .onFailure { android.util.Log.w("ChatBubbles", "open: $it") }
    }

    /** Whether Android would show the conversation of [key] as a bubble: for every conversation of the app, or for this one. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun allowed(context: Context, key: String): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return false
        ChatNotifications.createChannel(context)
        val here = manager.getNotificationChannel(ChatNotifications.CHANNEL_ID, shortcutId(key))?.canBubble() == true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            @Suppress("DEPRECATION")
            return manager.areBubblesAllowed() || here
        }
        return manager.areBubblesEnabled() && when (manager.bubblePreference) {
            NotificationManager.BUBBLE_PREFERENCE_ALL -> true
            NotificationManager.BUBBLE_PREFERENCE_SELECTED -> here
            else -> false
        }
    }

    /** What makes [notice]'s notification a bubble: its shortcut, published now, and how it opens. Null where there are none. */
    fun of(context: Context, notice: ChatNotice, opens: Boolean): Pair<String, NotificationCompat.BubbleMetadata>? {
        if (!supported(context)) return null
        return runCatching {
            val id = shortcutId(notice.key)
            val icon = IconCompat.createWithAdaptiveBitmap(picture(context, notice.face))
            val person = Person.Builder().setName(notice.title).setKey(id).setIcon(icon).build()
            val open = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(ChatNotifications.EXTRA_OPEN_CHAT, notice.key)
            ShortcutManagerCompat.pushDynamicShortcut(
                context,
                ShortcutInfoCompat.Builder(context, id).setLongLived(true).setShortLabel(notice.title).setIcon(icon).setPerson(person).setIntent(open).build(),
            )
            id to NotificationCompat.BubbleMetadata.Builder(screen(context, notice.key, id), icon)
                .setDesiredHeight(HEIGHT)
                .setAutoExpandBubble(opens)
                .setSuppressNotification(opens)
                .build()
        }.onFailure { android.util.Log.w("ChatBubbles", "bubble: $it") }.getOrNull()
    }

    /** The conversation's screen for a bubble. Android fills it in: it must let it. */
    private fun screen(context: Context, key: String, id: String): PendingIntent {
        val open = Intent(context, BubbleActivity::class.java).setAction(Intent.ACTION_VIEW)
            // Each conversation has its own.
            .setData(Uri.fromParts("chat", id, null)).putExtra(ChatNotifications.EXTRA_OPEN_CHAT, key)
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getActivity(context, key.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
    }

    /** [shown], the notification of a conversation in a bubble, taken out of the notifications; null when it is in none. */
    fun quiet(context: Context, shown: Notification): Notification? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || shown.flags and Notification.FLAG_BUBBLE == 0) return null
        val bubble = shown.bubbleMetadata ?: return null
        val data = Notification.BubbleMetadata.Builder(bubble.intent ?: return null, bubble.icon ?: return null)
            .setDesiredHeight(HEIGHT).setSuppressNotification(true).setAutoExpandBubble(false).build()
        return Notification.Builder.recoverBuilder(context, shown).setBubbleMetadata(data).setOnlyAlertOnce(true).build()
    }

    /** Takes away the shortcut of the conversation of [key], hidden. */
    fun forget(context: Context, key: String) {
        runCatching { ShortcutManagerCompat.removeLongLivedShortcuts(context, listOf(shortcutId(key))) }
    }

    /** Takes away every conversation's shortcut: they are of the account left. */
    fun forgetAll(context: Context) {
        runCatching {
            val all = ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or ShortcutManagerCompat.FLAG_MATCH_CACHED or ShortcutManagerCompat.FLAG_MATCH_PINNED)
            val ids = all.map { it.id }.filter { it.startsWith(SHORTCUT) }
            if (ids.isNotEmpty()) ShortcutManagerCompat.removeLongLivedShortcuts(context, ids)
        }
    }

    /** The robot of [face], or the group's picture, as an icon that every phone's shape can cut. */
    private fun picture(context: Context, face: String?): Bitmap {
        val out = Bitmap.createBitmap(ICON, ICON, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(BACKGROUND)
        val from = (ICON - FACE) / 2
        val place = Rect(from, from, from + FACE, from + FACE)
        val robot = face?.let { RobotAvatars.draw(context, it) }?.asAndroidBitmap()
        if (robot != null) canvas.drawBitmap(robot, null, place, null)
        else ContextCompat.getDrawable(context, R.drawable.ic_group)?.apply { bounds = place }?.draw(canvas)
        return out
    }

    private val BACKGROUND = 0xFFE3E8F4.toInt()
}
