package com.example.ui.components

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Centralized motion language for NOVA Messages.
 * Automatically softens/shortens transitions when system Reduced Motion is active.
 */
object MotionTokens {
    val DecelEasing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)
    val AccelEasing = CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f)

    const val TOUCH_DURATION_MS = 120
    const val BUBBLE_ENTRANCE_MS = 170
    const val NAV_ENTER_MS = 230
    const val NAV_EXIT_MS = 190
    const val SHEET_MS = 240
    const val SEARCH_MS = 210

    fun <T> itemPlacementSpring() = spring<T>(
        dampingRatio = 0.88f,
        stiffness = 460f
    )

    fun <T> fabSpring() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 500f
    )

    fun <T> navEnterSpec(reducedMotion: Boolean) = tween<T>(
        durationMillis = if (reducedMotion) 0 else NAV_ENTER_MS,
        easing = DecelEasing
    )

    fun <T> navExitSpec(reducedMotion: Boolean) = tween<T>(
        durationMillis = if (reducedMotion) 0 else NAV_EXIT_MS,
        easing = AccelEasing
    )

    fun <T> quickFade(reducedMotion: Boolean) = tween<T>(
        durationMillis = if (reducedMotion) 0 else BUBBLE_ENTRANCE_MS,
        easing = DecelEasing
    )

    fun isReducedMotionEnabled(context: Context): Boolean {
        return runCatching {
            val scale = Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
            scale == 0f
        }.getOrDefault(false)
    }
}

@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) { MotionTokens.isReducedMotionEnabled(context) }
}
