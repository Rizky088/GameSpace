/*
 * Copyright (C) 2026 Rizky088 & IRedDragonICY
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.axion.platform

import android.app.NotificationManager
import android.app.UiModeManager
import android.bluetooth.BluetoothManager
import android.content.ContentResolver
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.MediaScannerConnection
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import com.ireddragonicy.gamespace.root.GameSpacePrefs
import com.ireddragonicy.gamespace.root.RootShell
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * Magisk/Root-powered drop-in replacement for AxionOS's AxPlatformClient.
 * Powers all GameSideBar Quick Settings tiles, screenshots, and screen
 * recording natively on AOSPA Android 17.
 */
class AxPlatformClient private constructor() {

    abstract class Listener {
        open fun onFeatureChanged(feature: String, active: Boolean) {}
        open fun onStateChanged(key: String, state: Bundle) {}
    }

    private var appContext: Context? = null
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    @Volatile private var torchEnabled = false
    @Volatile private var caffeineWakeLock: PowerManager.WakeLock? = null
    @Volatile private var recordingActive = false
    @Volatile private var recordingStartElapsedMs = 0L
    @Volatile private var recordingOutputPath: String? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun addListener(listener: Listener) {
        listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun getState(feature: String): Bundle {
        val ctx = appContext ?: return Bundle.EMPTY
        val active = queryActive(ctx, feature)
        return Bundle().apply {
            putBoolean("active", active)
            if (feature == FEATURE_SCREEN_RECORD) {
                putBoolean("starting", false)
                putLong("startElapsedMs", recordingStartElapsedMs)
            }
        }
    }

    fun toggle(feature: String) {
        val ctx = appContext ?: return
        executor.execute {
            val current = queryActive(ctx, feature)
            val next = !current
            when (feature) {
                FEATURE_WIFI -> RootShell.exec("svc wifi ${if (next) "enable" else "disable"}")
                FEATURE_BLUETOOTH -> RootShell.exec("svc bluetooth ${if (next) "enable" else "disable"}")
                FEATURE_ZEN -> {
                    val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    val ok = runCatching {
                        nm?.setInterruptionFilter(
                            if (next) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                            else NotificationManager.INTERRUPTION_FILTER_ALL
                        )
                        true
                    }.getOrDefault(false)
                    if (!ok) {
                        RootShell.exec("cmd notification set_dnd ${if (next) "priority" else "off"}")
                    }
                }
                FEATURE_ROTATION -> {
                    GameSpacePrefs.putSystemInt(ctx, Settings.System.ACCELEROMETER_ROTATION, if (next) 1 else 0)
                }
                FEATURE_MOBILE_DATA -> RootShell.exec("svc data ${if (next) "enable" else "disable"}")
                FEATURE_AIRPLANE_MODE -> {
                    RootShell.exec("cmd connectivity airplane-mode ${if (next) "enable" else "disable"}")
                }
                FEATURE_FLASHLIGHT -> toggleTorch(ctx, next)
                FEATURE_DARK_MODE -> {
                    RootShell.exec("cmd uimode night ${if (next) "yes" else "no"}")
                }
                FEATURE_LOCATION -> {
                    GameSpacePrefs.putSecureInt(
                        ctx,
                        Settings.Secure.LOCATION_MODE,
                        if (next) Settings.Secure.LOCATION_MODE_HIGH_ACCURACY else Settings.Secure.LOCATION_MODE_OFF
                    )
                }
                FEATURE_BATTERY_SAVER -> {
                    GameSpacePrefs.putGlobalInt(ctx, Settings.Global.LOW_POWER_MODE, if (next) 1 else 0)
                }
                FEATURE_NFC -> RootShell.exec("svc nfc ${if (next) "enable" else "disable"}")
                FEATURE_NIGHT_LIGHT -> {
                    GameSpacePrefs.putSecureInt(ctx, "night_display_activated", if (next) 1 else 0)
                }
                FEATURE_AOD -> {
                    GameSpacePrefs.putSecureInt(ctx, "doze_always_on", if (next) 1 else 0)
                }
                FEATURE_DATA_SAVER -> {
                    RootShell.exec("cmd netpolicy set restrict-background ${if (next) "true" else "false"}")
                }
                FEATURE_COLOR_INVERSION -> {
                    GameSpacePrefs.putSecureInt(ctx, "accessibility_display_inversion_enabled", if (next) 1 else 0)
                }
                FEATURE_COLOR_CORRECTION -> {
                    GameSpacePrefs.putSecureInt(ctx, "accessibility_display_daltonizer_enabled", if (next) 1 else 0)
                }
                FEATURE_REDUCE_BRIGHTNESS -> {
                    GameSpacePrefs.putSecureInt(ctx, "reduce_bright_colors_activated", if (next) 1 else 0)
                }
                FEATURE_ONE_HANDED_MODE -> {
                    GameSpacePrefs.putSecureInt(ctx, "one_handed_mode_activated", if (next) 1 else 0)
                }
                FEATURE_HEADS_UP -> {
                    GameSpacePrefs.putGlobalInt(ctx, "heads_up_notifications_enabled", if (next) 1 else 0)
                }
                FEATURE_AUTO_SYNC -> {
                    runCatching { ContentResolver.setMasterSyncAutomatically(next) }
                }
                FEATURE_CAFFEINE -> toggleCaffeine(ctx, next)
                FEATURE_SCREENSHOT -> {
                    takeScreenshotRoot(ctx)
                    return@execute
                }
                FEATURE_SCREEN_RECORD -> {
                    toggleScreenRecord(ctx)
                    return@execute
                }
                else -> {
                    Log.d(TAG, "Tile toggle unsupported on AOSPA: $feature")
                    return@execute
                }
            }
            val updated = queryActive(ctx, feature)
            notifyFeature(feature, updated)
        }
    }

    fun performAction(action: String, arg: String? = null) {
        val ctx = appContext ?: return
        executor.execute {
            when (action) {
                ACTION_GAME_RECORD -> toggleScreenRecord(ctx)
                else -> Log.d(TAG, "Unhandled action: $action ($arg)")
            }
        }
    }

    private fun queryActive(ctx: Context, feature: String): Boolean = runCatching {
        when (feature) {
            FEATURE_WIFI -> (ctx.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.isWifiEnabled == true
            FEATURE_BLUETOOTH -> (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.isEnabled == true
            FEATURE_ZEN -> {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                val filter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
                filter != NotificationManager.INTERRUPTION_FILTER_ALL && filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            }
            FEATURE_ROTATION -> GameSpacePrefs.getSystemInt(ctx, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
            FEATURE_MOBILE_DATA -> GameSpacePrefs.getGlobalInt(ctx, "mobile_data", 0) == 1
            FEATURE_AIRPLANE_MODE -> GameSpacePrefs.getGlobalInt(ctx, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
            FEATURE_FLASHLIGHT -> torchEnabled
            FEATURE_DARK_MODE -> {
                val ui = ctx.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
                ui?.nightMode == UiModeManager.MODE_NIGHT_YES
            }
            FEATURE_LOCATION -> GameSpacePrefs.getSecureInt(ctx, Settings.Secure.LOCATION_MODE, 0) != 0
            FEATURE_BATTERY_SAVER -> GameSpacePrefs.getGlobalInt(ctx, Settings.Global.LOW_POWER_MODE, 0) == 1
            FEATURE_NIGHT_LIGHT -> GameSpacePrefs.getSecureInt(ctx, "night_display_activated", 0) == 1
            FEATURE_AOD -> GameSpacePrefs.getSecureInt(ctx, "doze_always_on", 0) == 1
            FEATURE_COLOR_INVERSION -> GameSpacePrefs.getSecureInt(ctx, "accessibility_display_inversion_enabled", 0) == 1
            FEATURE_COLOR_CORRECTION -> GameSpacePrefs.getSecureInt(ctx, "accessibility_display_daltonizer_enabled", 0) == 1
            FEATURE_REDUCE_BRIGHTNESS -> GameSpacePrefs.getSecureInt(ctx, "reduce_bright_colors_activated", 0) == 1
            FEATURE_ONE_HANDED_MODE -> GameSpacePrefs.getSecureInt(ctx, "one_handed_mode_activated", 0) == 1
            FEATURE_HEADS_UP -> GameSpacePrefs.getGlobalInt(ctx, "heads_up_notifications_enabled", 1) == 1
            FEATURE_AUTO_SYNC -> ContentResolver.getMasterSyncAutomatically()
            FEATURE_CAFFEINE -> caffeineWakeLock?.isHeld == true
            FEATURE_SCREEN_RECORD -> recordingActive
            else -> false
        }
    }.getOrDefault(false)

    private fun toggleTorch(ctx: Context, enable: Boolean) {
        runCatching {
            val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull { camId ->
                cm.getCameraCharacteristics(camId).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return
            cm.setTorchMode(id, enable)
            torchEnabled = enable
        }
    }

    @Suppress("DEPRECATION")
    private fun toggleCaffeine(ctx: Context, enable: Boolean) {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        if (enable) {
            if (caffeineWakeLock == null) {
                caffeineWakeLock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "GameSpace:Caffeine")
            }
            if (caffeineWakeLock?.isHeld == false) {
                caffeineWakeLock?.acquire(60 * 60 * 1000L)
            }
        } else {
            if (caffeineWakeLock?.isHeld == true) {
                caffeineWakeLock?.release()
            }
        }
    }

    private fun takeScreenshotRoot(ctx: Context) {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            "Screenshots"
        )
        val outFile = File(dir, "GameSpace_$ts.png").absolutePath
        val ok = RootShell.execSuccess(
            "mkdir -p ${RootShell.quote(dir.absolutePath)} && screencap -p ${RootShell.quote(outFile)}"
        )
        if (ok) {
            MediaScannerConnection.scanFile(ctx, arrayOf(outFile), arrayOf("image/png"), null)
            mainHandler.post {
                Toast.makeText(ctx, "Screenshot saved", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun toggleScreenRecord(ctx: Context) {
        if (recordingActive) {
            // Stop running screenrecord cleanly with SIGINT so MP4 moov atom finalizes
            RootShell.exec("pkill -INT screenrecord 2>/dev/null")
            val savedPath = recordingOutputPath
            recordingActive = false
            recordingStartElapsedMs = 0L
            recordingOutputPath = null
            notifyRecordingState()
            if (savedPath != null) {
                mainHandler.postDelayed({
                    MediaScannerConnection.scanFile(ctx, arrayOf(savedPath), arrayOf("video/mp4"), null)
                    Toast.makeText(ctx, "Recording saved", Toast.LENGTH_SHORT).show()
                }, 800L)
            }
        } else {
            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "GameSpace"
            )
            val outFile = File(dir, "GameSpace_$ts.mp4").absolutePath
            recordingOutputPath = outFile
            recordingStartElapsedMs = SystemClock.elapsedRealtime()
            recordingActive = true
            notifyRecordingState()
            RootShell.exec(
                "mkdir -p ${RootShell.quote(dir.absolutePath)} && " +
                    "(screenrecord --bit-rate 16000000 ${RootShell.quote(outFile)} >/dev/null 2>&1 &)"
            )
            mainHandler.post {
                Toast.makeText(ctx, "Screen recording started", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun notifyFeature(feature: String, active: Boolean) {
        val state = Bundle().apply { putBoolean("active", active) }
        mainHandler.post {
            listeners.forEach {
                it.onFeatureChanged(feature, active)
                it.onStateChanged(feature, state)
            }
        }
    }

    private fun notifyRecordingState() {
        val state = Bundle().apply {
            putBoolean("active", recordingActive)
            putBoolean("starting", false)
            putLong("startElapsedMs", recordingStartElapsedMs)
        }
        mainHandler.post {
            listeners.forEach {
                it.onFeatureChanged(FEATURE_SCREEN_RECORD, recordingActive)
                it.onStateChanged(FEATURE_SCREEN_RECORD, state)
            }
        }
    }

    companion object {
        private const val TAG = "AxPlatformClient"

        @Volatile
        private var INSTANCE: AxPlatformClient? = null

        @JvmStatic
        fun getInstance(): AxPlatformClient =
            INSTANCE ?: synchronized(this) { INSTANCE ?: AxPlatformClient().also { INSTANCE = it } }

        @JvmStatic
        fun getLabel(state: Bundle): String? = state.getString("label")

        const val ACTION_GAME_RECORD = "action_game_record"
        const val FEATURE_SCREEN_RECORD = "screen_record"
        const val FEATURE_SCREENSHOT = "screenshot"
        const val FEATURE_WIFI = "wifi"
        const val FEATURE_BLUETOOTH = "bluetooth"
        const val FEATURE_ZEN = "zen"
        const val FEATURE_ROTATION = "rotation"
        const val FEATURE_MOBILE_DATA = "mobile_data"
        const val FEATURE_AIRPLANE_MODE = "airplane_mode"
        const val FEATURE_FLASHLIGHT = "flashlight"
        const val FEATURE_DARK_MODE = "dark_mode"
        const val FEATURE_LOCATION = "location"
        const val FEATURE_BATTERY_SAVER = "battery_saver"
        const val FEATURE_HOTSPOT = "hotspot"
        const val FEATURE_NFC = "nfc"
        const val FEATURE_NIGHT_LIGHT = "night_light"
        const val FEATURE_AOD = "aod"
        const val FEATURE_DATA_SAVER = "data_saver"
        const val FEATURE_COLOR_INVERSION = "color_inversion"
        const val FEATURE_COLOR_CORRECTION = "color_correction"
        const val FEATURE_REDUCE_BRIGHTNESS = "reduce_brightness"
        const val FEATURE_ONE_HANDED_MODE = "one_handed_mode"
        const val FEATURE_HEADS_UP = "heads_up"
        const val FEATURE_AUTO_SYNC = "auto_sync"
        const val FEATURE_CAMERA_PRIVACY = "camera_privacy"
        const val FEATURE_MIC_PRIVACY = "mic_privacy"
        const val FEATURE_WORK_PROFILE = "work_profile"
        const val FEATURE_USB_TETHER = "usb_tether"
        const val FEATURE_DREAM = "dream"
        const val FEATURE_READING_MODE = "reading_mode"
        const val FEATURE_POWER_SHARE = "power_share"
        const val FEATURE_CAFFEINE = "caffeine"
        const val FEATURE_VPN = "vpn"
        const val FEATURE_CAST = "cast"
        const val FEATURE_PROFILES = "profiles"
        const val FEATURE_SMART_PIXELS = "smart_pixels"
    }
}
