package net.euraika.notetaker.android.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Desktop Euraika-Notetaker's tokens (app/src/renderer/src/styles.css, its light and dark palettes), as the iPhone's Theme.swift
 * has them, so the phone reads as the same app. Material 3 gets the same colours, so its own parts fit in.
 */
@Immutable
data class EuraikaNotetakerColors(
    val bg: Color,
    val chrome: Color,
    val card: Color,
    val float: Color,
    val ink: Color,
    val muted: Color,
    val heading: Color,
    /** the written summary, a step softer than ink */
    val written: Color,
    val line: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val control: Color,
    val rowPressed: Color,
    val live: Color,
    val danger: Color,
    /** Blue Light on light surfaces; Euraika Gold highlights on dark ones (the onboarding pictures) */
    val art: Color,
    val artSoft: Color,
)

private fun c(hex: Long) = Color(0xFF000000 or hex)

val LightColors = EuraikaNotetakerColors(
    bg = c(0xFFFFFF), chrome = c(0xF3F3F3), card = c(0xF6F6F6), float = c(0xFFFFFF), ink = c(0x29292C),
    muted = c(0x606066), heading = c(0x29292C), written = c(0x54545A), line = c(0xE6E6E8), accent = c(0x001C3A),
    accentSoft = c(0xF1F5FC), onAccent = c(0xFFFFFF), control = c(0xECECEE), rowPressed = c(0xF0F0F1),
    live = c(0x416D48), danger = c(0xB63C4D), art = c(0x003369), artSoft = c(0xF1F5FC),
)

val DarkColors = EuraikaNotetakerColors(
    bg = c(0x1B1B1D), chrome = c(0x242425), card = c(0x202021), float = c(0x29292B), ink = c(0xE7E6EB),
    muted = c(0xA7A4AD), heading = c(0xE7E6EB), written = c(0xC6C3CC), line = c(0x343436), accent = c(0xF4A616),
    accentSoft = c(0x00295C), onAccent = c(0x001C3A), control = c(0x333335), rowPressed = c(0x262628),
    live = c(0xAED4B5), danger = c(0xF098A5), art = c(0xF4A616), artSoft = c(0x00295C),
)

/** Euraika Blue: the lock screen's and the launch screen's. */
val LockBlue = Color(0xFF001C3A)

val LocalEuraikaNotetakerColors = staticCompositionLocalOf { LightColors }

/** The tokens, as `Theme.ink` reads on the iPhone. */
object Theme {
    val colors: EuraikaNotetakerColors @Composable @ReadOnlyComposable get() = LocalEuraikaNotetakerColors.current
}

@Composable
fun EuraikaNotetakerTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val y = if (dark) DarkColors else LightColors
    val scheme = if (dark) {
        darkColorScheme(
            primary = y.accent, onPrimary = y.onAccent, primaryContainer = y.accentSoft, onPrimaryContainer = y.ink,
            secondary = y.accent, onSecondary = y.onAccent, secondaryContainer = y.accentSoft, onSecondaryContainer = y.ink,
            background = y.bg, onBackground = y.ink, surface = y.bg, onSurface = y.ink, surfaceVariant = y.card,
            onSurfaceVariant = y.muted, surfaceContainer = y.chrome, surfaceContainerHigh = y.float,
            surfaceContainerHighest = y.control, surfaceContainerLow = y.card, surfaceContainerLowest = y.bg,
            outline = y.line, outlineVariant = y.line, error = y.danger, onError = y.bg,
        )
    } else {
        lightColorScheme(
            primary = y.accent, onPrimary = y.onAccent, primaryContainer = y.accentSoft, onPrimaryContainer = y.ink,
            secondary = y.accent, onSecondary = y.onAccent, secondaryContainer = y.accentSoft, onSecondaryContainer = y.ink,
            background = y.bg, onBackground = y.ink, surface = y.bg, onSurface = y.ink, surfaceVariant = y.card,
            onSurfaceVariant = y.muted, surfaceContainer = y.chrome, surfaceContainerHigh = y.float,
            surfaceContainerHighest = y.control, surfaceContainerLow = y.card, surfaceContainerLowest = y.bg,
            outline = y.line, outlineVariant = y.line, error = y.danger, onError = y.bg,
        )
    }
    CompositionLocalProvider(LocalEuraikaNotetakerColors provides y) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
