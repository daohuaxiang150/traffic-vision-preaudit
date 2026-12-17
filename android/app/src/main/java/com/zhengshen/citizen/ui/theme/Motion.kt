package com.zhengshen.citizen.ui.theme

import android.provider.Settings
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.IntOffset

val ZhengshenEaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
val ZhengshenDrawerCurve = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)

const val MotionPressMs = 140
const val MotionEnterMs = 210
const val MotionExitMs = 155
const val MotionSheetMs = 280
const val MotionPushMs = 260

fun <T> zhengshenSnappySpring() = spring<T>(
    dampingRatio = 0.86f,
    stiffness = 480f,
)

fun <T> zhengshenGentleSpring() = spring<T>(
    dampingRatio = 0.90f,
    stiffness = 340f,
)

@Composable
fun rememberReducedMotion(): Boolean {
    if (LocalInspectionMode.current) return false
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
}

fun pushEnterTransition(reducedMotion: Boolean): EnterTransition = if (reducedMotion) {
    fadeIn(tween(120))
} else {
    slideInHorizontally(
        initialOffsetX = { fullWidth -> fullWidth / 4 },
        animationSpec = tween(MotionPushMs, easing = ZhengshenEaseOut),
    ) + fadeIn(tween(MotionEnterMs, easing = ZhengshenEaseOut))
}

fun pushExitTransition(reducedMotion: Boolean): ExitTransition = if (reducedMotion) {
    fadeOut(tween(100))
} else {
    slideOutHorizontally(
        targetOffsetX = { fullWidth -> -fullWidth / 10 },
        animationSpec = tween(MotionPushMs, easing = ZhengshenEaseOut),
    ) + fadeOut(tween(MotionExitMs, easing = ZhengshenEaseOut))
}

fun popEnterTransition(reducedMotion: Boolean): EnterTransition = if (reducedMotion) {
    fadeIn(tween(120))
} else {
    slideInHorizontally(
        initialOffsetX = { fullWidth -> -fullWidth / 10 },
        animationSpec = tween(MotionPushMs, easing = ZhengshenEaseOut),
    ) + fadeIn(tween(MotionEnterMs, easing = ZhengshenEaseOut))
}

fun popExitTransition(reducedMotion: Boolean): ExitTransition = if (reducedMotion) {
    fadeOut(tween(100))
} else {
    slideOutHorizontally(
        targetOffsetX = { fullWidth -> fullWidth / 4 },
        animationSpec = tween(MotionExitMs, easing = ZhengshenEaseOut),
    ) + fadeOut(tween(MotionExitMs, easing = ZhengshenEaseOut))
}

fun modalEnterTransition(reducedMotion: Boolean): EnterTransition = if (reducedMotion) {
    fadeIn(tween(120))
} else {
    slideInVertically(
        initialOffsetY = { fullHeight -> fullHeight / 7 },
        animationSpec = tween(MotionSheetMs, easing = ZhengshenDrawerCurve),
    ) + fadeIn(tween(MotionEnterMs, easing = ZhengshenEaseOut))
}

fun modalExitTransition(reducedMotion: Boolean): ExitTransition = if (reducedMotion) {
    fadeOut(tween(100))
} else {
    slideOutVertically(
        targetOffsetY = { fullHeight -> fullHeight / 7 },
        animationSpec = tween(MotionExitMs + 30, easing = ZhengshenDrawerCurve),
    ) + fadeOut(tween(MotionExitMs, easing = ZhengshenEaseOut))
}

fun <S> AnimatedContentTransitionScope<S>.tabCrossfadeSpec(reducedMotion: Boolean): ContentTransform =
    if (reducedMotion) {
        fadeIn(tween(110)) togetherWith fadeOut(tween(90))
    } else {
        (fadeIn(tween(190, easing = ZhengshenEaseOut)) + scaleIn(
            initialScale = 0.985f,
            animationSpec = tween(190, easing = ZhengshenEaseOut),
        )) togetherWith fadeOut(tween(130, easing = ZhengshenEaseOut))
    }

fun <S> AnimatedContentTransitionScope<S>.pillMorphSpec(reducedMotion: Boolean): ContentTransform =
    if (reducedMotion) {
        fadeIn(tween(100)) togetherWith fadeOut(tween(80))
    } else {
        (fadeIn(tween(180, easing = ZhengshenEaseOut)) + scaleIn(
            initialScale = 0.95f,
            animationSpec = tween(180, easing = ZhengshenEaseOut),
        )) togetherWith (fadeOut(tween(120, easing = ZhengshenEaseOut)) + scaleOut(
            targetScale = 0.96f,
            animationSpec = tween(120, easing = ZhengshenEaseOut),
        ))
    }

@Composable
fun rememberSkeletonPulseAlpha(): Float {
    val reduced = rememberReducedMotion()
    if (reduced) return 0.65f
    val transition = rememberInfiniteTransition(label = "skeletonPulse")
    val alpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = ZhengshenEaseOut),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "skeletonAlpha",
    )
    return alpha
}

fun Modifier.pressableScale(
    enabled: Boolean = true,
    pressedScale: Float = 0.97f,
    haptic: Boolean = false,
    onClick: () -> Unit,
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val hapticFeedback = LocalHapticFeedback.current
    val reducedMotion = rememberReducedMotion()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled && !reducedMotion) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = 620f,
        ),
        label = "pressScale",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = {
                if (haptic) {
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                onClick()
            },
        )
}

fun intOffsetSpring() = spring<IntOffset>(
    dampingRatio = 0.88f,
    stiffness = 440f,
)
