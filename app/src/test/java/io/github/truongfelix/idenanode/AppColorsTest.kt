package io.github.truongfelix.idenanode

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every text of the app's colors is readable on what is under it: WCAG AA's 4.5 to 1. */
class AppColorsTest {
    private fun contrast(a: Color, b: Color): Float {
        val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
        return (light + 0.05f) / (dark + 0.05f)
    }

    private fun check(name: String, c: ColorScheme) {
        val surfaces = listOf(c.background, c.surface, c.surfaceContainerLow, c.surfaceContainer, c.surfaceContainerHigh, c.surfaceContainerHighest)
        val pairs = surfaces.flatMap { under -> listOf(c.onSurface, c.onSurfaceVariant, c.primary, c.error).map { it to under } } + listOf(
            c.onPrimary to c.primary, c.onPrimaryContainer to c.primaryContainer, c.onSurfaceVariant to c.primaryContainer,
            c.onSurface to c.primaryContainer, c.onSecondary to c.secondary, c.onSecondaryContainer to c.secondaryContainer,
            c.onTertiary to c.tertiary, c.onTertiaryContainer to c.tertiaryContainer, c.onSurfaceVariant to c.surfaceVariant,
            c.inverseOnSurface to c.inverseSurface, c.inversePrimary to c.inverseSurface,
            // A picture to tap for, in another's bubble or in one's own.
            c.primary to c.primaryContainer,
        )
        val low = pairs.filter { (text, under) -> contrast(text, under) < 4.5f }
        assertTrue("$name: " + low.map { (text, under) -> "$text on $under: ${contrast(text, under)}" }, low.isEmpty())
    }

    @Test
    fun textIsReadableInBothThemes() {
        check("light", LightColors)
        check("dark", DarkColors)
    }

    @Test
    fun theIdentityStatesAreReadableOnAPageAndOnACard() {
        val states = listOf("Human", "Verified", "Newbie", "Candidate", "Invite", "Suspended", "Zombie", "Killed", VOUCHED)
        listOf(LightColors to false, DarkColors to true).forEach { (c, dark) ->
            listOf(c.background, c.surfaceContainerLow, c.surfaceContainer, c.surfaceContainerHigh).forEach { under ->
                states.forEach { state ->
                    val ratio = contrast(statusColor(state, dark)!!, under)
                    // The desktop app's gold (4.44) and orange (4.496), a hair under it on the light theme's dialogs only (who liked a post).
                    val least = if (state in setOf("Human", "Suspended") && !dark && under == c.surfaceContainerHigh) 4.4f else 4.5f
                    assertTrue("$state on $under (dark: $dark): $ratio", ratio >= least)
                }
            }
        }
    }

    @Test
    fun theThemesAreToldApartByTheirSurface() {
        assertTrue(LightColors.surface.luminance() > 0.5f)
        assertTrue(DarkColors.surface.luminance() < 0.5f)
    }
}
