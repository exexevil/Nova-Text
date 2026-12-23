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
 * Centralized Material Design 3 motion language for NOVA Messages.
 *
 * Timings follow M3 easing and duration guidance (standard ~300ms, enter ~250-300ms,
 * exit ~200-240ms, emphasized decelerate for larger transitions), tuned for fluid yet
 * responsive everyday messaging. Automatically drops to 0ms when system Reduced Motion is active.
 */
object MotionTokens {
    // Material Design 3 Easing Curves
    val StandardEasing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)
    val StandardDecelEasing = CubicBezierEasing(0.0f, 0.0f, 0.0f, 1.0f)
    val StandardAccelEasing = CubicBezierEasing(0.3f, 0.0f, 1.0f, 1.0f)
    val EmphasizedDecelEasing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)
    val EmphasizedAccelEasing = CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f)

    // Backwards-compatible aliases
    val DecelEasing = EmphasizedDecelEasing
    val AccelEasing = EmphasizedAccelEasing

    // Balanced M3 Durations (milliseconds)
    const val TOUCH_DURATION_MS = 150
    const val SMALL_TRANSITION_MS = 200
    const val BUBBLE_ENTRANCE_MS = 235
    const val SEARCH_ENTER_MS = 270
    const val SEARCH_EXIT_MS = 210
    const val NAV_ENTER_MS = 300
    const val NAV_EXIT_MS = 240
    const val SNACKBAR_ENTER_MS = 260
    const val SNACKBAR_EXIT_MS = 200
    const val SHEET_MS = 320
    const val LARGE_TRANSITION_MS = 360

    fun <T> itemPlacementSpring() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 380f
    )

    fun <T> fabSpring() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 440f
    )

    fun <T> navEnterSpec(reducedMotion: Boolean) = tween<T>(
        durationMillis = if (reducedMotion) 0 else NAV_ENTER_MS,
        easing = EmphasizedDecelEasing
    )

    fun <T> navExitSpec(reducedMotion: Boolean) = tween<T>(
        durationMillis = if (reducedMotion) 0 else NAV_EXIT_MS,
        easing = EmphasizedAccelEasing
    )

    fun <T> largeTransitionSpec(reducedMotion: Boolean) = tween<T>(
        durationMillis = if (reducedMotion) 0 else LARGE_TRANSITION_MS,
        easing = EmphasizedDecelEasing
    )

    fun <T> searchEnterSpec(reducedMotion: Boolean) = tween<T>(
        durationMillis = if (reducedMotion) 0 else SEARCH_ENTER_MS,
        easing = EmphasizedDecelEasing
    )

    fun <T> searchExitSpec(reducedMotion: Boolean) = tween<T>(
        durationMillis = if (reducedMotion) 0 else SEARCH_EXIT_MS,
        easing = StandardAccelEasing
    )

    fun <T> snackbarEnterSpec(reducedMotion: Boolean) = tween<T>(
        durationMillis = if (reducedMotion) 0 else SNACKBAR_ENTER_MS,
        easing = EmphasizedDecelEasing
    )

    fun <T> snackbarExitSpec(reducedMotion: Boolean) = tween<T>(
        durationMillis = if (reducedMotion) 0 else SNACKBAR_EXIT_MS,
        easing = StandardAccelEasing
    )

    fun <T> bubbleEntranceSpec(reducedMotion: Boolean) = tween<T>(
        durationMillis = if (reducedMotion) 0 else BUBBLE_ENTRANCE_MS,
        easing = EmphasizedDecelEasing
    )

    fun <T> smallTransitionSpec(reducedMotion: Boolean) = tween<T>(
        durationMillis = if (reducedMotion) 0 else SMALL_TRANSITION_MS,
        easing = StandardEasing
    )

    fun <T> quickFade(reducedMotion: Boolean) = tween<T>(
        durationMillis = if (reducedMotion) 0 else BUBBLE_ENTRANCE_MS,
        easing = StandardDecelEasing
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
