package com.fabrimena.wakeywakey.relay.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight

// La misma paleta que la app: fondos casi negros, texto gris claro y un acento ámbar.
val Background = Color(0xFF0E0E10)
val SurfaceCard = Color(0xFF18181B)
val SurfaceRaised = Color(0xFF212125)
val Outline = Color(0xFF2A2A2F)
val TextPrimary = Color(0xFFECECEE)
val TextSecondary = Color(0xFFA1A1A8)
val TextMuted = Color(0xFF65656D)
val Accent = Color(0xFFF5C26B)
val OnAccent = Color(0xFF1F1606)
val Online = Color(0xFF7DD3A8)
val Danger = Color(0xFFF2877E)

private val DarkColors = darkColorScheme(
    primary = Accent,
    onPrimary = OnAccent,
    secondary = Accent,
    onSecondary = OnAccent,
    background = Background,
    onBackground = TextPrimary,
    surface = Background,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceCard,
    onSurfaceVariant = TextSecondary,
    surfaceContainer = SurfaceCard,
    surfaceContainerHigh = SurfaceRaised,
    surfaceContainerHighest = SurfaceRaised,
    outline = Outline,
    outlineVariant = Outline,
    error = Danger,
)

private val RelayTypography = Typography().run {
    copy(
        headlineMedium = headlineMedium.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
    )
}

@Composable
fun RelayTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkColors, typography = RelayTypography, content = content)
}
