package io.github.truongfelix.idenanode

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.io.File

/* The phone's lock asked by Android's own prompt, and its setting near the Key card. The rules: PhoneLock.kt. */

/** The setting "Ask for the phone's lock": on until switched off, a small file as the other settings. */
object PhoneLockSetting {
    private fun offFile(context: Context) = File(context.filesDir, "phone_lock_off")

    fun isOn(context: Context): Boolean = !offFile(context).exists()

    /** Writes the setting; a file that cannot be written (a full phone) leaves it as it was, [isOn] tells. */
    fun set(context: Context, on: Boolean) {
        runCatching { if (on) offFile(context).delete() else offFile(context).createNewFile() }
    }
}

/** Whether the phone has a screen lock (PIN, pattern or password). One that does not say is asked: it fails closed. */
private fun lockSet(context: Context): Boolean =
    runCatching { context.getSystemService(KeyguardManager::class.java).isDeviceSecure }.getOrDefault(true)

/**
 * The screen's [LockGate], to keep where the action's dialog is made: the dialog stays, its input with it, until the lock
 * is opened, and leaving the screen (or Android making the activity again) leaves the action undone.
 */
@Composable
fun rememberPhoneLock(): LockGate {
    val context = LocalContext.current
    // The lock screen's own page (Android 10 without biometrics) answers through the activity.
    val keyguardAnswer = remember { arrayOfNulls<(LockResult) -> Unit>(1) }
    val keyguard = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val answer = keyguardAnswer[0]
        keyguardAnswer[0] = null
        answer?.invoke(
            if (result.resultCode == Activity.RESULT_OK) LockResult.Passed
            else LockResult.Error(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, null),
        )
    }
    val gate = remember(context) {
        LockGate(
            asks = { asksLock(it, PhoneLockSetting.isOn(context), lockSet(context)) },
            prompt = { action, answer ->
                if (lockWay(Build.VERSION.SDK_INT, hasBiometrics(context)) == LockWay.Keyguard) {
                    keyguard.launch(keyguardIntent(context, action))
                    keyguardAnswer[0] = answer
                    val cancel = { keyguardAnswer[0] = null }
                    cancel
                } else {
                    showPrompt(context, action, answer)
                }
            },
            say = { Toast.makeText(context.applicationContext, it, Toast.LENGTH_LONG).show() },
            now = SystemClock::elapsedRealtime,
        )
    }
    DisposableEffect(gate) { onDispose { gate.close() } }
    return gate
}

/** Whether a finger or a face is enrolled; asked on Android 10 only ([lockWay]). */
@Suppress("DEPRECATION")
private fun hasBiometrics(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ||
        context.getSystemService(BiometricManager::class.java)?.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS

@Suppress("DEPRECATION")
private fun keyguardIntent(context: Context, action: LockedAction): Intent =
    context.getSystemService(KeyguardManager::class.java).createConfirmDeviceCredentialIntent(t(R.string.wallet_lock_title), action.text)
        ?: error(t(R.string.wallet_lock_none))

/** Shows Android's prompt for [action]; returns what closes it. */
@Suppress("DEPRECATION")
private fun showPrompt(context: Context, action: LockedAction, answer: (LockResult) -> Unit): () -> Unit {
    val builder = BiometricPrompt.Builder(context).setTitle(t(R.string.wallet_lock_title)).setSubtitle(action.text)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
    } else {
        builder.setDeviceCredentialAllowed(true)
    }
    val signal = CancellationSignal()
    builder.build().authenticate(
        signal,
        context.mainExecutor,
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = answer(LockResult.Passed)

            override fun onAuthenticationFailed() = answer(LockResult.NotRecognised)

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) =
                answer(LockResult.Error(errorCode, errString?.toString()))
        },
    )
    return signal::cancel
}

/** "Ask for the phone's lock", under the Key card: switching it off asks for the lock itself. */
@Composable
fun PhoneLockRow() {
    val context = LocalContext.current
    val lock = rememberPhoneLock()
    var on by remember { mutableStateOf(PhoneLockSetting.isOn(context)) }
    var set by remember { mutableStateOf(lockSet(context)) }
    // Read again on the way back from the phone's settings.
    LifecycleResumeEffect(Unit) {
        set = lockSet(context)
        onPauseOrDispose {}
    }
    PhoneLockLine(on, set) { wanted ->
        lock.ask(LockedAction.TurnOff.takeIf { !wanted }) {
            PhoneLockSetting.set(context, wanted)
            on = PhoneLockSetting.isOn(context)
        }
    }
}

/** The setting's line: [on], or off and saying why while the phone has no lock ([lockSet] false). */
@Composable
internal fun PhoneLockLine(on: Boolean, lockSet: Boolean, onChange: (Boolean) -> Unit) {
    val checked = on && lockSet
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(checked, enabled = lockSet, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(t(R.string.wallet_lock_setting), style = MaterialTheme.typography.bodyMedium)
            Text(
                t(if (lockSet) R.string.wallet_lock_setting_text else R.string.wallet_lock_none),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = null, enabled = lockSet)
    }
}
