package com.example.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.example.domain.model.ThemeMode

private val LightColorScheme = lightColorScheme(
    primary = NovaBlueLight,
    onPrimary = NovaOnBlueLight,
    primaryContainer = NovaBlueContainerLight,
    onPrimaryContainer = NovaOnBlueContainerLight,
    secondary = NovaMintLight,
    onSecondary = NovaOnMintLight,
    secondaryContainer = NovaMintContainerLight,
    onSecondaryContainer = NovaOnMintContainerLight,
    tertiary = NovaSlateLight,
    onTertiary = NovaOnSlateLight,
    tertiaryContainer = NovaSlateContainerLight,
    onTertiaryContainer = NovaOnSlateContainerLight,
    error = NovaErrorLight,
    onError = NovaOnErrorLight,
    errorContainer = NovaErrorContainerLight,
    onErrorContainer = NovaOnErrorContainerLight,
    background = NovaBackgroundLight,
    onBackground = NovaOnBackgroundLight,
    surface = NovaSurfaceLight,
    onSurface = NovaOnSurfaceLight,
    surfaceVariant = NovaSurfaceVariantLight,
    onSurfaceVariant = NovaOnSurfaceVariantLight,
    outline = NovaOutlineLight,
    outlineVariant = NovaOutlineVariantLight,
    surfaceContainerLowest = NovaSurfaceContainerLowestLight,
    surfaceContainerLow = NovaSurfaceContainerLowLight,
    surfaceContainer = NovaSurfaceContainerLight,
    surfaceContainerHigh = NovaSurfaceContainerHighLight,
    surfaceContainerHighest = NovaSurfaceContainerHighestLight
)

private val DarkColorScheme = darkColorScheme(
    primary = NovaBlueDark,
    onPrimary = NovaOnBlueDark,
    primaryContainer = NovaBlueContainerDark,
    onPrimaryContainer = NovaOnBlueContainerDark,
    secondary = NovaMintDark,
    onSecondary = NovaOnMintDark,
    secondaryContainer = NovaMintContainerDark,
    onSecondaryContainer = NovaOnMintContainerDark,
    tertiary = NovaSlateDark,
    onTertiary = NovaOnSlateDark,
    tertiaryContainer = NovaSlateContainerDark,
    onTertiaryContainer = NovaOnSlateContainerDark,
    error = NovaErrorDark,
    onError = NovaOnErrorDark,
    errorContainer = NovaErrorContainerDark,
    onErrorContainer = NovaOnErrorContainerDark,
    background = NovaBackgroundDark,
    onBackground = NovaOnBackgroundDark,
    surface = NovaSurfaceDark,
    onSurface = NovaOnSurfaceDark,
    surfaceVariant = NovaSurfaceVariantDark,
    onSurfaceVariant = NovaOnSurfaceVariantDark,
    outline = NovaOutlineDark,
    outlineVariant = NovaOutlineVariantDark,
    surfaceContainerLowest = NovaSurfaceContainerLowestDark,
    surfaceContainerLow = NovaSurfaceContainerLowDark,
    surfaceContainer = NovaSurfaceContainerDark,
    surfaceContainerHigh = NovaSurfaceContainerHighDark,
    surfaceContainerHighest = NovaSurfaceContainerHighestDark
)

@Immutable
data class NovaExtendedColors(
    val outgoingBubble: Color,
    val onOutgoingBubble: Color,
    val incomingBubble: Color,
    val onIncomingBubble: Color,
    val otpAccent: Color,
    val otpContainer: Color,
    val onOtpContainer: Color,
    val unreadDot: Color,
    val avatarPalette: List<Color>,
    val isDark: Boolean
)

private val LightExtendedColors = NovaExtendedColors(
    outgoingBubble = OutgoingBubbleLight,
    onOutgoingBubble = OutgoingTextLight,
    incomingBubble = IncomingBubbleLight,
    onIncomingBubble = IncomingTextLight,
    otpAccent = NovaMintLight,
    otpContainer = NovaMintContainerLight,
    onOtpContainer = NovaOnMintContainerLight,
    unreadDot = NovaBlueLight,
    avatarPalette = AvatarPaletteLight,
    isDark = false
)

private val DarkExtendedColors = NovaExtendedColors(
    outgoingBubble = OutgoingBubbleDark,
    onOutgoingBubble = OutgoingTextDark,
    incomingBubble = IncomingBubbleDark,
    onIncomingBubble = IncomingTextDark,
    otpAccent = NovaMintDark,
    otpContainer = NovaMintContainerDark,
    onOtpContainer = NovaOnMintContainerDark,
    unreadDot = NovaBlueDark,
    avatarPalette = AvatarPaletteDark,
    isDark = true
)

val LocalNovaColors = staticCompositionLocalOf { LightExtendedColors }

val NovaShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

object NovaTheme {
    val colors: NovaExtendedColors
        @Composable get() = LocalNovaColors.current
}

@Composable
fun NovaMessagesTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val extendedColors = if (darkTheme) DarkExtendedColors else LightExtendedColors

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !darkTheme
                controller.isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    CompositionLocalProvider(LocalNovaColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = NovaShapes,
            content = content
        )
    }
}
