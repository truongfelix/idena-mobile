package io.github.truongfelix.idenanode

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** The color of each identity state on the theme's background ([statusColor]). */
@Composable
fun statusPalette(): (String) -> Color {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val grey = MaterialTheme.colorScheme.onSurfaceVariant
    return { state -> statusColor(state, dark) ?: grey }
}

/**
 * The color of an identity [state], readable on a page and on a card (lighter in the [dark] theme): Human gold,
 * Verified blue, Newbie green, Candidate teal, Invite purple, Suspended orange, Zombie red, Killed brown, Vouched (a
 * vouched member, B-316) pink; null for the others (Not validated), which stay grey.
 */
fun statusColor(state: String, dark: Boolean): Color? {
    fun pick(light: Long, night: Long) = Color(if (dark) night else light)
    return when (state) {
        "Human" -> pick(0xFF8A6100, 0xFFFFD54F)
        "Verified" -> pick(0xFF1565C0, 0xFF82B1FF)
        "Newbie" -> pick(0xFF256B29, 0xFF81C784)
        "Candidate" -> pick(0xFF006C76, 0xFF4DD0E1)
        "Invite" -> pick(0xFF7B1FA2, 0xFFCE93D8)
        "Suspended" -> pick(0xFFB33F00, 0xFFFFB74D)
        "Zombie" -> pick(0xFFC62828, 0xFFEF9A9A)
        "Killed" -> pick(0xFF5D4037, 0xFFBCAAA4)
        VOUCHED -> pick(0xFFAD1457, 0xFFF48FB1)
        else -> null
    }
}
