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

import com.ireddragonicy.gamespace.data.PerAppSettingStore

@Composable
fun HeaderInfoBar(
    modifier: Modifier = Modifier,
    headerExpanded: Boolean = true,
    time: String,
    fpsInteractor: FpsInteractor,
    onToggleExpand: () -> Unit,
    onEditClick: () -> Unit,
    tileRepository: TileRepository,
    currentGamePackage: String? = null,
) {
    val t = rememberTelemetry()
    val thermalProfile = rememberThermalProfile(currentGamePackage)
    val context = LocalContext.current

    val profileName = remember(thermalProfile.value) {
        val idx = thermalProfile.value
        if (idx < THERMAL_PROFILE_NAMES.size) {
            THERMAL_PROFILE_NAMES[idx]
        } else if (idx >= CUSTOM_PROFILE_BASE) {
            try {
                val json = com.ireddragonicy.gamespace.root.GameSpacePrefs.getString(
                    context,
                    THERMAL_CUSTOM_PROFILES_KEY,
                )
                if (!json.isNullOrEmpty()) {
                    val arr = org.json.JSONArray(json)
                    val ci = idx - CUSTOM_PROFILE_BASE
                    if (ci in 0 until arr.length()) {
                        arr.getJSONObject(ci).optString("name", "Custom")
                    } else "Custom"
                } else "Custom"
            } catch (_: Exception) { "Custom" }
        } else "Auto"
    }
    val profileColor = getThermalProfileColor(thermalProfile.value)

    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(
                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()
            )
            .background(
                color = scheme.surfaceContainer.copy(alpha = 0.80f),
                shape = RoundedCornerShape(22.dp)
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // ── PixelOS Status Row: Clock · Network · Battery/Bypass Pill · Edit & Settings ──
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = time,
                style = MaterialTheme.typography.titleMedium,
                color = scheme.onSurface,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            
            Spacer(modifier = Modifier.width(8.dp))
            val rxSpeed = tileRepository.rxSpeedKbps.value
            val txSpeed = tileRepository.txSpeedKbps.value
            
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .background(scheme.surfaceContainerHigh, RoundedCornerShape(10.dp))
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            ) {
                Text(
                    text = "▼${rxSpeed.toInt()}K",
                    color = scheme.primary,
                    fontSize = 7.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    lineHeight = 8.sp
                )
                Text(
                    text = "▲${txSpeed.toInt()}K",
                    color = scheme.tertiary,
                    fontSize = 7.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    lineHeight = 8.sp
                )
            }

            // FPS Stats recording indicator
            val isRecording = tileRepository.fpsStatsRecordingState.value
            if (isRecording) {
                val elapsed = tileRepository.fpsStatsElapsedSeconds.value
                val minutes = elapsed / 60
                val seconds = elapsed % 60
                val infiniteTransition = rememberInfiniteTransition(label = "rec_blink")
                val dotAlpha by infiniteTransition.animateFloat(
                    initialValue = 1f,
                    targetValue = 0.2f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(600),
                        repeatMode = RepeatMode.Reverse,
                    ),
                    label = "rec_dot",
                )
                Spacer(modifier = Modifier.width(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .background(scheme.errorContainer, RoundedCornerShape(50))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .graphicsLayer { alpha = dotAlpha }
                            .background(scheme.error, CircleShape),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "REC %02d:%02d".format(minutes, seconds),
                        color = scheme.onErrorContainer,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            // Screen Recording indicator
            val isScreenRecording = tileRepository.screenRecordingActive.value
            if (isScreenRecording) {
                val screenRecTransition = rememberInfiniteTransition(label = "screen_rec_blink")
                val screenRecDotAlpha by screenRecTransition.animateFloat(
                    initialValue = 1f,
                    targetValue = 0.15f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(700),
                        repeatMode = RepeatMode.Reverse,
                    ),
                    label = "screen_rec_dot",
                )
                Spacer(modifier = Modifier.width(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .background(scheme.errorContainer, RoundedCornerShape(50))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .graphicsLayer { alpha = screenRecDotAlpha }
                            .background(scheme.error, CircleShape),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "REC",
                        color = scheme.onErrorContainer,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            // PixelOS Battery + Bypass Charging Pill (tap to toggle Bypass Charging)
            val bypassEnabled = remember {
                mutableStateOf(
                    com.ireddragonicy.gamespace.root.GameSpacePrefs.getInt(
                        context, ThermalProfiles.KEY_BYPASS_CHARGING, 0
                    ) == 1
                )
            }

            DisposableEffect(Unit) {
                val listener: (String) -> Unit = { key ->
                    if (key == ThermalProfiles.KEY_BYPASS_CHARGING) {
                        val state = com.ireddragonicy.gamespace.root.GameSpacePrefs.getInt(
                            context, ThermalProfiles.KEY_BYPASS_CHARGING, 0
                        ) == 1
                        com.ireddragonicy.gamespace.root.GameSpacePrefs.postMain {
                            bypassEnabled.value = state
                        }
                    }
                }
                com.ireddragonicy.gamespace.root.GameSpacePrefs.addListener(listener)
                onDispose { com.ireddragonicy.gamespace.root.GameSpacePrefs.removeListener(listener) }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (bypassEnabled.value) Color(0xFFFF9800).copy(alpha = 0.22f)
                        else scheme.surfaceContainerHigh
                    )
                    .clickable {
                        val newState = !bypassEnabled.value
                        bypassEnabled.value = newState
                        com.ireddragonicy.gamespace.root.GameSpacePrefs.putInt(
                            context,
                            ThermalProfiles.KEY_BYPASS_CHARGING,
                            if (newState) 1 else 0,
                        )
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                val showBolt = t.batteryCharging || bypassEnabled.value
                if (showBolt) {
                    val boltColor = if (bypassEnabled.value) Color(0xFFFFB74D) else Color(0xFF81C995)
                    Icon(
                        painter = painterResource(R.drawable.materialsymbols_ic_bolt_rounded_filled),
                        contentDescription = if (bypassEnabled.value) "Bypass Charging" else "Charging",
                        modifier = Modifier.size(12.dp),
                        tint = boltColor,
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                }
                val batteryIcon = when {
                    t.batteryCapacity >= 90 -> painterResource(R.drawable.materialsymbols_ic_battery_android_full_rounded_filled)
                    t.batteryCapacity >= 70 -> painterResource(R.drawable.materialsymbols_ic_battery_android_4_rounded_filled)
                    t.batteryCapacity >= 50 -> painterResource(R.drawable.materialsymbols_ic_battery_android_3_rounded_filled)
                    t.batteryCapacity >= 30 -> painterResource(R.drawable.materialsymbols_ic_battery_android_2_rounded_filled)
                    t.batteryCapacity >= 10 -> painterResource(R.drawable.materialsymbols_ic_battery_android_1_rounded_filled)
                    else -> painterResource(R.drawable.materialsymbols_ic_battery_android_0_rounded_filled)
                }
                Icon(
                    painter = batteryIcon,
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                    tint = when {
                        bypassEnabled.value -> Color(0xFFFFB74D)
                        t.batteryCapacity > 20 -> LocalPanelAccent.current
                        else -> scheme.error
                    },
                )
                Spacer(modifier = Modifier.width(2.dp))
                Text(
                    text = "${t.batteryCapacity}%",
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurface,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (t.batteryPowerW != 0f) {
                    val wattText = if (t.batteryCharging)
                        "+%.1fW".format(t.batteryPowerW)
                    else
                        "-%.1fW".format(t.batteryPowerW)
                    Text(
                        text = " · $wattText",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        fontSize = 9.5.sp,
                    )
                }
                if (t.batteryTempC > 0f) {
                    val battTempColor by animateColorAsState(
                        targetValue = batteryTempColor(t.batteryTempC),
                        animationSpec = tween(500),
                        label = "batt_temp_color"
                    )
                    Text(
                        text = " %.0f°".format(t.batteryTempC),
                        style = MaterialTheme.typography.labelSmall,
                        color = battTempColor,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (bypassEnabled.value) {
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(
                        text = "BP",
                        color = Color(0xFFFFB74D),
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            // PixelOS Circular Tonal Action Buttons (Edit + Per-App Settings)
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(scheme.surfaceContainerHigh)
                    .clickable { onEditClick() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = "Edit tiles",
                    modifier = Modifier.size(15.dp),
                    tint = scheme.onSurfaceVariant,
                )
            }

            if (currentGamePackage != null) {
                Spacer(modifier = Modifier.width(5.dp))
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(scheme.surfaceContainerHigh)
                        .clickable {
                            val intent = Intent(context,
                                PerAppSettingsActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                putExtra(PerAppSettingsActivity.EXTRA_PACKAGE, currentGamePackage)
                            }
                            context.startActivity(intent)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.materialsymbols_ic_settings_rounded_filled),
                        contentDescription = "Per-app settings",
                        modifier = Modifier.size(15.dp),
                        tint = scheme.onSurfaceVariant,
                    )
                }
            }
        }

        // ── PixelOS Material 3 Expressive 3-Card Telemetry Row (CPU · FPS · GPU) ──
        val realHistory by fpsInteractor.realFpsHistory.collectAsState(initial = emptyList())
        val currentFps = realHistory.lastOrNull()?.toInt() ?: 0
        val isAfme by fpsInteractor.isAfmeActive.collectAsState()
        val afmeMult by fpsInteractor.afmeMultiplier.collectAsState()

        var selectedMetric by remember { mutableStateOf<String?>(null) }
        val selectMetric: (String?) -> Unit = { selectedMetric = it }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val cpuTColor by animateColorAsState(heatColor(t.cpuHeat), tween(500), "cpu_tc")
            TelemetryCell(
                label = "CPU",
                valueText = "${t.cpuUsageTotal}%",
                ratio = t.cpuUsageTotal / 100f,
                accent = LocalPanelAccent.current,
                detail1 = run {
                    val k = t.cpuFreqMaxKhz
                    if (k >= 1_000_000) "%.1f GHz".format(k / 1_000_000.0) else "${k / 1000} MHz"
                },
                detail2 = "%.1f°C".format(t.cpuTempC),
                detail2Color = cpuTColor,
                selected = selectedMetric == "cpu",
                onClick = { selectMetric(if (selectedMetric == "cpu") null else "cpu") },
                modifier = Modifier.weight(1f),
            )
            val maxFps by fpsInteractor.dynamicMaxFps.collectAsState()
            val thermalReduced = t.thermalHeadroomReduced
            FpsGauge(
                fps = currentFps,
                maxFps = maxFps,
                labelText = if (selectedMetric == "frametime") "FT" else "FPS",
                throttled = thermalReduced && currentFps > 0 && currentFps < maxFps * 0.85f,
                accent = LocalPanelAccent.current,
                selected = selectedMetric == "fps" || selectedMetric == "frametime",
                afmeBadge = if (isAfme && afmeMult >= 2) "AFME ${afmeMult}×" else null,
                onClick = {
                    selectMetric(when (selectedMetric) {
                        null -> "fps"; "fps" -> "frametime"; "frametime" -> null; else -> "fps"
                    })
                },
                modifier = Modifier.weight(1f),
            )
            val gpuTColor by animateColorAsState(heatColor(t.gpuHeat), tween(500), "gpu_tc")
            TelemetryCell(
                label = "GPU",
                valueText = "${t.gpuUsage}%",
                ratio = t.gpuUsage / 100f,
                accent = LocalPanelAccent.current,
                detail1 = "${t.gpuFreqMhz} MHz",
                detail2 = "%.1f°C".format(t.gpuTempC),
                detail2Color = gpuTColor,
                selected = selectedMetric == "gpu",
                onClick = { selectMetric(if (selectedMetric == "gpu") null else "gpu") },
                modifier = Modifier.weight(1f),
            )
        }

        // ── Material 3 Expressive Rounded RAM Bar ──
        val accentColor = LocalPanelAccent.current
        val ramRatio by animateFloatAsState(
            targetValue = t.ramPct / 100f,
            animationSpec = tween(400), label = "ram_bar",
        )
        val ramBarColor by animateColorAsState(
            targetValue = when {
                t.ramPct > 90f -> scheme.error
                t.ramPct > 75f -> Color(0xFFFFB74D)
                else -> accentColor
            },
            animationSpec = tween(400), label = "ram_color",
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.materialsymbols_ic_memory_rounded_filled),
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = ramBarColor,
            )
            Box(
                modifier = Modifier.weight(1f).height(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(scheme.surfaceContainerHighest),
            ) {
                Box(
                    modifier = Modifier.fillMaxHeight()
                        .fillMaxWidth(ramRatio.coerceIn(0f, 1f))
                        .clip(RoundedCornerShape(50))
                        .background(ramBarColor),
                )
            }
            Text(
                text = if (t.swapTotalGb > 0.1f)
                    "%.1f/%.0fG · Swap %.1fG".format(
                        t.ramUsedGb, t.ramTotalGb, t.swapUsedGb,
                    )
                else "%.1f/%.0f GB".format(t.ramUsedGb, t.ramTotalGb),
                color = scheme.onSurfaceVariant,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        // ── PixelOS Controls Row: Profile · Display · Monitors · Tuner ──
        val thermalProfile = rememberThermalProfile(currentGamePackage)
        val profiles = rememberThermalProfiles()
        val gamingProfileIndices = setOf(0, 2, 3, 4, 5, 6, 7, 16)
        val relevantProfiles = profiles.filter { it.isCustom || it.index in gamingProfileIndices }
        val currentProfileName = relevantProfiles.find { it.index == thermalProfile.value }?.name ?: "Auto"

        val store = remember { PerAppSettingStore(context) }
        val displayMode = remember(currentGamePackage) {
            mutableIntStateOf(currentGamePackage?.let { store.displayStyle(it) } ?: 0)
        }
        val currentDisplayLabel = colorModes.find { it.id == displayMode.value }?.label ?: "Original"
        val currentDisplayIcon = colorModes.find { it.id == displayMode.value }?.iconRes ?: R.drawable.materialsymbols_ic_circle_rounded_filled

        var thermalExpanded by remember { mutableStateOf(false) }
        var displayExpanded by remember { mutableStateOf(false) }
        val haptic = LocalHapticFeedback.current

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left: Thermal Profile PixelOS pill
            Box(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(scheme.surfaceContainerHigh)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            thermalExpanded = true
                        }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = getProfileIcon(thermalProfile.value, currentProfileName),
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = LocalPanelAccent.current,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = currentProfileName,
                        color = scheme.onSurface,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        painter = painterResource(R.drawable.materialsymbols_ic_chevron_right_rounded_filled),
                        contentDescription = null,
                        modifier = Modifier.size(12.dp)
                            .graphicsLayer { rotationZ = if (thermalExpanded) -90f else 90f },
                        tint = scheme.onSurfaceVariant,
                    )
                }

                DropdownMenu(
                    expanded = thermalExpanded,
                    onDismissRequest = { thermalExpanded = false },
                    modifier = Modifier.width(156.dp),
                    shape = RoundedCornerShape(20.dp),
                    containerColor = scheme.surfaceContainerHigh
                ) {
                    relevantProfiles.forEach { entry ->
                        val isSelected = entry.index == thermalProfile.value
                        DropdownMenuItem(
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = getProfileIcon(entry.index, entry.name),
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = if (isSelected) scheme.onPrimaryContainer else LocalPanelAccent.current,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = entry.name,
                                        color = if (isSelected) scheme.onPrimaryContainer else scheme.onSurface,
                                        fontSize = 12.sp,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                }
                            },
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                thermalProfile.value = entry.index
                                currentGamePackage?.let { pkg ->
                                    store.setThermalProfile(pkg, entry.index)
                                }
                                thermalExpanded = false
                            },
                            modifier = Modifier
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                .background(
                                    if (isSelected) scheme.primaryContainer else Color.Transparent,
                                    RoundedCornerShape(12.dp)
                                )
                                .height(36.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                        )
                    }
                }
            }

            // Right: Display Style PixelOS pill
            Box(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(scheme.surfaceContainerHigh)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            displayExpanded = true
                        }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(currentDisplayIcon),
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = LocalPanelAccent.current,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = currentDisplayLabel,
                        color = scheme.onSurface,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        painter = painterResource(R.drawable.materialsymbols_ic_chevron_right_rounded_filled),
                        contentDescription = null,
                        modifier = Modifier.size(12.dp)
                            .graphicsLayer { rotationZ = if (displayExpanded) -90f else 90f },
                        tint = scheme.onSurfaceVariant,
                    )
                }

                DropdownMenu(
                    expanded = displayExpanded,
                    onDismissRequest = { displayExpanded = false },
                    modifier = Modifier.width(156.dp),
                    shape = RoundedCornerShape(20.dp),
                    containerColor = scheme.surfaceContainerHigh
                ) {
                    colorModes.forEach { mode ->
                        val isSelected = displayMode.value == mode.id
                        DropdownMenuItem(
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        painter = painterResource(mode.iconRes),
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = if (isSelected) scheme.onPrimaryContainer else LocalPanelAccent.current,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = mode.label,
                                        color = if (isSelected) scheme.onPrimaryContainer else scheme.onSurface,
                                        fontSize = 12.sp,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                }
                            },
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                displayMode.value = mode.id
                                currentGamePackage?.let { pkg ->
                                    store.setDisplayStyle(pkg, mode.id)
                                }
                                displayExpanded = false
                            },
                            modifier = Modifier
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                .background(
                                    if (isSelected) scheme.primaryContainer else Color.Transparent,
                                    RoundedCornerShape(12.dp)
                                )
                                .height(36.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                        )
                    }
                }
            }

            // Monitors Dropdown (36dp circular tonal pill)
            var monitorExpanded by remember { mutableStateOf(false) }
            val monSettings = tileRepository.monitorSettings
            val monOverlay = tileRepository.monitorOverlayManager

            Box(modifier = Modifier.wrapContentWidth()) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(scheme.surfaceContainerHigh)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            monitorExpanded = true
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_fps),
                        contentDescription = "Monitors",
                        tint = LocalPanelAccent.current,
                        modifier = Modifier.size(18.dp),
                    )
                }

                if (monSettings != null && monOverlay != null) {
                    DropdownMenu(
                        expanded = monitorExpanded,
                        onDismissRequest = { monitorExpanded = false },
                        modifier = Modifier.width(184.dp),
                        shape = RoundedCornerShape(20.dp),
                        containerColor = scheme.surfaceContainerHigh
                    ) {
                        // Ghost Mode
                        DropdownMenuItem(
                            text = { Text("Ghost Mode", color = PanelTextPrimary, fontSize = 10.sp) },
                            trailingIcon = {
                                Switch(
                                    checked = monSettings.isPinned,
                                    onCheckedChange = { 
                                        monSettings.isPinned = it
                                        monOverlay.updateWindowParams()
                                        tileRepository.bringSidebarToFront?.invoke()
                                    },
                                    modifier = Modifier.scale(0.5f)
                                )
                            },
                            onClick = { 
                                monSettings.isPinned = !monSettings.isPinned
                                monOverlay.updateWindowParams()
                                tileRepository.bringSidebarToFront?.invoke()
                            },
                            modifier = Modifier.height(28.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                        )
                        HorizontalDivider(color = PanelBorder, thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 8.dp))
                        
                        // Classical Monitor
                        DropdownMenuItem(
                            text = { Text("Classical Monitor", color = PanelTextPrimary, fontSize = 10.sp) },
                            trailingIcon = {
                                Switch(
                                    checked = monSettings.isClassicalMonitorEnabled,
                                    onCheckedChange = { 
                                        monSettings.isClassicalMonitorEnabled = it
                                        monOverlay.updateWindowParams() 
                                        tileRepository.bringSidebarToFront?.invoke()
                                    },
                                    modifier = Modifier.scale(0.5f)
                                )
                            },
                            onClick = { 
                                val it = !monSettings.isClassicalMonitorEnabled
                                monSettings.isClassicalMonitorEnabled = it
                                monOverlay.updateWindowParams() 
                                tileRepository.bringSidebarToFront?.invoke()
                            },
                            modifier = Modifier.height(28.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                        )
                        // Mini Monitor
                        DropdownMenuItem(
                            text = { Text("Mini Monitor", color = PanelTextPrimary, fontSize = 10.sp) },
                            trailingIcon = {
                                Switch(
                                    checked = monSettings.isMiniMonitorEnabled,
                                    onCheckedChange = { 
                                        monSettings.isMiniMonitorEnabled = it
                                        monOverlay.updateWindowParams() 
                                        tileRepository.bringSidebarToFront?.invoke()
                                    },
                                    modifier = Modifier.scale(0.5f)
                                )
                            },
                            onClick = { 
                                val it = !monSettings.isMiniMonitorEnabled
                                monSettings.isMiniMonitorEnabled = it
                                monOverlay.updateWindowParams() 
                                tileRepository.bringSidebarToFront?.invoke()
                            },
                            modifier = Modifier.height(28.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                        )
                        // Processes Monitor
                        DropdownMenuItem(
                            text = { Text("Processes", color = PanelTextPrimary, fontSize = 10.sp) },
                            trailingIcon = {
                                Switch(
                                    checked = monSettings.isProcessesMonitorEnabled,
                                    onCheckedChange = { 
                                        monSettings.isProcessesMonitorEnabled = it
                                        monOverlay.updateWindowParams()
                                        tileRepository.bringSidebarToFront?.invoke()
                                    },
                                    modifier = Modifier.scale(0.5f)
                                )
                            },
                            onClick = { 
                                monSettings.isProcessesMonitorEnabled = !monSettings.isProcessesMonitorEnabled
                                monOverlay.updateWindowParams()
                                tileRepository.bringSidebarToFront?.invoke()
                            },
                            modifier = Modifier.height(28.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                        )
                        // Temp Monitor
                        DropdownMenuItem(
                            text = { Text("Temperature", color = PanelTextPrimary, fontSize = 10.sp) },
                            trailingIcon = {
                                Switch(
                                    checked = monSettings.isTempMonitorEnabled,
                                    onCheckedChange = { 
                                        monSettings.isTempMonitorEnabled = it
                                        monOverlay.updateWindowParams()
                                        tileRepository.bringSidebarToFront?.invoke()
                                    },
                                    modifier = Modifier.scale(0.5f)
                                )
                            },
                            onClick = { 
                                monSettings.isTempMonitorEnabled = !monSettings.isTempMonitorEnabled
                                monOverlay.updateWindowParams()
                                tileRepository.bringSidebarToFront?.invoke()
                            },
                            modifier = Modifier.height(28.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                        )
                    }
                }
            }

            // ── Tuner entry pill (icon only) ──
            Box(modifier = Modifier.wrapContentWidth()) {
                TunerEntryRow(
                    onOpen = { tileRepository.showPerfTuner.value = true },
                )
            }
        }

        // ── Expanded: Per-metric graphs (tap CPU/GPU/FPS to show) ──
        AnimatedVisibility(
            visible = selectedMetric != null,
            enter = fadeIn(
                animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()
            ) + expandVertically(
                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()
            ),
            exit = fadeOut(
                animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()
            ) + shrinkVertically(
                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()
            )
        ) {
            Column {
                Spacer(modifier = Modifier.height(8.dp))
                when (selectedMetric) {
                    "cpu" -> CpuClusterGraph()
                    "gpu" -> GpuLoadGraph(
                        gpuUsage = t.gpuUsage,
                        gpuFreqMhz = t.gpuFreqMhz,
                        gpuTempC = t.gpuTempC,
                        gpuHeat = t.gpuHeat,
                        history = t.gpuUsageHistory,
                    )
                    "fps" -> {
                        FpsGraph(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            interactor = fpsInteractor
                        )
                    }
                    "frametime" -> {
                        FrametimeGraph(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            interactor = fpsInteractor
                        )
                    }
                }
            }
        }
    }
}





@Composable
fun rememberCurrentTime(): String {
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val timeState = remember { mutableStateOf(timeFormat.format(Date())) }

    DisposableEffect(Unit) {
        val job = Job()
        val scope = CoroutineScope(Dispatchers.Main.immediate + job)

        scope.launch {
            while (isActive) {
                val now = Date()
                val newTime = timeFormat.format(now)
                if (newTime != timeState.value) {
                    timeState.value = newTime
                }
                val millisUntilNextMinute = 60000L - (now.time % 60000L)
                delay(millisUntilNextMinute)
            }
        }

        onDispose {
            job.cancel()
        }
    }

    return timeState.value
}


// ══════════════════════════════════════════════════════════════════
// Feature: Game Session Timer
// ══════════════════════════════════════════════════════════════════

/** Tracks elapsed session time from a persistent start time (set by SessionService). */
@Composable
fun rememberSessionTimer(startTimeMs: Long): String {
    var elapsed by remember { mutableStateOf(0L) }

    LaunchedEffect(startTimeMs) {
        if (startTimeMs <= 0L) return@LaunchedEffect
        while (true) {
            elapsed = SystemClock.elapsedRealtime() - startTimeMs
            kotlinx.coroutines.delay(1000L)
        }
    }

    return remember(elapsed) {
        if (startTimeMs <= 0L) return@remember "00:00"
        val totalSec = elapsed / 1000
        val hours = totalSec / 3600
        val mins = (totalSec % 3600) / 60
        val secs = totalSec % 60
        if (hours > 0) "%d:%02d:%02d".format(hours, mins, secs)
        else "%02d:%02d".format(mins, secs)
    }
}
