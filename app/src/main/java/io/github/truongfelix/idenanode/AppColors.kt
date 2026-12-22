package io.github.truongfelix.idenanode

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/*
 * The app's colors: Idena's blue (#578FFF, as the desktop app) on its greys, in place of Android's default purple.
 * The blue itself is too pale for text on white, so the light theme writes in a darker shade of it and the dark theme in
 * a lighter one; AppColorsTest checks that every text stays readable on what is under it.
 */

internal val LightColors = lightColorScheme(
    primary = Color(0xFF285CCB),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE7FF),
    onPrimaryContainer = Color(0xFF0B2A66),
    inversePrimary = Color(0xFF9DBEFF),
    secondary = Color(0xFF4F5D78),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE0E8F8),
    onSecondaryContainer = Color(0xFF17233B),
    tertiary = Color(0xFF00687A),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD0F0F7),
    onTertiaryContainer = Color(0xFF00363F),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF1A1C20),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1A1C20),
    surfaceVariant = Color(0xFFE8EAED),
    onSurfaceVariant = Color(0xFF53565C),
    surfaceTint = Color(0xFF285CCB),
    inverseSurface = Color(0xFF2E3034),
    inverseOnSurface = Color(0xFFF0F1F4),
    outline = Color(0xFF7A7E87),
    outlineVariant = Color(0xFFD2D4D9),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFDCDEE2),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF5F6F7),
    surfaceContainer = Color(0xFFF1F2F5),
    surfaceContainerHigh = Color(0xFFECEEF1),
    surfaceContainerHighest = Color(0xFFE6E8EC),
)

internal val DarkColors = darkColorScheme(
    primary = Color(0xFF9DBEFF),
    onPrimary = Color(0xFF0B2A66),
    primaryContainer = Color(0xFF2A4884),
    onPrimaryContainer = Color(0xFFDCE7FF),
    inversePrimary = Color(0xFF285CCB),
    secondary = Color(0xFFBAC6DE),
    onSecondary = Color(0xFF24304A),
    secondaryContainer = Color(0xFF38445C),
    onSecondaryContainer = Color(0xFFDCE4F6),
    tertiary = Color(0xFF7FD2E4),
    onTertiary = Color(0xFF00363F),
    tertiaryContainer = Color(0xFF0F4E5B),
    onTertiaryContainer = Color(0xFFD0F0F7),
    background = Color(0xFF202124),
    onBackground = Color(0xFFE1E3E7),
    surface = Color(0xFF202124),
    onSurface = Color(0xFFE1E3E7),
    surfaceVariant = Color(0xFF3A3D42),
    onSurfaceVariant = Color(0xFFBDC1C9),
    surfaceTint = Color(0xFF9DBEFF),
    inverseSurface = Color(0xFFE1E3E7),
    inverseOnSurface = Color(0xFF2C2E32),
    outline = Color(0xFF8F949E),
    outlineVariant = Color(0xFF484B51),
    surfaceBright = Color(0xFF45484E),
    surfaceDim = Color(0xFF18191C),
    surfaceContainerLowest = Color(0xFF18191C),
    surfaceContainerLow = Color(0xFF26282B),
    surfaceContainer = Color(0xFF2A2C30),
    surfaceContainerHigh = Color(0xFF323438),
    surfaceContainerHighest = Color(0xFF3A3D42),
)
