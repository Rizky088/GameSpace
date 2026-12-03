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

// Removed duplicate SettingsTab and SettingsTabRow

@Composable
fun TileEditPanel(
    tileRepository: TileRepository,
    onClose: () -> Unit
) {
    val allTiles = remember { tileRepository.allAvailableTiles }
    val haptic = LocalHapticFeedback.current

    val quickToggleList = remember {
        tileRepository.quickToggles.map { DragTileData(it.id, it.label, it.icon, DragZone.Quick) }.toMutableStateList()
    }
    val toolTileList = remember {
        tileRepository.toolTiles.map { DragTileData(it.id, it.label, it.icon, DragZone.Tool) }.toMutableStateList()
    }
    val availableList = remember {
        val assignedIds = quickToggleList.map { it.id }.toSet() + toolTileList.map { it.id }.toSet()
        allTiles.filter { it.id !in assignedIds }
            .map { DragTileData(it.id, it.label, it.icon, DragZone.None) }
            .toMutableStateList()
    }

    val saveAll = {
        tileRepository.updateQuickToggles(quickToggleList.map { it.id })
        tileRepository.updateTileSelection(toolTileList.map { it.id })
    }

    val removeFromQuick: (DragTileData) -> Unit = { tile ->
        if (quickToggleList.remove(tile)) {
            if (availableList.none { it.id == tile.id }) {
                availableList.add(0, tile.copy(sourceZone = DragZone.None))
            }
            saveAll()
        }
    }

    val removeFromTool: (DragTileData) -> Unit = { tile ->
        if (toolTileList.remove(tile)) {
            if (availableList.none { it.id == tile.id }) {
                availableList.add(0, tile.copy(sourceZone = DragZone.None))
            }
            saveAll()
        }
    }

    val addFromAvailable: (DragTileData) -> Unit = { tile ->
        if (availableList.remove(tile)) {
            toolTileList.add(tile.copy(sourceZone = DragZone.Tool))
            saveAll()
        }
    }

    val dragDropState = remember {
        UnifiedDragDropState { sourceId, targetZone, targetIndex ->
            val sourceInQuick = quickToggleList.firstOrNull { it.id == sourceId }
            val sourceInTool = toolTileList.firstOrNull { it.id == sourceId }
            val sourceInAvailable = availableList.firstOrNull { it.id == sourceId }
            val tile = sourceInQuick ?: sourceInTool ?: sourceInAvailable ?: return@UnifiedDragDropState

            if (sourceInQuick != null) quickToggleList.remove(sourceInQuick)
            if (sourceInTool != null) toolTileList.remove(sourceInTool)
            if (sourceInAvailable != null) availableList.remove(sourceInAvailable)

            if (targetZone == DragZone.Quick) {
                quickToggleList.add(targetIndex.coerceIn(0, quickToggleList.size), tile.copy(sourceZone = DragZone.Quick))
            } else if (targetZone == DragZone.Tool) {
                toolTileList.add(targetIndex.coerceIn(0, toolTileList.size), tile.copy(sourceZone = DragZone.Tool))
            } else if (targetZone == DragZone.None) {
                availableList.add(targetIndex.coerceIn(0, availableList.size), tile.copy(sourceZone = DragZone.None))
            }

            saveAll()
        }
    }

    var boxWindowPosition by remember { mutableStateOf(Offset.Zero) }
    val localMaxHeight = (LocalConfiguration.current.screenHeightDp - 64).dp
    var selectedTab by remember { mutableStateOf(SettingsTab.GENERAL) }
    val accent = LocalPanelAccent.current
    val scheme = MaterialTheme.colorScheme

    Box(modifier = Modifier.fillMaxWidth().onGloballyPositioned { boxWindowPosition = it.positionInWindow() }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = localMaxHeight)
                .padding(top = 6.dp, start = 12.dp, end = 12.dp, bottom = 12.dp)
        ) {
            // PixelOS-style header with back, title, and Reset button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = PanelTheme.TextPrimary,
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onClose),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Settings",
                    color = PanelTheme.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (selectedTab == SettingsTab.GENERAL) {
                    Text(
                        text = "Reset",
                        color = accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(accent.copy(alpha = 0.14f))
                            .clickable {
                                tileRepository.resetTilesToDefaults()
                                quickToggleList.clear()
                                quickToggleList.addAll(
                                    tileRepository.quickToggles.map { DragTileData(it.id, it.label, it.icon, DragZone.Quick) }
                                )
                                toolTileList.clear()
                                toolTileList.addAll(
                                    tileRepository.toolTiles.map { DragTileData(it.id, it.label, it.icon, DragZone.Tool) }
                                )
                                availableList.clear()
                                val assigned = quickToggleList.map { it.id }.toSet() + toolTileList.map { it.id }.toSet()
                                availableList.addAll(
                                    allTiles.filter { it.id !in assigned }
                                        .map { DragTileData(it.id, it.label, it.icon, DragZone.None) }
                                )
                            }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
            
            Spacer(modifier = Modifier.height(8.dp))

            SettingsTabRow(
                selected = selectedTab,
                accent = accent,
                onSelect = { selectedTab = it },
            )
            
            Spacer(modifier = Modifier.height(10.dp))

            when (selectedTab) {
                SettingsTab.GENERAL -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                    ) {

                // ── Panel Options ──
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(scheme.surfaceContainerHigh.copy(alpha = 0.65f), RoundedCornerShape(20.dp))
                        .padding(14.dp)
                ) {
                    Text(
                        text = stringResource(R.string.panel_options), 
                        style = MaterialTheme.typography.titleSmall,
                        color = PanelTheme.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    
                    // Theme Color Selection
                    Text(
                        text = stringResource(R.string.panel_color_title),
                        style = MaterialTheme.typography.labelMedium,
                        color = PanelTheme.TextDim,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp).horizontalScroll(rememberScrollState())
                    ) {
                        // 0 = Material You
                        val isMSelected = tileRepository.panelColorMode.intValue == 0
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(scheme.primary)
                                .border(
                                    width = if (isMSelected) 2.dp else 0.dp,
                                    color = if (isMSelected) Color.White else Color.Transparent,
                                    shape = CircleShape
                                )
                                .clickable { tileRepository.setPanelColorMode(0) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text("M", color = scheme.onPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        
                        // 1-8 = Presets
                        ACCENT_PRESETS.forEachIndexed { index, color ->
                            val modeValue = index + 1
                            val isSelected = tileRepository.panelColorMode.intValue == modeValue
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(color)
                                    .border(
                                        width = if (isSelected) 2.dp else 0.dp,
                                        color = if (isSelected) Color.White else Color.Transparent,
                                        shape = CircleShape
                                    )
                                    .clickable { tileRepository.setPanelColorMode(modeValue) }
                            )
                        }
                    }

                    SettingToggleRow(
                        title = stringResource(R.string.brightness_slider),
                        checked = tileRepository.isBrightnessVisible.value,
                        onCheckedChange = { tileRepository.setBrightnessEnabled(it) }
                    )

                    SettingToggleRow(
                        title = stringResource(R.string.fps_graph),
                        checked = tileRepository.isFpsGraphVisible.value,
                        onCheckedChange = { tileRepository.setFpsGraphEnabled(it) }
                    )

                    SettingToggleRow(
                        title = "Music Player",
                        checked = tileRepository.isMediaPlayerVisible.value,
                        onCheckedChange = { tileRepository.setMediaPlayerEnabled(it) }
                    )

                    SettingToggleRow(
                        title = "Glassmorphism Blur",
                        checked = tileRepository.isBlurEnabled.value,
                        onCheckedChange = { tileRepository.setBlurEnabled(it) }
                    )

                    if (tileRepository.isBlurEnabled.value) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Radius", color = PanelTheme.TextDim, fontSize = 13.sp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Slider(
                                value = tileRepository.blurRadius.value.toFloat(),
                                onValueChange = { tileRepository.setBlurRadius(it.toInt()) },
                                valueRange = 10f..100f,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("${tileRepository.blurRadius.value}", color = PanelTheme.TextDim, fontSize = 12.sp)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // ═══════════════════════════════════════════════════════
                // ZONE 1: Quick Toggles (tap to remove, hold & drag to reorder)
                // ═══════════════════════════════════════════════════════
                Text(
                    stringResource(R.string.quick_toggles_section),
                    style = MaterialTheme.typography.titleSmall,
                    color = accent,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Tap a tile to remove · hold & drag to reorder",
                    style = MaterialTheme.typography.labelSmall,
                    color = PanelTheme.TextDim,
                )

                Spacer(modifier = Modifier.height(8.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { dragDropState.quickZoneRect = it.boundsInWindow() }
                        .background(
                            scheme.surfaceContainerHigh.copy(alpha = 0.5f),
                            RoundedCornerShape(18.dp)
                        )
                        .padding(10.dp)
                ) {
                    if (quickToggleList.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                stringResource(R.string.no_quick_toggles),
                                style = MaterialTheme.typography.bodySmall,
                                color = PanelTheme.TextDim,
                            )
                        }
                    } else {
                        DraggableGrid(
                            columns = 2,
                            horizontalSpacing = 8,
                            verticalSpacing = 8,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            quickToggleList.forEachIndexed { index, tile ->
                                key(tile.id) {
                                    val isMoving = dragDropState.isMoving(tile.id)
                                    Box(
                                        modifier = Modifier
                                            .graphicsLayer { if (isMoving) alpha = 0f }
                                            .onGloballyPositioned { layoutCoordinates ->
                                                if (!isMoving) {
                                                    dragDropState.updateItemPosition(
                                                        zone = DragZone.Quick,
                                                        id = tile.id,
                                                        index = index,
                                                        offset = layoutCoordinates.positionInWindow().round(),
                                                        size = layoutCoordinates.size
                                                    )
                                                }
                                            }
                                            .dragAndDropTile(
                                                tileId = tile.id,
                                                label = tile.label,
                                                icon = tile.icon,
                                                zone = DragZone.Quick,
                                                dragDropState = dragDropState
                                            )
                                            .clickable {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                removeFromQuick(tile)
                                            }
                                    ) {
                                        EditorGameTile(
                                            label = tile.label,
                                            icon = tile.icon,
                                            isAdded = true,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // ═══════════════════════════════════════════════════════
                // ZONE 2: Tool Grid (tap to remove, hold & drag to reorder)
                // ═══════════════════════════════════════════════════════
                Text(
                    stringResource(R.string.tool_grid_section),
                    style = MaterialTheme.typography.titleSmall,
                    color = accent,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Tap a tile to remove · hold & drag to move",
                    style = MaterialTheme.typography.labelSmall,
                    color = PanelTheme.TextDim,
                )

                Spacer(modifier = Modifier.height(8.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { dragDropState.toolZoneRect = it.boundsInWindow() }
                        .background(
                            scheme.surfaceContainerHigh.copy(alpha = 0.5f),
                            RoundedCornerShape(18.dp)
                        )
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (toolTileList.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(64.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                stringResource(R.string.no_tool_tiles),
                                style = MaterialTheme.typography.bodySmall,
                                color = PanelTheme.TextDim,
                            )
                        }
                    } else {
                        DraggableGrid(
                            columns = 2,
                            horizontalSpacing = 8,
                            verticalSpacing = 8,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            toolTileList.forEachIndexed { idx, tile ->
                                val globalIndex = idx
                                key(tile.id) {
                                    val isMoving = dragDropState.isMoving(tile.id)
                                    Box(
                                        modifier = Modifier
                                            .wrapContentHeight()
                                            .graphicsLayer { if (isMoving) alpha = 0f }
                                            .onGloballyPositioned { layoutCoordinates ->
                                                if (!isMoving) {
                                                    dragDropState.updateItemPosition(
                                                        zone = DragZone.Tool,
                                                        id = tile.id,
                                                        index = globalIndex,
                                                        offset = layoutCoordinates.positionInWindow().round(),
                                                        size = layoutCoordinates.size
                                                    )
                                                }
                                            }
                                            .dragAndDropTile(
                                                tileId = tile.id,
                                                label = tile.label,
                                                icon = tile.icon,
                                                zone = DragZone.Tool,
                                                dragDropState = dragDropState
                                            )
                                            .clickable {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                removeFromTool(tile)
                                            }
                                    ) {
                                        EditorGameTile(
                                            label = tile.label,
                                            icon = tile.icon,
                                            isAdded = true,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // ═══════════════════════════════════════════════════════
                // ZONE 3: Available Tiles (tap to add back)
                // ═══════════════════════════════════════════════════════
                Text(
                    stringResource(R.string.available_tiles),
                    style = MaterialTheme.typography.titleSmall,
                    color = accent,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Tap a tile to add to Tool Grid",
                    style = MaterialTheme.typography.labelSmall,
                    color = PanelTheme.TextDim,
                )

                Spacer(modifier = Modifier.height(8.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { dragDropState.availableZoneRect = it.boundsInWindow() }
                        .background(
                            scheme.surfaceContainer.copy(alpha = 0.45f),
                            RoundedCornerShape(18.dp)
                        )
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (availableList.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(64.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                stringResource(R.string.all_tiles_added),
                                style = MaterialTheme.typography.bodySmall,
                                color = PanelTheme.TextDim,
                            )
                        }
                    } else {
                        DraggableGrid(
                            columns = 2,
                            horizontalSpacing = 8,
                            verticalSpacing = 8,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            availableList.forEachIndexed { index, tile ->
                                key(tile.id) {
                                    val isMoving = dragDropState.isMoving(tile.id)
                                    Box(
                                        modifier = Modifier
                                            .wrapContentHeight()
                                            .graphicsLayer { if (isMoving) alpha = 0f }
                                            .onGloballyPositioned { layoutCoordinates ->
                                                if (!isMoving) {
                                                    dragDropState.updateItemPosition(
                                                        zone = DragZone.None,
                                                        id = tile.id,
                                                        index = index,
                                                        offset = layoutCoordinates.positionInWindow().round(),
                                                        size = layoutCoordinates.size
                                                    )
                                                }
                                            }
                                            .dragAndDropTile(
                                                tileId = tile.id,
                                                label = tile.label,
                                                icon = tile.icon,
                                                zone = DragZone.None,
                                                dragDropState = dragDropState
                                            )
                                            .clickable {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                addFromAvailable(tile)
                                            }
                                    ) {
                                        EditorGameTile(
                                            label = tile.label,
                                            icon = tile.icon,
                                            isAdded = false,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                } // End scrollable column
                } // End GENERAL
                SettingsTab.MONITORS -> {
                    MonitorsTab(tileRepository)
                }
            }
        }
        
        // Floating drag overlay for the editor panel
        if (dragDropState.draggedTile != null) {
            val dragged = dragDropState.draggedTile!!
            val offset = dragDropState.dragPosition - dragDropState.grabOffset - boxWindowPosition
            Box(
                modifier = Modifier
                    .width(156.dp)
                    .offset { IntOffset(offset.x.roundToInt(), offset.y.roundToInt()) }
                    .zIndex(100f)
                    .graphicsLayer {
                        scaleX = 1.06f
                        scaleY = 1.06f
                        shadowElevation = 12.dp.toPx()
                    }
            ) {
                EditorGameTile(
                    label = dragged.label,
                    icon = dragged.icon,
                    isAdded = true
                )
            }
        }
    }
}


@Composable
fun EditorGameTile(
    label: String,
    icon: Int,
    isAdded: Boolean
) {
    val scheme = MaterialTheme.colorScheme
    val bgColor = if (isAdded) LocalPanelAccent.current else scheme.surfaceContainerHighest.copy(alpha = 0.85f)
    val fgColor = if (isAdded) scheme.onPrimary else PanelTheme.TextPrimary
    
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .clip(RoundedCornerShape(50))
            .background(bgColor)
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                painter = painterResource(icon),
                contentDescription = label,
                tint = fgColor,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = label,
                color = fgColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (isAdded) Icons.Rounded.Close else Icons.Rounded.Add,
                contentDescription = if (isAdded) "Remove" else "Add",
                tint = fgColor.copy(alpha = 0.85f),
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
fun MonitorsTab(tileRepository: TileRepository) {
    val settings = tileRepository.monitorSettings
    if (settings == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Monitor service unavailable", color = PanelTheme.TextDim, fontSize = 12.sp)
        }
        return
    }
    val scheme = MaterialTheme.colorScheme
    val refreshOverlays = { tileRepository.monitorOverlayManager?.updateWindowParams() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
    ) {
        Text("Active Overlays", style = MaterialTheme.typography.labelMedium, color = LocalPanelAccent.current, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Column(modifier = Modifier.background(scheme.surfaceContainerHigh.copy(alpha = 0.65f), RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 6.dp)) {
            SettingToggleRow("Classical Monitor", settings.isClassicalMonitorEnabled, onCheckedChange = {
                settings.isClassicalMonitorEnabled = it; refreshOverlays()
            })
            SettingToggleRow("Mini Pill Monitor", settings.isMiniMonitorEnabled, onCheckedChange = {
                settings.isMiniMonitorEnabled = it; refreshOverlays()
            })
            SettingToggleRow("Temperature Monitor", settings.isTempMonitorEnabled, onCheckedChange = {
                settings.isTempMonitorEnabled = it; refreshOverlays()
            })
            SettingToggleRow("Processes Monitor", settings.isProcessesMonitorEnabled, onCheckedChange = {
                settings.isProcessesMonitorEnabled = it; refreshOverlays()
            })
            SettingToggleRow("Lock Position (Touch-Through)", settings.isPinned, onCheckedChange = {
                settings.isPinned = it; refreshOverlays()
            })
        }

        Spacer(Modifier.height(14.dp))

        Text("Classical Monitor Fields", style = MaterialTheme.typography.labelMedium, color = LocalPanelAccent.current, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Column(modifier = Modifier.background(scheme.surfaceContainerHigh.copy(alpha = 0.65f), RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 6.dp)) {
            SettingToggleRow("Show CPU", settings.classicalShowCpu, onCheckedChange = { settings.classicalShowCpu = it })
            SettingToggleRow("Show GPU", settings.classicalShowGpu, onCheckedChange = { settings.classicalShowGpu = it })
            SettingToggleRow("Show RAM", settings.classicalShowRam, onCheckedChange = { settings.classicalShowRam = it })
            SettingToggleRow("Show FPS", settings.classicalShowFps, onCheckedChange = { settings.classicalShowFps = it })
            SettingToggleRow("Show Temperature & Power", settings.classicalShowTemp, onCheckedChange = { settings.classicalShowTemp = it })
        }

        Spacer(Modifier.height(14.dp))
        
        Text("Mini Monitor Fields", style = MaterialTheme.typography.labelMedium, color = LocalPanelAccent.current, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Column(modifier = Modifier.background(scheme.surfaceContainerHigh.copy(alpha = 0.65f), RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 6.dp)) {
            SettingToggleRow("Show CPU", settings.miniShowCpu, onCheckedChange = { settings.miniShowCpu = it })
            SettingToggleRow("Show GPU", settings.miniShowGpu, onCheckedChange = { settings.miniShowGpu = it })
            SettingToggleRow("Show Battery/FPS", settings.miniShowFps, onCheckedChange = { settings.miniShowFps = it })
            SettingToggleRow("Show Temperature", settings.miniShowRam, onCheckedChange = { settings.miniShowRam = it })
        }

        Spacer(Modifier.height(14.dp))
        
        Text("Temperature Monitor Fields", style = MaterialTheme.typography.labelMedium, color = LocalPanelAccent.current, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Column(modifier = Modifier.background(scheme.surfaceContainerHigh.copy(alpha = 0.65f), RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 6.dp)) {
            SettingToggleRow("Show CPU Temperature", settings.tempShowCpu, onCheckedChange = { settings.tempShowCpu = it })
            SettingToggleRow("Show GPU Temperature", settings.tempShowGpu, onCheckedChange = { settings.tempShowGpu = it })
            SettingToggleRow("Show Battery Temperature", settings.tempShowBattery, onCheckedChange = { settings.tempShowBattery = it })
        }
    }
}
