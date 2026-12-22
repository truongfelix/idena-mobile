package io.github.truongfelix.idenanode

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import java.util.WeakHashMap

/**
 * Who keeps a mark on each of some things: [mark] is called with true for the first holder of one and with false once the
 * last lets it go, so that two holders never clear each other's.
 */
class Holders<T>(private val mark: (T, Boolean) -> Unit) {
    private val counts = WeakHashMap<T, Int>()

    fun hold(thing: T) {
        val count = counts[thing] ?: 0
        counts[thing] = count + 1
        if (count == 0) mark(thing, true)
    }

    fun release(thing: T) {
        val count = counts[thing] ?: return
        if (count > 1) {
            counts[thing] = count - 1
        } else {
            counts.remove(thing)
            mark(thing, false)
        }
    }
}

/** The windows that show a secret now: no screenshot, screen recording or preview among the recent apps. */
private val secretWindows = Holders<Window> { window, secret ->
    if (secret) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
}

/**
 * While this is composed, the screen cannot be captured: beside a private key, an invitation code or a backup's password.
 * A Compose dialog has a window of its own, which takes the activity's flag each time it is composed again: both windows
 * are marked.
 */
@Composable
fun SecretScreen() {
    val view = LocalView.current
    DisposableEffect(view) {
        val windows = listOfNotNull(dialogWindow(view), activityOf(view.context)?.window).distinct()
        windows.forEach(secretWindows::hold)
        onDispose { windows.forEach(secretWindows::release) }
    }
}

/** The window of the Compose dialog [view] is in, or null. */
private fun dialogWindow(view: View): Window? =
    generateSequence(view.parent) { it.parent }.filterIsInstance<DialogWindowProvider>().firstOrNull()?.window

private fun activityOf(context: Context): Activity? =
    generateSequence(context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()
