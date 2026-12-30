package com.nahinzaman.pulsebattery.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nahinzaman.pulsebattery.data.ThemeMode
import com.nahinzaman.pulsebattery.data.formatBatteryHealthPercent
import com.nahinzaman.pulsebattery.fps.GameplayAnalysisReport
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun MinimalCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = LocalPulsePalette.current
    val shape = RoundedCornerShape(24.dp)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) {
                    Modifier.clip(shape).clickable(onClick = onClick)
                } else {
                    Modifier
                }
            ),
        shape = shape,
        color = palette.surfaceCard,
        border = BorderStroke(1.dp, palette.borderSubtle),
        tonalElevation = 0.dp,
        shadowElevation = if (palette.isDark) 0.dp else 2.dp
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            content = content
        )
    }
}

@Composable
fun ThemeModePillSelector(
    currentMode: ThemeMode,
    onModeSelected: (ThemeMode) -> Unit
) {
    val palette = LocalPulsePalette.current
    val options = listOf(
        Triple(ThemeMode.LIGHT, Icons.Rounded.LightMode, "Light"),
        Triple(ThemeMode.DARK, Icons.Rounded.DarkMode, "Dark"),
        Triple(ThemeMode.SYSTEM, Icons.Rounded.BrightnessAuto, "Auto")
    )

    Surface(
        shape = CircleShape,
        color = palette.pillBackground,
        border = BorderStroke(1.dp, palette.borderSubtle)
    ) {
        Row(
            modifier = Modifier.padding(3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            options.forEach { (mode, icon, label) ->
                val selected = currentMode == mode
                Surface(
                    shape = CircleShape,
                    color = if (selected) palette.surfaceCard else Color.Transparent,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { onModeSelected(mode) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = label,
                            tint = if (selected) palette.accentEmerald else palette.textMuted,
                            modifier = Modifier.size(15.dp)
                        )
                        if (selected) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.textPrimary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DualArcHealthGauge(
    healthPercent: Float,
    chargeLevelPercent: Int,
    isCharging: Boolean,
    healthStatusText: String,
    modifier: Modifier = Modifier
) {
    val palette = LocalPulsePalette.current

    val targetHealth = healthPercent.coerceIn(0f, 100f)
    val animatedHealthState = animateFloatAsState(
        targetValue = targetHealth,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = 180f
        ),
        label = "healthArc"
    )

    val animatedLevelState = animateFloatAsState(
        targetValue = chargeLevelPercent.coerceIn(0, 100).toFloat(),
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = 220f
        ),
        label = "levelArc"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "pulseGlow")
    val glowPulseState = infiniteTransition.animateFloat(
        initialValue = 0.14f,
        targetValue = if (isCharging) 0.34f else 0.20f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "glowAlpha"
    )

    val healthAccent = when {
        healthPercent >= 90f -> palette.accentEmerald
        healthPercent >= 80f -> palette.accentAmber
        else -> palette.accentCoral
    }

    val formattedHealthPct = formatBatteryHealthPercent(healthPercent)
    val healthIntPart = formattedHealthPct.substringBefore('.')
    val healthDecPart = "." + formattedHealthPct.substringAfter('.')
    val isThreeDigits = healthIntPart.length >= 3

    Box(
        modifier = modifier.size(222.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(222.dp)) {
            val animatedHealth = animatedHealthState.value
            val animatedLevel = animatedLevelState.value
            val glowPulse = glowPulseState.value
            val center = Offset(size.width / 2f, size.height / 2f)

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        healthAccent.copy(alpha = glowPulse),
                        Color.Transparent
                    ),
                    center = center,
                    radius = size.minDimension * 0.48f
                ),
                radius = size.minDimension * 0.48f,
                center = center
            )

            val startAngle = 140f
            val fullSweep = 260f

            val outerStroke = 13.dp.toPx()
            val outerInset = outerStroke / 2f + 6.dp.toPx()
            val outerSize = Size(size.width - outerInset * 2, size.height - outerInset * 2)

            drawArc(
                color = palette.borderSubtle,
                startAngle = startAngle,
                sweepAngle = fullSweep,
                useCenter = false,
                topLeft = Offset(outerInset, outerInset),
                size = outerSize,
                style = Stroke(width = outerStroke, cap = StrokeCap.Round)
            )

            drawArc(
                brush = Brush.sweepGradient(
                    colors = listOf(
                        palette.accentCyan,
                        healthAccent,
                        healthAccent
                    ),
                    center = center
                ),
                startAngle = startAngle,
                sweepAngle = fullSweep * (animatedHealth / 100f),
                useCenter = false,
                topLeft = Offset(outerInset, outerInset),
                size = outerSize,
                style = Stroke(width = outerStroke, cap = StrokeCap.Round)
            )

            val innerStroke = 6.dp.toPx()
            val innerInset = outerInset + 18.dp.toPx()
            val innerSize = Size(size.width - innerInset * 2, size.height - innerInset * 2)

            drawArc(
                color = palette.borderSubtle.copy(alpha = 0.55f),
                startAngle = startAngle,
                sweepAngle = fullSweep,
                useCenter = false,
                topLeft = Offset(innerInset, innerInset),
                size = innerSize,
                style = Stroke(width = innerStroke, cap = StrokeCap.Round)
            )

            drawArc(
                color = palette.accentCyan.copy(alpha = 0.88f),
                startAngle = startAngle,
                sweepAngle = fullSweep * (animatedLevel / 100f),
                useCenter = false,
                topLeft = Offset(innerInset, innerInset),
                size = innerSize,
                style = Stroke(width = innerStroke, cap = StrokeCap.Round)
            )
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "BATTERY HEALTH",
                style = MaterialTheme.typography.labelMedium,
                color = palette.textMuted,
                letterSpacing = 1.1.sp
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = healthIntPart,
                    style = MaterialTheme.typography.displayLarge.copy(
                        fontSize = if (isThreeDigits) 35.sp else 39.sp,
                        lineHeight = 42.sp,
                        letterSpacing = (-1.0).sp
                    ),
                    maxLines = 1,
                    softWrap = false,
                    color = palette.textPrimary
                )
                Text(
                    text = healthDecPart,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontSize = if (isThreeDigits) 20.sp else 22.sp,
                        lineHeight = 26.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = (-0.4).sp
                    ),
                    maxLines = 1,
                    softWrap = false,
                    color = palette.textPrimary.copy(alpha = 0.85f),
                    modifier = Modifier.padding(bottom = 3.dp)
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Surface(
                shape = CircleShape,
                color = healthAccent.copy(alpha = 0.14f)
            ) {
                Text(
                    text = "$healthStatusText • Charged $chargeLevelPercent%",
                    style = MaterialTheme.typography.labelMedium,
                    color = healthAccent,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
fun HealthCalibrationProgressBar(
    progressPercent: Int,
    label: String,
    isScanning: Boolean,
    modifier: Modifier = Modifier
) {
    val palette = LocalPulsePalette.current
    val clampedPct = progressPercent.coerceIn(0, 100)
    val isComplete = clampedPct >= 100 && !isScanning

    val animatedFraction by animateFloatAsState(
        targetValue = if (isScanning) clampedPct.coerceAtLeast(35) / 100f else clampedPct / 100f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = 140f
        ),
        label = "calProgress"
    )

    val shimmerShift = if (!isComplete) {
        val transition = rememberInfiniteTransition(label = "calShimmer")
        transition.animateFloat(
            initialValue = -0.35f,
            targetValue = 1.35f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "shimmerOffset"
        ).value
    } else 0f

    val accent = if (isComplete) palette.accentEmerald else palette.accentCyan
    val statusBadgeText = if (isScanning) "Syncing..." else "$clampedPct%"

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.surfaceElevated)
            .border(1.dp, accent.copy(alpha = if (isComplete) 0.28f else 0.22f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 11.5.sp,
                    fontWeight = if (isComplete) FontWeight.SemiBold else FontWeight.Medium
                ),
                color = if (isComplete) palette.textPrimary else palette.textSecondary,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = statusBadgeText,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = accent
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape)
                .background(palette.borderSubtle.copy(alpha = 0.75f))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedFraction.coerceIn(0.04f, 1f))
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(
                        Brush.horizontalGradient(
                            colors = if (isComplete) {
                                listOf(palette.accentCyan, palette.accentEmerald)
                            } else {
                                listOf(palette.accentCyan.copy(alpha = 0.85f), palette.accentEmerald.copy(alpha = 0.90f))
                            }
                        )
                    )
            ) {
                if (!isComplete) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val centerX = size.width * shimmerShift
                        val bandW = (size.width * 0.42f).coerceAtLeast(18f)
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color.White.copy(alpha = 0.45f),
                                    Color.Transparent
                                ),
                                startX = centerX - bandW / 2f,
                                endX = centerX + bandW / 2f
                            )
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SmoothPowerWaveSparkline(
    samples: List<Float>,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val infinite = rememberInfiniteTransition(label = "dotPulse")
    val dotScaleState = infinite.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dotScale"
    )

    Canvas(modifier = modifier) {
        if (samples.size < 2) return@Canvas
        val dotScale = dotScaleState.value

        val maxVal = (samples.maxOrNull() ?: 1f).coerceAtLeast(2f) * 1.15f
        val minVal = 0f
        val range = (maxVal - minVal).coerceAtLeast(1f)

        val stepX = size.width / (samples.size - 1).coerceAtLeast(1)
        val points = samples.mapIndexed { index, v ->
            val normalizedY = ((v - minVal) / range).coerceIn(0f, 1f)
            val x = index * stepX
            val y = size.height - (normalizedY * (size.height * 0.82f)) - (size.height * 0.08f)
            Offset(x, y)
        }

        val strokePath = Path().apply {
            moveTo(points.first().x, points.first().y)
            for (i in 0 until points.size - 1) {
                val p0 = points[i]
                val p1 = points[i + 1]
                val controlX = (p0.x + p1.x) / 2f
                cubicTo(controlX, p0.y, controlX, p1.y, p1.x, p1.y)
            }
        }

        val fillPath = Path().apply {
            addPath(strokePath)
            lineTo(points.last().x, size.height)
            lineTo(points.first().x, size.height)
            close()
        }

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(
                    accentColor.copy(alpha = 0.24f),
                    accentColor.copy(alpha = 0.0f)
                )
            )
        )

        drawPath(
            path = strokePath,
            color = accentColor,
            style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
        )

        val lastPt = points.last()
        drawCircle(
            color = accentColor.copy(alpha = 0.28f),
            radius = 6.dp.toPx() * dotScale,
            center = lastPt
        )
        drawCircle(
            color = accentColor,
            radius = 3.5.dp.toPx(),
            center = lastPt
        )
    }
}

/**
 * Interactive Gameplay FPS + Temperature Dual-Curve Timeline Graph.
 */
@Composable
fun GameplayFpsAndTempTimelineChart(
    report: GameplayAnalysisReport,
    modifier: Modifier = Modifier
) {
    val palette = LocalPulsePalette.current
    val samples = report.samples
    if (samples.size < 2) return

    val ceilingFps = when {
        report.maxFps > 125f -> 144f
        report.maxFps > 95f -> 120f
        report.maxFps > 65f -> 90f
        else -> 60f
    }.coerceAtLeast(report.maxFps * 1.08f)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surfaceElevated)
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(palette.accentEmerald)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = "Game FPS (0–${ceilingFps.toInt()})",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textPrimary
                )
                Spacer(modifier = Modifier.width(12.dp))
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(palette.accentCoral)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = "Temp (°C)",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary
                )
            }
            Text(
                text = "${report.durationSec}s session",
                style = MaterialTheme.typography.labelMedium,
                color = palette.textMuted
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(130.dp)
        ) {
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)

            // Reference horizontal grid lines (25%, 50%, 75%, 100%)
            listOf(0.25f, 0.5f, 0.75f, 1.0f).forEach { frac ->
                val y = size.height - (frac * size.height * 0.9f)
                drawLine(
                    color = palette.borderSubtle,
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = dashEffect
                )
            }

            // Average FPS dashed guide line
            val avgY = size.height - ((report.avgFps / ceilingFps).coerceIn(0f, 1f) * size.height * 0.9f)
            drawLine(
                color = palette.accentEmerald.copy(alpha = 0.45f),
                start = Offset(0f, avgY),
                end = Offset(size.width, avgY),
                strokeWidth = 1.2.dp.toPx(),
                pathEffect = dashEffect
            )

            val stepX = size.width / (samples.size - 1).coerceAtLeast(1)

            // FPS Curve
            val fpsPts = samples.mapIndexed { idx, s ->
                val ny = (s.gameFps / ceilingFps).coerceIn(0f, 1f)
                Offset(idx * stepX, size.height - (ny * size.height * 0.9f))
            }

            val fpsPath = Path().apply {
                moveTo(fpsPts.first().x, fpsPts.first().y)
                for (i in 0 until fpsPts.size - 1) {
                    val p0 = fpsPts[i]
                    val p1 = fpsPts[i + 1]
                    val cx = (p0.x + p1.x) / 2f
                    cubicTo(cx, p0.y, cx, p1.y, p1.x, p1.y)
                }
            }

            val fillPath = Path().apply {
                addPath(fpsPath)
                lineTo(fpsPts.last().x, size.height)
                lineTo(fpsPts.first().x, size.height)
                close()
            }

            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        palette.accentEmerald.copy(alpha = 0.25f),
                        palette.accentEmerald.copy(alpha = 0.0f)
                    )
                )
            )
            drawPath(
                path = fpsPath,
                color = palette.accentEmerald,
                style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
            )

            // Thermal Curve (mapped across 25°C .. 50°C band)
            val tempPts = samples.mapIndexed { idx, s ->
                val nt = ((s.tempC - 24f) / 26f).coerceIn(0.05f, 0.95f)
                Offset(idx * stepX, size.height - (nt * size.height * 0.9f))
            }
            val tempPath = Path().apply {
                moveTo(tempPts.first().x, tempPts.first().y)
                for (i in 0 until tempPts.size - 1) {
                    val p0 = tempPts[i]
                    val p1 = tempPts[i + 1]
                    val cx = (p0.x + p1.x) / 2f
                    cubicTo(cx, p0.y, cx, p1.y, p1.x, p1.y)
                }
            }
            drawPath(
                path = tempPath,
                color = palette.accentCoral.copy(alpha = 0.8f),
                style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
            )
        }
    }
}

/**
 * Alternative Gameplay Frame-Rate Stability Zone Breakdown View.
 */
@Composable
fun GameplayStabilityDistributionBars(
    report: GameplayAnalysisReport,
    modifier: Modifier = Modifier
) {
    val palette = LocalPulsePalette.current
    val samples = report.samples
    val total = samples.size.coerceAtLeast(1).toFloat()
    val refTarget = report.maxFps.coerceAtLeast(report.avgFps).coerceAtLeast(30f)

    val ultraSmoothPct = (samples.count { it.gameFps >= refTarget * 0.88f } / total) * 100f
    val stablePct = (samples.count { it.gameFps in (refTarget * 0.72f)..<(refTarget * 0.88f) } / total) * 100f
    val minorDropPct = (samples.count { it.gameFps in (refTarget * 0.52f)..<(refTarget * 0.72f) } / total) * 100f
    val heavyDropPct = (samples.count { it.gameFps < refTarget * 0.52f } / total) * 100f

    val buckets = listOf(
        Triple("Locked / Smooth (≥ ${(refTarget * 0.88f).toInt()} FPS)", ultraSmoothPct, palette.accentEmerald),
        Triple("Stable Playable", stablePct, palette.accentCyan),
        Triple("Minor Frame Dip", minorDropPct, palette.accentAmber),
        Triple("Heavy Stutter / Drop", heavyDropPct, palette.accentCoral)
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surfaceElevated)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        buckets.forEach { (title, pct, color) ->
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(title, style = MaterialTheme.typography.labelMedium, color = palette.textSecondary)
                    Text(
                        String.format(Locale.US, "%.1f%%", pct),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = color
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .clip(CircleShape)
                        .background(palette.borderSubtle)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth((pct / 100f).coerceIn(0f, 1f))
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .background(color)
                    )
                }
            }
        }
    }
}

@Composable
fun MetricMiniTile(
    label: String,
    value: String,
    subValue: String? = null,
    accent: Color? = null,
    modifier: Modifier = Modifier
) {
    val palette = LocalPulsePalette.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surfaceElevated)
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = palette.textMuted
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = accent ?: palette.textPrimary
        )
        if (!subValue.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subValue,
                style = MaterialTheme.typography.labelMedium,
                color = palette.textSecondary
            )
        }
    }
}

enum class PulseNavTab(val title: String, val icon: ImageVector) {
    HEALTH("Health", Icons.Rounded.HealthAndSafety),
    CHARGING("Charging", Icons.Rounded.Bolt),
    OPTIMIZE("Optimize", Icons.Rounded.BatterySaver),
    FPS("FPS", Icons.Rounded.SportsEsports),
    CHECK("Check", Icons.Rounded.VerifiedUser)
}

/**
 * Floating Liquid Glass / Transparent Black Bottom Navigation Dock.
 * The active selection capsule & specular liquid-glass border glides smoothly across tabs with
 * organic droplet stretch physics synchronized with page transitions.
 */
@Composable
fun LiquidGlassBottomBar(
    positionProvider: () -> Float,
    selectedIndex: Int,
    onTabSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPulsePalette.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val tabs = PulseNavTab.entries
    val tabCount = tabs.size

    val dockShape = remember { RoundedCornerShape(30.dp) }
    val capsuleShape = remember { RoundedCornerShape(24.dp) }
    val dockFill = if (palette.isDark) {
        Color(0xD8080C14) // Translucent deep obsidian black glass
    } else {
        Color(0xEBFFFFFF) // Frosted translucent light glass
    }
    val dockBorderBrush = remember(palette.isDark) {
        if (palette.isDark) {
            Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.22f),
                    Color.White.copy(alpha = 0.05f)
                )
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0x330F172A),
                    Color(0x180F172A)
                )
            )
        }
    }

    val capsuleFillBrush = remember(palette.isDark) {
        if (palette.isDark) {
            Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.16f),
                    Color(0x9E020408), // Transparent black core
                    Color.White.copy(alpha = 0.06f)
                )
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0x240B1120), // Transparent smoked black top
                    Color(0x140B1120),
                    Color.White.copy(alpha = 0.65f)
                )
            )
        }
    }

    val capsuleBorderBrush = remember(palette.isDark, palette.accentEmerald, palette.accentCyan) {
        if (palette.isDark) {
            Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.58f),
                    palette.accentEmerald.copy(alpha = 0.68f),
                    palette.accentCyan.copy(alpha = 0.50f),
                    Color.White.copy(alpha = 0.24f)
                )
            )
        } else {
            Brush.linearGradient(
                colors = listOf(
                    Color(0x780F172A),
                    palette.accentEmerald.copy(alpha = 0.65f),
                    Color(0x450F172A)
                )
            )
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(68.dp),
        shape = dockShape,
        color = dockFill,
        shadowElevation = if (palette.isDark) 0.dp else 4.dp,
        border = BorderStroke(1.dp, dockBorderBrush)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp, vertical = 6.dp)
        ) {
            val slotWidth = maxWidth / tabCount
            val slotWidthPx = with(density) { slotWidth.toPx() }
            val maxTabIdx = (tabCount - 1).toFloat()

            // Sliding Liquid Glass Capsule (zero recomposition during page swipes!)
            Box(
                modifier = Modifier
                    .width(slotWidth)
                    .fillMaxHeight()
                    .offset {
                        val clamped = positionProvider().coerceIn(0f, maxTabIdx)
                        IntOffset(
                            x = (clamped * slotWidthPx).roundToInt(),
                            y = 0
                        )
                    }
                    .graphicsLayer {
                        val clamped = positionProvider().coerceIn(0f, maxTabIdx)
                        val localFrac = clamped - floor(clamped)
                        val transitWave = sin(localFrac * PI).toFloat()
                        scaleX = 1f + (0.13f * transitWave)
                        scaleY = 1f - (0.05f * transitWave)
                    }
                    .clip(capsuleShape)
                    .background(capsuleFillBrush)
                    .border(width = 1.45.dp, brush = capsuleBorderBrush, shape = capsuleShape)
            )

            // Tab Buttons Row
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEachIndexed { index, tab ->
                    val isSelected = index == selectedIndex

                    val itemTint = if (isSelected) {
                        if (palette.isDark) Color.White else Color(0xFF0B1120)
                    } else {
                        palette.textMuted
                    }

                    val iconAccent = if (isSelected) {
                        palette.accentEmerald
                    } else {
                        palette.textMuted
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(capsuleShape)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                if (selectedIndex != index) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                onTabSelected(index)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.graphicsLayer {
                                val clamped = positionProvider().coerceIn(0f, maxTabIdx)
                                val focusProgress = 1f - abs(clamped - index.toFloat()).coerceIn(0f, 1f)
                                val s = 1f + (0.09f * focusProgress)
                                scaleX = s
                                scaleY = s
                                translationY = (-1.5f * focusProgress) * density.density
                            }
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.title,
                                tint = iconAccent,
                                modifier = Modifier.size(19.dp)
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = tab.title,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 10.5.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                maxLines = 1,
                                softWrap = false,
                                color = itemTint
                            )
                        }
                    }
                }
            }
        }
    }
}

