package com.nahinzaman.pulsebattery.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.nahinzaman.pulsebattery.data.ThemeMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Springy 120Hz liquid press-and-rebound modifier for tactile buttons, pills & chips.
 * Reads scale strictly inside graphicsLayer so there are 0 recompositions per bounce.
 */
fun Modifier.liquidBounceEffect(enabled: Boolean = true): Modifier = composed {
    var pressed by remember { mutableStateOf(false) }
    val scaleState = animateFloatAsState(
        targetValue = if (pressed && enabled) 0.94f else 1f,
        animationSpec = spring(
            dampingRatio = 0.70f,
            stiffness = 620f
        ),
        label = "liquidBounceScale"
    )

    this
        .graphicsLayer {
            val s = scaleState.value
            scaleX = s
            scaleY = s
        }
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                pressed = true
                waitForUpOrCancellation()
                pressed = false
            }
        }
}

fun Modifier.liquidPress(
    enabled: Boolean = true,
    onClick: () -> Unit
): Modifier = composed {
    val haptic = LocalHapticFeedback.current
    this
        .liquidBounceEffect(enabled = enabled)
        .clickable(enabled = enabled) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        }
}

/**
 * Liquid Glass Light / Dark / Auto Theme Switcher locked at 120fps:
 * capsule slide & droplet stretch read exclusively inside offset/graphicsLayer (0 recompositions).
 */
@Composable
fun LiquidGlassThemeSwitcher(
    currentMode: ThemeMode,
    onModeSelected: (ThemeMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPulsePalette.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    val options = remember {
        listOf(
            Triple(ThemeMode.LIGHT, Icons.Rounded.LightMode, "Light"),
            Triple(ThemeMode.DARK, Icons.Rounded.DarkMode, "Dark"),
            Triple(ThemeMode.SYSTEM, Icons.Rounded.BrightnessAuto, "Auto")
        )
    }

    val selectedIndex = options.indexOfFirst { it.first == currentMode }.coerceAtLeast(0)
    val posState = animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = spring(
            dampingRatio = 0.78f,
            stiffness = 480f
        ),
        label = "themeLiquidPos"
    )

    val dockFill = if (palette.isDark) Color(0xCC080C14) else Color(0xE8F8FAFC)
    val dockBorder = if (palette.isDark) Color.White.copy(alpha = 0.16f) else Color(0x280F172A)

    val capsuleFill = remember(palette.isDark) {
        if (palette.isDark) {
            Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.18f),
                    Color(0xA6020408),
                    Color.White.copy(alpha = 0.06f)
                )
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0x260B1120),
                    Color(0x140B1120),
                    Color.White.copy(alpha = 0.65f)
                )
            )
        }
    }

    val capsuleBorder = remember(palette.isDark, palette.accentEmerald, palette.accentCyan) {
        if (palette.isDark) {
            Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.60f),
                    palette.accentEmerald.copy(alpha = 0.72f),
                    palette.accentCyan.copy(alpha = 0.45f)
                )
            )
        } else {
            Brush.linearGradient(
                colors = listOf(
                    Color(0x700F172A),
                    palette.accentEmerald.copy(alpha = 0.68f),
                    Color(0x400F172A)
                )
            )
        }
    }

    Surface(
        modifier = modifier.height(38.dp),
        shape = CircleShape,
        color = dockFill,
        border = BorderStroke(1.dp, dockBorder),
        shadowElevation = 0.dp
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .width(156.dp)
                .fillMaxHeight()
                .padding(3.dp)
        ) {
            val slotWidth = maxWidth / options.size
            val slotWidthPx = with(density) { slotWidth.toPx() }

            // Sliding Liquid Glass Capsule (zero recomposition)
            Box(
                modifier = Modifier
                    .width(slotWidth)
                    .fillMaxHeight()
                    .offset {
                        IntOffset(x = (posState.value * slotWidthPx).roundToInt(), y = 0)
                    }
                    .graphicsLayer {
                        val pos = posState.value
                        val localFrac = pos - floor(pos)
                        val transitWave = sin(localFrac * PI).toFloat()
                        scaleX = 1f + (0.16f * transitWave)
                        scaleY = 1f - (0.06f * transitWave)
                    }
                    .clip(CircleShape)
                    .background(capsuleFill)
                    .border(width = 1.25.dp, brush = capsuleBorder, shape = CircleShape)
            )

            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                options.forEachIndexed { idx, (mode, icon, label) ->
                    val isSelected = currentMode == mode
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                if (currentMode != mode) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onModeSelected(mode)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = label,
                            tint = if (isSelected) palette.accentEmerald else palette.textMuted,
                            modifier = Modifier
                                .size(16.dp)
                                .graphicsLayer {
                                    val focus = 1f - abs(posState.value - idx.toFloat()).coerceIn(0f, 1f)
                                    val s = 1f + (0.12f * focus)
                                    scaleX = s
                                    scaleY = s
                                }
                        )
                    }
                }
            }
        }
    }
}

/**
 * Custom Liquid Glass Toggle Switch with GPU-only droplet slide & single animation clock (0 recompositions).
 */
@Composable
fun LiquidToggleSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    activeColor: Color? = null
) {
    val palette = LocalPulsePalette.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val targetAccent = activeColor ?: palette.accentEmerald

    val progressState = animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = 520f
        ),
        label = "liquidToggleProgress"
    )

    val trackWidth = 54.dp
    val trackHeight = 30.dp
    val thumbSize = 22.dp
    val travelPx = with(density) { (trackWidth - thumbSize - 8.dp).toPx() }
    val trackOffColor = palette.surfaceElevated
    val trackOnColor = targetAccent.copy(alpha = 0.34f)
    val borderOffColor = palette.borderSubtle
    val borderOnColor = targetAccent.copy(alpha = 0.85f)
    val thumbOffColor = palette.textMuted

    Box(
        modifier = modifier
            .size(width = trackWidth, height = trackHeight)
            .clip(CircleShape)
            .drawBehind {
                val p = progressState.value.coerceIn(0f, 1f)
                val r = size.height / 2f
                drawRoundRect(
                    color = lerp(trackOffColor, trackOnColor, p),
                    cornerRadius = CornerRadius(r, r)
                )
                drawRoundRect(
                    color = lerp(borderOffColor, borderOnColor, p),
                    cornerRadius = CornerRadius(r, r),
                    style = Stroke(width = 1.3.dp.toPx())
                )
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            }
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .size(thumbSize)
                .offset { IntOffset(x = (progressState.value * travelPx).roundToInt(), y = 0) }
                .graphicsLayer {
                    val p = progressState.value.coerceIn(0f, 1f)
                    val transitWave = sin(p * PI).toFloat()
                    scaleX = 1f + (0.28f * transitWave)
                    scaleY = 1f - (0.12f * transitWave)
                }
                .clip(CircleShape)
                .drawBehind {
                    val p = progressState.value.coerceIn(0f, 1f)
                    val thumbColor = lerp(thumbOffColor, targetAccent, p)
                    drawCircle(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.45f),
                                thumbColor
                            )
                        )
                    )
                }
                .border(1.dp, Color.White.copy(alpha = 0.55f), CircleShape)
        )
    }
}

/**
 * 120Hz liquid flowing expand/collapse transition for inline cards, hints & reports.
 */
@Composable
fun LiquidAnimatedVisibility(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable AnimatedVisibilityScope.() -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = expandVertically(
            animationSpec = spring(dampingRatio = 0.84f, stiffness = 520f)
        ) + scaleIn(
            initialScale = 0.95f,
            transformOrigin = TransformOrigin(0.5f, 0f),
            animationSpec = spring(dampingRatio = 0.82f, stiffness = 520f)
        ) + fadeIn(tween(180, easing = FastOutSlowInEasing)),
        exit = shrinkVertically(
            animationSpec = spring(dampingRatio = 0.88f, stiffness = 560f)
        ) + scaleOut(
            targetScale = 0.96f,
            transformOrigin = TransformOrigin(0.5f, 0f),
            animationSpec = tween(140, easing = FastOutSlowInEasing)
        ) + fadeOut(tween(140, easing = FastOutSlowInEasing)),
        content = content
    )
}

/**
 * Full-screen 120 FPS Liquid Glass Flowing Pop-up Sheet.
 * Driven by a single Animatable + graphicsLayer transforms so Android RenderThread animates
 * every frame at locked 120Hz with 0 recompositions and 0 per-frame shadow re-tessellation.
 */
@Composable
fun LiquidPopupDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = LocalPulsePalette.current
    val navPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val maxHeightDp = (LocalConfiguration.current.screenHeightDp * 0.84f).dp

    var keepComposed by remember { mutableStateOf(visible) }
    val progress = remember { Animatable(if (visible) 1f else 0f) }

    LaunchedEffect(visible) {
        if (visible) {
            keepComposed = true
            progress.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.84f,
                    stiffness = 560f
                )
            )
        } else if (keepComposed) {
            progress.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = 175, easing = FastOutSlowInEasing)
            )
            keepComposed = false
        }
    }

    BackHandler(enabled = visible) {
        onDismiss()
    }

    if (!keepComposed) return

    val sheetShape = remember { RoundedCornerShape(30.dp) }
    val sheetBg = if (palette.isDark) Color(0xF5101520) else Color(0xFAFFFFFF)
    val backdropColor = if (palette.isDark) Color(0xAD000000) else Color(0x70000000)

    val rimBrush = remember(palette.isDark, palette.accentEmerald, palette.accentCyan) {
        if (palette.isDark) {
            Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.34f),
                    palette.accentEmerald.copy(alpha = 0.45f),
                    palette.accentCyan.copy(alpha = 0.30f),
                    Color.White.copy(alpha = 0.08f)
                )
            )
        } else {
            Brush.linearGradient(
                colors = listOf(
                    Color(0x440F172A),
                    palette.accentEmerald.copy(alpha = 0.35f),
                    Color(0x200F172A)
                )
            )
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Pure GPU-faded scrim backdrop
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = progress.value.coerceIn(0f, 1f)
                }
                .background(backdropColor)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
        )

        // Pure GPU-animated popup sheet container
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = navPadding + 8.dp)
                .graphicsLayer {
                    val p = progress.value
                    alpha = p.coerceIn(0f, 1f)
                    val s = 0.91f + (0.09f * p)
                    scaleX = s
                    scaleY = s
                    transformOrigin = TransformOrigin(0.5f, 1f)
                    translationY = (1f - p) * (size.height * 0.24f).coerceAtLeast(140f)
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxHeightDp),
                shape = sheetShape,
                color = sheetBg,
                border = BorderStroke(1.3.dp, rimBrush),
                shadowElevation = 0.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                        .padding(top = 12.dp, bottom = 14.dp)
                ) {
                    // Liquid Glass Pill Handle
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .width(42.dp)
                            .height(4.5.dp)
                            .clip(CircleShape)
                            .background(palette.textMuted.copy(alpha = 0.45f))
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    content()
                }
            }
        }
    }
}
