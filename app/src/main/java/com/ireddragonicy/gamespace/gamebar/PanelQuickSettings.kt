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

private val GAMING_TOOL_IDS = setOf(
    "notification", "stay_awake", "fps_info", "boost_memory", "settings",
    "touch_boost", "lock_gesture", "afme", "map_controls",
    "htsr", "super_touch", "first_frame_boost", "hot_area",
    "game_vibration", "fps_stats_record",
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PanelContent(
    modifier: Modifier = Modifier,
    tileRepository: TileRepository,
    interactor: BrightnessInteractor
) {
    val quickToggles = tileRepository.quickToggles
    val toolTiles = tileRepository.toolTiles
    val haptic = LocalHapticFeedback.current

    val dragDropState = remember {
        UnifiedDragDropState { sourceId, targetZone, targetIndex ->
            val currentQuick = tileRepository.quickToggles.map { it.id }.toMutableList()
            val currentTool = tileRepository.toolTiles.map { it.id }.toMutableList()

            val wasQuick = currentQuick.remove(sourceId)
            val wasTool = currentTool.remove(sourceId)

            if (wasQuick || wasTool) {
                if (targetZone == DragZone.Quick) {
                    currentQuick.add(targetIndex.coerceIn(0, currentQuick.size), sourceId)
                } else if (targetZone == DragZone.Tool) {
                    currentTool.add(targetIndex.coerceIn(0, currentTool.size), sourceId)
                }
                tileRepository.updateQuickToggles(currentQuick)
                tileRepository.updateTileSelection(currentTool)
            }
        }
    }

    var boxWindowPosition by remember { mutableStateOf(Offset.Zero) }
    var boxWindowWidth by remember { mutableStateOf(0f) }

    val quickScrollState = rememberScrollState()
    val tilesPerPage = 6
    val pages = toolTiles.chunked(tilesPerPage).ifEmpty { listOf(emptyList()) }
    val pagerState = rememberPagerState(pageCount = { pages.size })

    // THE MAGIC LOOP FIX
    LaunchedEffect(dragDropState.draggedTile) {
        while (dragDropState.draggedTile != null && isActive) {
            val dragX = dragDropState.dragPosition.x
            
            val margin = 90f 
            val edgeLeft = boxWindowPosition.x + margin
            val edgeRight = boxWindowPosition.x + boxWindowWidth - margin

            if (boxWindowWidth > 0f) { 
                if (dragDropState.targetZone == DragZone.Quick) {
                    if (dragX < edgeLeft && quickScrollState.value > 0) {
                        quickScrollState.dispatchRawDelta(-20f)
                    } 
                    else if (dragX > edgeRight && quickScrollState.value < quickScrollState.maxValue) {
                        quickScrollState.dispatchRawDelta(20f)
                    }
                } else if (dragDropState.targetZone == DragZone.Tool) {
                    if (dragX < edgeLeft && pagerState.currentPage > 0) {
                        pagerState.animateScrollToPage(pagerState.currentPage - 1)
                        kotlinx.coroutines.delay(350) 
                    } 
                    else if (dragX > edgeRight && pagerState.currentPage < pagerState.pageCount - 1) {
                        pagerState.animateScrollToPage(pagerState.currentPage + 1)
                        kotlinx.coroutines.delay(350)
                    }
                }
            }
            kotlinx.coroutines.delay(16)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { 
                boxWindowPosition = it.positionInWindow() 
                boxWindowWidth = it.size.width.toFloat()
            }
    ) {
        val context = LocalContext.current
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (tileRepository.isBrightnessVisible.value) {
                BrightnessSlider(interactor = interactor)
            }

            if (tileRepository.isMediaPlayerVisible.value) {
                MediaPlayerBar(
                    onOpenAppInBubble = { pkg ->
                        launchAppInBubbleMode(context, pkg)
                        tileRepository.onRequestDismissPanel?.invoke()
                    },
                )
            }

            // ── Quick Toggles — PixelOS Material You pill strip ──
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .onGloballyPositioned { 
                        val pos = it.positionInWindow()
                        dragDropState.quickZoneRect = androidx.compose.ui.geometry.Rect(pos, androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat()))
                    }
                    .horizontalScroll(state = quickScrollState)
                    .fadeEdges(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (quickToggles.isEmpty()) {
                    Spacer(modifier = Modifier.height(34.dp).width(80.dp))
                } else {
                    quickToggles.forEachIndexed { index, actualTile ->
                        key(actualTile.id) {
                            val isMoving = dragDropState.isMoving(actualTile.id)
                            val isTarget = dragDropState.targetZone == DragZone.Quick && dragDropState.targetIndex == index && !isMoving

                            Box(
                                modifier = Modifier
                                    .graphicsLayer {
                                        if (isTarget) {
                                            scaleX = 0.85f
                                            scaleY = 0.85f
                                            alpha = 0.4f
                                        } else if (isMoving) {
                                            alpha = 0f 
                                        }
                                    }
                                    .onGloballyPositioned { layoutCoordinates ->
                                        if (!isMoving) {
                                            dragDropState.updateItemPosition(
                                                zone = DragZone.Quick,
                                                id = actualTile.id,
                                                index = index,
                                                offset = layoutCoordinates.positionInWindow().round(),
                                                size = layoutCoordinates.size
                                            )
                                        }
                                    }
                                    .dragAndDropTile(
                                        tileId = actualTile.id,
                                        label = actualTile.label,
                                        icon = actualTile.icon,
                                        zone = DragZone.Quick,
                                        dragDropState = dragDropState
                                    )
                            ) {
                                QuickToggleChip(tile = actualTile, haptic = haptic)
                            }
                        }
                    }
                }
            }

            // ── Tool Grid — Authentic PixelOS 2×3 Quick Settings tiles ──
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .onGloballyPositioned {
                        val pos = it.positionInWindow()
                        dragDropState.toolZoneRect = androidx.compose.ui.geometry.Rect(pos, androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat()))
                    }
            ) {
                HorizontalPager(
                    state = pagerState,
                    beyondViewportPageCount = pages.size.coerceAtLeast(1),
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 0.dp),
                    pageSpacing = 10.dp,
                ) { pageIndex ->
                    val pageTiles = pages[pageIndex]
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (pageTiles.isEmpty()) {
                            Spacer(modifier = Modifier.height(60.dp).fillMaxWidth())
                        } else {
                            pageTiles.chunked(2).forEachIndexed { rowIndex, rowTiles ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    rowTiles.forEachIndexed { colIndex, actualTile ->
                                        key(actualTile.id) {
                                            val globalIndex = pageIndex * tilesPerPage + rowIndex * 2 + colIndex
                                            val isMoving = dragDropState.isMoving(actualTile.id)
                                            val isTarget = dragDropState.targetZone == DragZone.Tool && dragDropState.targetIndex == globalIndex && !isMoving
                                            
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .graphicsLayer {
                                                        if (isTarget) {
                                                            scaleX = 0.85f
                                                            scaleY = 0.85f
                                                            alpha = 0.4f
                                                        } else if (isMoving) {
                                                            alpha = 0f
                                                        }
                                                    }
                                                    .onGloballyPositioned { layoutCoordinates ->
                                                        if (!isMoving) {
                                                            dragDropState.updateItemPosition(
                                                                zone = DragZone.Tool,
                                                                id = actualTile.id,
                                                                index = globalIndex,
                                                                offset = layoutCoordinates.positionInWindow().round(),
                                                                size = layoutCoordinates.size
                                                            )
                                                        }
                                                    }
                                                    .dragAndDropTile(
                                                        tileId = actualTile.id,
                                                        label = actualTile.label,
                                                        icon = actualTile.icon,
                                                        zone = DragZone.Tool,
                                                        dragDropState = dragDropState
                                                    )
                                            ) {
                                                TileButton(
                                                    tile = actualTile,
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }
                                        }
                                    }
                                    repeat(2 - rowTiles.size) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }

                if (pages.size > 1) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(top = 2.dp)
                    ) {
                        repeat(pages.size) { i ->
                            val isCurrent = pagerState.currentPage == i
                            val color = if (isCurrent) LocalPanelAccent.current
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                            Box(
                                modifier = Modifier
                                    .width(if (isCurrent) 16.dp else 6.dp)
                                    .height(6.dp)
                                    .clip(CircleShape)
                                    .background(color)
                            )
                        }
                    }
                }
            }
        }
        
        // Floating dragged tile overlay
        if (dragDropState.draggedTile != null) {
            val dragged = dragDropState.draggedTile!!
            val actualTile = tileRepository.allAvailableTiles.find { it.id == dragged.id }

            if (actualTile != null) {
                val offset = dragDropState.dragPosition - dragDropState.grabOffset - boxWindowPosition
                Box(
                    modifier = Modifier
                        .offset { IntOffset(offset.x.roundToInt(), offset.y.roundToInt()) }
                        .zIndex(100f)
                        .graphicsLayer {
                            scaleX = 1.06f
                            scaleY = 1.06f
                            shadowElevation = 16.dp.toPx()
                        }
                ) {
                    if (dragged.sourceZone == DragZone.Quick) {
                        QuickToggleChip(tile = actualTile, haptic = haptic)
                    } else {
                        TileButton(tile = actualTile, modifier = Modifier.width(156.dp))
                    }
                }
            }
        }
    }
}


/**
 * Pill-shaped quick toggle chip — compact, thumb-friendly.
 * ON = filled primary color with icon + label.
 * OFF = outlined surface variant with icon only.
 */
@Composable
fun QuickToggleChip(
    tile: TileAction,
    haptic: HapticFeedback,
    modifier: Modifier = Modifier,
) {
    val enabled by tile.observeEnabled()
    val isRecordingTile = tile.id == "game_record"
    val containerColor by animateColorAsState(
        targetValue = if (enabled && isRecordingTile) Color(0xFFFF1744)
        else if (enabled) LocalPanelAccent.current
        else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.80f),
        animationSpec = tween(200),
        label = "chip_color"
    )
    val contentColor by animateColorAsState(
        targetValue = if (enabled) MaterialTheme.colorScheme.onPrimary
        else if (isRecordingTile) Color(0xFFFF5449).copy(alpha = 0.85f)
        else PanelTheme.TextPrimary,
        animationSpec = tween(200),
        label = "chip_content"
    )
    val scale by animateFloatAsState(
        targetValue = 1f,
        animationSpec = spring(dampingRatio = 0.6f),
        label = "chip_scale"
    )

    val chipShape = remember { RoundedCornerShape(50) }
    Surface(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        shape = chipShape,
        color = containerColor,
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            tile.toggle()
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                painter = painterResource(id = tile.icon),
                contentDescription = tile.label,
                modifier = Modifier.size(16.dp),
                tint = contentColor,
            )
            AnimatedVisibility(
                visible = enabled,
                enter = fadeIn(tween(150)) + expandHorizontally(tween(200)),
                exit = fadeOut(tween(100)) + shrinkHorizontally(tween(150)),
            ) {
                Text(
                    text = tile.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = contentColor,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
fun SettingToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = PanelTheme.TextPrimary
        )
        val accent = LocalPanelAccent.current
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = accent
            )
        )
    }
}

@Composable
fun TileButton(tile: TileAction, modifier: Modifier = Modifier) {
    val isEnabled by tile.observeEnabled()
    val scheme = MaterialTheme.colorScheme
    val bgColor by animateColorAsState(
        targetValue = if (isEnabled) LocalPanelAccent.current
        else scheme.surfaceContainerHigh,
        animationSpec = tween(220),
        label = "qs_tile_bg",
    )
    val fgColor by animateColorAsState(
        targetValue = if (isEnabled) scheme.onPrimary
        else scheme.onSurface,
        animationSpec = tween(220),
        label = "qs_tile_fg",
    )
    // Android 16/17 Material 3 Expressive QS morph: rounded-rect OFF -> full pill ON
    val cornerRadius by animateDpAsState(
        targetValue = if (isEnabled) 24.dp else 16.dp,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "qs_tile_corner",
    )

    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 0.95f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "press_scale",
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
        modifier = modifier
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .height(46.dp)
            .clip(RoundedCornerShape(cornerRadius))
            .background(bgColor)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
            ) { tile.toggle() }
            .padding(horizontal = 14.dp),
    ) {
        Icon(
            painter = painterResource(tile.icon),
            contentDescription = tile.label,
            tint = fgColor,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = tile.label,
            color = fgColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
fun BrightnessSlider(interactor: BrightnessInteractor) {
    val brightnessInfo by interactor.brightnessInfo.collectAsState()
    val isAuto by interactor.isAuto.collectAsState()
    val scheme = MaterialTheme.colorScheme
    val sliderAccent = LocalPanelAccent.current

    var sliderPosition by remember { mutableFloatStateOf(0.5f) }
    var userIsAdjusting by remember { mutableStateOf(false) }

    val targetSliderPosition = remember(brightnessInfo) {
        brightnessInfo?.let { info ->
            val gamma = convertLinearToGammaFloat(
                info.brightness,
                info.brightnessMinimum,
                info.brightnessMaximum
            )
            getPercentage(
                gamma.toDouble(),
                GAMMA_SPACE_MIN.toFloat(),
                GAMMA_SPACE_MAX.toFloat()
            ).toFloat()
        } ?: 0.5f
    }

    LaunchedEffect(targetSliderPosition) {
        if (!userIsAdjusting) {
            sliderPosition = targetSliderPosition
        }
    }

    LaunchedEffect(Unit) {
        snapshotFlow { sliderPosition }
            .distinctUntilChanged()
            .collectLatest { value ->
                if (userIsAdjusting) {
                    interactor.onUserInteracted()
                    interactor.setBrightness(value)
                    delay(100)
                }
            }
    }

    // Iconic Android 15/16/17 PixelOS chunky pill brightness bar + Auto button
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clip(RoundedCornerShape(50))
                .background(scheme.surfaceContainerHigh)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            userIsAdjusting = true
                            val newVal = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            sliderPosition = newVal
                            interactor.onUserInteracted()
                            interactor.setBrightness(newVal)
                        },
                        onDragEnd = { userIsAdjusting = false },
                        onDragCancel = { userIsAdjusting = false },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            val newVal = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                            sliderPosition = newVal
                            interactor.onUserInteracted()
                            interactor.setBrightness(newVal)
                        }
                    )
                }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        userIsAdjusting = true
                        val newVal = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        sliderPosition = newVal
                        interactor.onUserInteracted()
                        interactor.setBrightness(newVal)
                        userIsAdjusting = false
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            val minPillWidth = 40.dp
            val fillWidth = minPillWidth + (maxWidth - minPillWidth) * sliderPosition.coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .width(fillWidth)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(50))
                    .background(sliderAccent),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Box(
                    modifier = Modifier.size(40.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.materialsymbols_ic_brightness_7_rounded_filled),
                        contentDescription = "Brightness",
                        tint = scheme.onPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // Circular Auto-Brightness toggle (PixelOS Quick Settings style)
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (isAuto == true) scheme.primaryContainer else scheme.surfaceContainerHigh)
                .clickable { interactor.toggleAutoMode() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(
                    if (isAuto == true) R.drawable.materialsymbols_ic_brightness_auto_rounded_filled
                    else R.drawable.materialsymbols_ic_brightness_7_rounded_filled
                ),
                contentDescription = "Auto brightness",
                tint = if (isAuto == true) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
