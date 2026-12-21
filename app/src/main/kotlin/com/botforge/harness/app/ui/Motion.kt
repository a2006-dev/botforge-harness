package com.botforge.harness.app.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import kotlin.math.sqrt

val LocalReducedMotion = staticCompositionLocalOf { false }

object Motion {

    const val MESSAGE_STIFFNESS: Float = 460f

    const val MESSAGE_DAMPING: Float = 34f

    const val MESSAGE_MASS: Float = 0.7f

    const val FAB_STIFFNESS: Float = 500f

    const val FAB_DAMPING: Float = 30f

    const val PANEL_STIFFNESS: Float = 380f

    const val PANEL_DAMPING: Float = 34f

    const val REDUCED_DURATION_MS: Int = 120

    val messageDampingRatio: Float =
        MESSAGE_DAMPING / (2f * sqrt(MESSAGE_STIFFNESS * MESSAGE_MASS))

    val fabDampingRatio: Float = FAB_DAMPING / (2f * sqrt(FAB_STIFFNESS))

    val panelDampingRatio: Float = PANEL_DAMPING / (2f * sqrt(PANEL_STIFFNESS))

    fun <T> message(reduced: Boolean): FiniteAnimationSpec<T> =
        if (reduced) tween<T>(REDUCED_DURATION_MS) else spring<T>(
            dampingRatio = messageDampingRatio,
            stiffness = MESSAGE_STIFFNESS,
        )

    fun <T> fab(reduced: Boolean): FiniteAnimationSpec<T> =
        if (reduced) tween<T>(REDUCED_DURATION_MS) else spring<T>(
            dampingRatio = fabDampingRatio,
            stiffness = FAB_STIFFNESS,
        )

    fun <T> panel(reduced: Boolean): FiniteAnimationSpec<T> =
        if (reduced) tween<T>(REDUCED_DURATION_MS) else spring<T>(
            dampingRatio = panelDampingRatio,
            stiffness = PANEL_STIFFNESS,
        )

    fun <T> fade(reduced: Boolean): FiniteAnimationSpec<T> = tween<T>(REDUCED_DURATION_MS)
}

@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) { readReducedMotion(context) }
}

fun readReducedMotion(context: Context): Boolean {
    val scale = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }.getOrDefault(1f)
    return scale == 0f
}
