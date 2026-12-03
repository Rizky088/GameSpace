/*
 * Copyright (C) 2026 Rizky088 & IRedDragonICY
 * SPDX-License-Identifier: Apache-2.0
 */
package com.ireddragonicy.gamespace.gamebar

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ireddragonicy.gamespace.root.RootShell
import kotlinx.coroutines.delay

private const val MEDIA_TAG = "PanelMediaBar"

private data class MediaBarState(
    val title: String = "",
    val subtitle: String = "",
    val packageName: String? = null,
    val artwork: ImageBitmap? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val lastUpdateElapsedMs: Long = 0L,
    val playbackSpeed: Float = 1f,
    val hasSession: Boolean = false,
)

/**
 * PixelOS / Material 3 Expressive compact in-game music player bar.
 *
 * Reads active sessions from Android's [MediaSessionManager] via
 * [DanmakuServiceListener] (auto-approved via root on first boot/open) and
 * falls back seamlessly to [AudioManager.dispatchMediaKeyEvent] so playback
 * controls always respond even when no session metadata is exposed.
 */
@Composable
fun MediaPlayerBar(
    modifier: Modifier = Modifier,
    onOpenAppInBubble: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scheme = MaterialTheme.colorScheme

    var mediaState by remember { mutableStateOf(MediaBarState()) }
    var activeController by remember { mutableStateOf<MediaController?>(null) }
    var listenerRetryTick by remember { mutableStateOf(0) }

    DisposableEffect(context, listenerRetryTick) {
        val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        val listenerComponent = ComponentName(context, DanmakuServiceListener::class.java)
        val mainHandler = Handler(Looper.getMainLooper())
        var boundController: MediaController? = null

        fun readState(controller: MediaController?): MediaBarState {
            if (controller == null) return MediaBarState()
            val meta = controller.metadata
            val pb = controller.playbackState
            val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                ?: ""
            val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
                ?: resolveAppLabel(context, controller.packageName)
            val artBmp = (meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON))
                ?.let { scaleDownArtwork(it) }
                ?.asImageBitmap()
            val duration = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
            val stateCode = pb?.state ?: PlaybackState.STATE_NONE
            val playing = stateCode == PlaybackState.STATE_PLAYING ||
                stateCode == PlaybackState.STATE_BUFFERING
            return MediaBarState(
                title = title.ifBlank { resolveAppLabel(context, controller.packageName) },
                subtitle = artist,
                packageName = controller.packageName,
                artwork = artBmp,
                isPlaying = playing,
                positionMs = pb?.position ?: 0L,
                durationMs = duration.coerceAtLeast(0L),
                lastUpdateElapsedMs = pb?.lastPositionUpdateTime ?: SystemClock.elapsedRealtime(),
                playbackSpeed = pb?.playbackSpeed ?: if (playing) 1f else 0f,
                hasSession = true,
            )
        }

        val controllerCallback = object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackState?) {
                mediaState = readState(boundController)
            }

            override fun onMetadataChanged(metadata: MediaMetadata?) {
                mediaState = readState(boundController)
            }

            override fun onSessionDestroyed() {
                boundController = null
                activeController = null
                mediaState = MediaBarState()
            }
        }

        fun bindBestController(controllers: List<MediaController>?) {
            val picked = controllers
                ?.firstOrNull {
                    val st = it.playbackState?.state
                    st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING
                }
                ?: controllers?.firstOrNull {
                    it.playbackState?.state == PlaybackState.STATE_PAUSED
                }
                ?: controllers?.firstOrNull()

            if (picked?.sessionToken != boundController?.sessionToken) {
                runCatching { boundController?.unregisterCallback(controllerCallback) }
                boundController = picked
                activeController = picked
                runCatching { picked?.registerCallback(controllerCallback, mainHandler) }
            }
            mediaState = readState(boundController)
        }

        val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            bindBestController(controllers)
        }

        var registered = false
        if (msm != null) {
            try {
                val active = msm.getActiveSessions(listenerComponent)
                bindBestController(active)
                msm.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, mainHandler)
                registered = true
            } catch (se: SecurityException) {
                Log.w(MEDIA_TAG, "NotificationListener not yet approved; auto-granting via root")
                if (listenerRetryTick == 0 && RootShell.isRootAvailable) {
                    val componentArg = "${context.packageName}/${DanmakuServiceListener::class.java.name}"
                    Thread {
                        RootShell.exec("/system/bin/cmd notification allow_listener $componentArg")
                        mainHandler.postDelayed({ listenerRetryTick = 1 }, 600L)
                    }.start()
                }
            } catch (e: Exception) {
                Log.w(MEDIA_TAG, "Unable to attach MediaSessionManager: ${e.message}")
            }
        }

        onDispose {
            runCatching { boundController?.unregisterCallback(controllerCallback) }
            if (registered && msm != null) {
                runCatching { msm.removeOnActiveSessionsChangedListener(sessionsListener) }
            }
        }
    }

    // Live progress ticker ONLY while actively playing and panel is visible
    var progressRatio by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(mediaState) {
        if (mediaState.durationMs <= 0L) {
            progressRatio = 0f
            return@LaunchedEffect
        }
        fun computeProgress(): Float {
            val base = mediaState.positionMs
            val extra = if (mediaState.isPlaying) {
                ((SystemClock.elapsedRealtime() - mediaState.lastUpdateElapsedMs) *
                    mediaState.playbackSpeed).toLong().coerceAtLeast(0L)
            } else {
                0L
            }
            return ((base + extra).toFloat() / mediaState.durationMs.toFloat()).coerceIn(0f, 1f)
        }
        progressRatio = computeProgress()
        while (mediaState.isPlaying) {
            delay(1000L)
            progressRatio = computeProgress()
        }
    }

    val playButtonCorner by animateDpAsState(
        targetValue = if (mediaState.isPlaying) 12.dp else 20.dp,
        animationSpec = tween(220),
        label = "media_play_corner",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.surfaceContainerHigh),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Album art thumbnail — tap opens player app in Android 17 Bubble
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (mediaState.hasSession) scheme.primaryContainer
                        else scheme.surfaceContainerHighest
                    )
                    .clickable(enabled = mediaState.packageName != null) {
                        mediaState.packageName?.let { pkg ->
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onOpenAppInBubble(pkg)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                val art = mediaState.artwork
                if (art != null) {
                    Image(
                        bitmap = art,
                        contentDescription = mediaState.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = "Music",
                        tint = if (mediaState.hasSession) scheme.onPrimaryContainer
                        else scheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // Track title + artist/app subtitle
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(enabled = mediaState.packageName != null) {
                        mediaState.packageName?.let { pkg ->
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onOpenAppInBubble(pkg)
                        }
                    },
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = if (mediaState.hasSession) mediaState.title else "Media Controls",
                    color = scheme.onSurface,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (mediaState.hasSession && mediaState.subtitle.isNotBlank()) {
                        mediaState.subtitle
                    } else if (mediaState.hasSession) {
                        if (mediaState.isPlaying) "Playing" else "Paused"
                    } else {
                        "Tap play to resume music"
                    },
                    color = scheme.onSurfaceVariant,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Previous button
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        val tc = activeController?.transportControls
                        if (tc != null) tc.skipToPrevious()
                        else dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipPrevious,
                    contentDescription = "Previous",
                    tint = scheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
            }

            // PixelOS morphing Play / Pause button
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(playButtonCorner))
                    .background(
                        if (mediaState.isPlaying) scheme.primaryContainer
                        else scheme.surfaceContainerHighest
                    )
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        val tc = activeController?.transportControls
                        if (tc != null) {
                            if (mediaState.isPlaying) tc.pause() else tc.play()
                        } else {
                            dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (mediaState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (mediaState.isPlaying) "Pause" else "Play",
                    tint = if (mediaState.isPlaying) scheme.onPrimaryContainer else scheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
            }

            // Next button
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        val tc = activeController?.transportControls
                        if (tc != null) tc.skipToNext()
                        else dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_NEXT)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = "Next",
                    tint = scheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        // Thin Material 3 playback progress track when track duration is known
        if (mediaState.hasSession && mediaState.durationMs > 0L) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .background(scheme.surfaceContainerHighest),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(progressRatio)
                        .background(scheme.primary),
                )
            }
        }
    }
}

private fun dispatchMediaKey(context: Context, keyCode: Int) {
    runCatching {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }
}

private fun resolveAppLabel(context: Context, packageName: String?): String {
    if (packageName.isNullOrBlank()) return ""
    return runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault(packageName)
}

private fun scaleDownArtwork(src: Bitmap): Bitmap {
    val maxDim = 128
    if (src.width <= maxDim && src.height <= maxDim) return src
    val scale = maxDim.toFloat() / maxOf(src.width, src.height).toFloat()
    val w = (src.width * scale).toInt().coerceAtLeast(1)
    val h = (src.height * scale).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(src, w, h, true)
}
