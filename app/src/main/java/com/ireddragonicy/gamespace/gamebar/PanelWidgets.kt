/*
 * Copyright (C) 2026 IRedDragonICY
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.ireddragonicy.gamespace.gamebar

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

/**
 * PixelOS / Material You subtle rounded hairline border drawn cleanly over
 * the translucent overlay surface (replaces legacy ROG neon blades).
 */
@Composable
fun PanelChromeOverlay(accent: Color, modifier: Modifier = Modifier) {
    val outline = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    Canvas(modifier = modifier) {
        val strokePx = 1.dp.toPx()
        val half = strokePx / 2f
        val cornerPx = minOf(28.dp.toPx(), size.minDimension / 2f)
        val corner = androidx.compose.ui.geometry.CornerRadius(cornerPx, cornerPx)

        drawRoundRect(
            color = outline,
            topLeft = Offset(half, half),
            size = Size(size.width - strokePx, size.height - strokePx),
            cornerRadius = corner,
            style = Stroke(width = strokePx),
        )
    }
}

/** Clean Material 3 Expressive 270° rounded progress arc (no gaming tick spikes or glow). */
private fun DrawScope.drawGaugeRing(
    accent: Color,
    trackColor: Color,
    ratio: Float,
    strokePx: Float,
) {
    val inset = strokePx
    val arcSize = size.minDimension - inset * 2f
    val topLeft = Offset((size.width - arcSize) / 2f, (size.height - arcSize) / 2f)
    val sweep = ratio.coerceIn(0f, 1f) * 270f

    drawArc(
        color = trackColor,
        startAngle = 135f, sweepAngle = 270f, useCenter = false,
        topLeft = topLeft, size = Size(arcSize, arcSize),
        style = Stroke(width = strokePx, cap = StrokeCap.Round),
    )
    if (sweep > 1f) {
        drawArc(
            color = accent,
            startAngle = 135f, sweepAngle = sweep, useCenter = false,
            topLeft = topLeft, size = Size(arcSize, arcSize),
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )
    }
}

/**
 * PixelOS Material 3 Expressive telemetry mini-card — tonal surface container,
 * clean rounded arc gauge, and legible typography.
 */
@Composable
fun TelemetryCell(
    label: String,
    valueText: String,
    ratio: Float,
    accent: Color,
    detail1: String? = null,
    detail2: String? = null,
    detail2Color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val animatedRatio by animateFloatAsState(
        targetValue = ratio.coerceIn(0f, 1f),
        animationSpec = tween(350), label = "m3_cell_$label",
    )
    val bg by animateColorAsState(
        targetValue = if (selected) scheme.primaryContainer.copy(alpha = 0.85f)
        else scheme.surfaceContainerHigh.copy(alpha = 0.85f),
        animationSpec = tween(200), label = "m3_cell_bg_$label",
    )
    val titleColor = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant
    val valueColor = if (selected) scheme.onPrimaryContainer else scheme.onSurface
    val ringAccent = if (selected) scheme.onPrimaryContainer else accent
    val trackColor = if (selected) scheme.onPrimaryContainer.copy(alpha = 0.18f)
    else scheme.surfaceContainerHighest

    val cellShape = remember { androidx.compose.foundation.shape.RoundedCornerShape(18.dp) }
    val interaction = remember { MutableInteractionSource() }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .background(bg, cellShape)
            .then(
                if (onClick != null) Modifier.clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onClick,
                ) else Modifier
            )
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = titleColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(top = 4.dp).size(48.dp)) {
            Canvas(modifier = Modifier.size(48.dp)) {
                drawGaugeRing(
                    accent = ringAccent,
                    trackColor = trackColor,
                    ratio = animatedRatio,
                    strokePx = 4.dp.toPx(),
                )
            }
            Text(
                text = valueText,
                color = valueColor,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = 34.dp),
            )
        }
        detail1?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.labelSmall,
                color = titleColor,
                fontSize = 9.sp,
                maxLines = 1,
            )
        }
        detail2?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) scheme.onPrimaryContainer else detail2Color,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

// ════════════════════════════════════════════════════════════════════════
// Material 3 telemetry chart engine — shared by every graph in the overlay.
// ════════════════════════════════════════════════════════════════════════

/** Subtle Material 3 horizontal reference grid. */
fun DrawScope.drawChartFrame(accent: Color) {
    listOf(0.25f, 0.5f, 0.75f).forEach { pct ->
        val y = size.height * (1f - pct)
        drawLine(
            color = Color.White.copy(alpha = 0.06f),
            start = Offset(0f, y), end = Offset(size.width, y),
            strokeWidth = 1f,
        )
    }
    drawLine(
        color = accent.copy(alpha = 0.25f),
        start = Offset(0f, size.height - 1f),
        end = Offset(size.width, size.height - 1f),
        strokeWidth = 1.5f,
    )
}

/** Smooth bezier path through normalized [0..1] points (1 = top). */
private fun seriesPath(
    points: List<Float>,
    stepX: Float,
    height: Float,
    startX: Float,
    closed: Boolean,
): Path = Path().apply {
    val x0 = startX
    val y0 = height - points[0] * height
    if (closed) {
        moveTo(x0, height); lineTo(x0, y0)
    } else {
        moveTo(x0, y0)
    }
    for (i in 1 until points.size) {
        val cx = startX + i * stepX
        val cy = height - points[i] * height
        if (i == 1) {
            lineTo(cx, cy)
        } else {
            val px = startX + (i - 1) * stepX
            val py = height - points[i - 1] * height
            quadraticBezierTo((px + cx) / 2f, (py + cy) / 2f, cx, cy)
        }
    }
    if (closed) {
        lineTo(startX + (points.size - 1) * stepX, height)
        close()
    }
}

/**
 * Draw one data series: soft tonal fill + crisp Material 3 rounded line.
 */
fun DrawScope.drawSeries(
    points: List<Float>,
    color: Color,
    stepX: Float,
    startX: Float = 0f,
    fill: Boolean = true,
    dashed: Boolean = false,
    endDot: Boolean = true,
) {
    if (points.size < 2) return
    val h = size.height

    if (fill) {
        drawPath(
            path = seriesPath(points, stepX, h, startX, closed = true),
            brush = Brush.verticalGradient(
                colors = listOf(color.copy(alpha = 0.28f), color.copy(alpha = 0.0f)),
                startY = 0f, endY = h,
            ),
        )
    }

    val line = seriesPath(points, stepX, h, startX, closed = false)
    val effect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(8f, 5f), 0f) else null
    drawPath(
        path = line, color = color,
        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round,
            join = StrokeJoin.Round, pathEffect = effect),
    )

    if (endDot) {
        val ex = startX + (points.size - 1) * stepX
        val ey = h - points.last() * h
        drawCircle(color, radius = 2.5.dp.toPx(), center = Offset(ex, ey))
    }
}

/** Compact PixelOS Material You stat pill for chart legends. */
@Composable
fun StatChip(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val chipShape = remember { androidx.compose.foundation.shape.RoundedCornerShape(50) }
    Text(
        text = "$label $value",
        color = color,
        fontSize = 9.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier
            .background(color.copy(alpha = 0.14f), chipShape)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

/**
 * Center PixelOS Material 3 FPS card — tonal container, clean arc, calm IDLE
 * state when fps == 0, and optional Phase 2 AFME badge.
 */
@Composable
fun FpsGauge(
    fps: Int,
    maxFps: Float,
    labelText: String,
    throttled: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    afmeBadge: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val clampedMax = maxFps.takeIf { it > 0f } ?: 60f
    val isIdle = fps <= 0
    val ratio = if (isIdle) 0f else (fps / clampedMax).coerceIn(0f, 1f)
    val animatedRatio by animateFloatAsState(
        targetValue = ratio, animationSpec = tween(300), label = "m3_fps_ratio",
    )
    val ringColor by animateColorAsState(
        targetValue = when {
            isIdle -> scheme.onSurfaceVariant.copy(alpha = 0.5f)
            fps >= clampedMax * 0.7f -> accent
            fps >= clampedMax * 0.4f -> PanelTheme.Warn
            else -> scheme.error
        },
        animationSpec = tween(350), label = "m3_fps_color",
    )
    val cardBg by animateColorAsState(
        targetValue = if (selected) scheme.primaryContainer.copy(alpha = 0.85f)
        else scheme.surfaceContainerHigh.copy(alpha = 0.85f),
        animationSpec = tween(200), label = "m3_fps_bg",
    )
    val primaryTextColor = if (selected) scheme.onPrimaryContainer else scheme.onSurface
    val subTextColor = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant
    val cardShape = remember { androidx.compose.foundation.shape.RoundedCornerShape(18.dp) }
    val interaction = remember { MutableInteractionSource() }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .background(cardBg, cardShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        Text(
            text = labelText,
            style = MaterialTheme.typography.labelSmall,
            color = subTextColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(top = 4.dp).size(48.dp),
        ) {
            Canvas(modifier = Modifier.size(48.dp)) {
                drawGaugeRing(
                    accent = if (selected) scheme.onPrimaryContainer else ringColor,
                    trackColor = if (selected) scheme.onPrimaryContainer.copy(alpha = 0.18f)
                    else scheme.surfaceContainerHighest,
                    ratio = animatedRatio,
                    strokePx = 4.dp.toPx(),
                )
            }
            Text(
                text = if (isIdle) "—" else "$fps",
                color = primaryTextColor,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                lineHeight = 17.sp,
            )
        }
        val statusText = when {
            afmeBadge != null -> afmeBadge
            throttled && !isIdle -> "Throttled"
            isIdle -> "Idle"
            else -> "${clampedMax.toInt()} Hz"
        }
        val statusColor = when {
            afmeBadge != null -> accent
            throttled && !isIdle -> scheme.error
            else -> subTextColor
        }
        Text(
            text = statusText,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) scheme.onPrimaryContainer else statusColor,
            fontSize = 9.sp,
            fontWeight = if (afmeBadge != null || (throttled && !isIdle)) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
        Text(
            text = if (isIdle) "Tap graph" else "Live",
            style = MaterialTheme.typography.labelSmall,
            color = subTextColor.copy(alpha = 0.75f),
            fontSize = 9.sp,
            maxLines = 1,
        )
    }
}
