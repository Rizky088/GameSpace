/*
 * Copyright (C) 2025 AxionOS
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
@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalAnimationApi::class, ExperimentalFoundationApi::class)

package com.ireddragonicy.gamespace.gamebar

import android.app.*
import android.content.*
import android.content.res.Configuration
import android.graphics.Point
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.os.SystemProperties
import android.graphics.Rect
import android.graphics.drawable.*
import android.net.Uri
import android.os.BatteryManager
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import com.android.settingslib.display.BrightnessUtils.*
import androidx.collection.LruCache
import androidx.core.graphics.drawable.*
import androidx.compose.*
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack

import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.painter.*
import androidx.compose.ui.hapticfeedback.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.input.pointer.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import com.ireddragonicy.gamespace.R

import com.ireddragonicy.gamespace.gamebar.brightness.*
import com.ireddragonicy.gamespace.gamebar.fps.*
import com.ireddragonicy.gamespace.gamebar.tiles.*
import com.ireddragonicy.gamespace.settings.PerAppSettingsActivity
import com.ireddragonicy.gamespace.thermal.ThermalProfiles

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.math.*
import java.text.SimpleDateFormat
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

// ── PixelOS / Material You Game Panel Color System ──
internal val PanelBackground = Color(0xFF111318)
internal val PanelSurface = Color(0xFF1A1C22)
internal val PanelRed = Color(0xFFFF5449)        // Material 3 error/performance accent
internal val PanelTextPrimary = Color(0xFFE3E2E6)
internal val PanelTextSecondary = Color(0xFFC4C6D0)
internal val PanelCardBg = Color(0xFF23262E)
internal val PanelBorder = Color.White.copy(alpha = 0.10f)

// Accent color presets (index 1-8, index 0 = Material You dynamic — default)
internal val ACCENT_PRESETS = arrayOf(
    Color(0xFF8AB4F8),  // 1: Pixel Blue
    Color(0xFF4DD0E1),  // 2: Aqua Cyan
    Color(0xFF81C995),  // 3: Sage Green
    Color(0xFFFFB74D),  // 4: Warm Amber
    Color(0xFFD0BCFF),  // 5: Material Lavender
    Color(0xFFF28B82),  // 6: Coral Red
    Color(0xFFFDE293),  // 7: Soft Gold
    Color(0xFFE2E2E6),  // 8: Neutral Light
)

// Legacy alias — used as fallback when Material You is unavailable
private val PanelCyan = ACCENT_PRESETS[0]

/** CompositionLocal for panel accent color — set once at GamePanelCard root. */
val LocalPanelAccent = compositionLocalOf { PanelCyan }

/** Resolves the panel accent color based on panelColorMode setting. */
@Composable
fun rememberPanelAccent(panelColorMode: Int): Color {
    return if (panelColorMode == 0) {
        // Material You — follow device wallpaper / system theme (PixelOS / AOSPA default)
        MaterialTheme.colorScheme.primary
    } else {
        // Preset (1-indexed into ACCENT_PRESETS)
        ACCENT_PRESETS.getOrElse(panelColorMode - 1) { ACCENT_PRESETS[0] }
    }
}

/**
 * PixelOS / AOSPA Material You Expressive design tokens for the game overlay —
 * smooth rounded geometry, calm wallpaper-tinted tonal surfaces, and subtle
 * outline hairlines matching Android 16/17 Quick Settings.
 */
object PanelTheme {
    val BaseDeep = Color(0xFF111318) // Material 3 surfaceContainerLowest
    val BaseDark = Color(0xFF1A1C22) // Material 3 surfaceContainer
    val TextPrimary = Color(0xFFE6E1E5)
    val TextDim = Color(0xFFB8BCC6)
    val Danger = Color(0xFFFF5449)
    val Warn = Color(0xFFFFB74D)
}

/**
 * PixelOS / Material You rounded container shape (replaces legacy ROG chamfer
 * cuts across every panel, chart, tab, and tile while keeping call-site API stable).
 */
fun chamferShape(bigCut: Dp = 18.dp, smallCut: Dp = 7.dp): Shape {
    val radius = when {
        bigCut >= 16.dp -> 28.dp
        bigCut >= 12.dp -> 24.dp
        bigCut >= 10.dp -> 18.dp
        bigCut >= 8.dp -> 14.dp
        else -> 10.dp
    }
    return RoundedCornerShape(radius)
}

/** Calm Material You tonal translucent backdrop for floating overlay panels. */
fun glassBrush(accent: Color): Brush = Brush.verticalGradient(
    colors = listOf(
        PanelTheme.BaseDark.copy(alpha = 0.90f).compositeOverAccent(accent, 0.06f),
        PanelTheme.BaseDeep.copy(alpha = 0.94f).compositeOverAccent(accent, 0.04f),
    )
)

private fun Color.compositeOverAccent(accent: Color, amount: Float): Color =
    Color(
        red = red + (accent.red - red) * amount,
        green = green + (accent.green - green) * amount,
        blue = blue + (accent.blue - blue) * amount,
        alpha = alpha,
    )
