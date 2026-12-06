/*
 * Copyright (C) 2025 AxionOS Project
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

import android.app.ActivityManager
import android.app.GameManager
import android.app.IProcessObserver
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.Process
import android.util.Log
import com.ireddragonicy.gamespace.R
import com.ireddragonicy.gamespace.data.GameOptimizationManager
import com.ireddragonicy.gamespace.data.PerAppSettingStore
import com.ireddragonicy.gamespace.data.SystemSettings
import com.ireddragonicy.gamespace.data.UserGame
import com.ireddragonicy.gamespace.root.FrameworkCompat
import com.ireddragonicy.gamespace.root.RootShell
import com.ireddragonicy.gamespace.thermal.ThermalController
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Persistent foreground game detector for AOSPA/Magisk (replaces AxionOS's
 * framework-only `IGameSpaceService`).
 *
 * Uses `IProcessObserver` (instant) plus a 1.5 s fallback poller
 * (ActivityManager -> UsageStatsManager -> RootShell dumpsys) to detect
 * foreground games, trigger [SessionService], auto-add CATEGORY_GAME apps,
 * and notify [ThermalController] for per-app thermal profiles.
 */
@AndroidEntryPoint
class GameSpaceService : Service() {

    private val TAG = "GameSpaceService"

    @Inject lateinit var gameOptimization: GameOptimizationManager
    @Inject lateinit var systemSettings: SystemSettings
    @Inject lateinit var thermalController: ThermalController
    @Inject lateinit var perAppStore: PerAppSettingStore

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var monitorJob: Job? = null

    @Volatile private var activeGamePackage: String? = null
    @Volatile private var lastObservedPackage: String? = null
    @Volatile private var hwOverlaysDisabledByUs = false
    @Volatile private var screenInteractive = true

    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenInteractive = false
                    monitorJob?.cancel()
                    monitorJob = null
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    screenInteractive = true
                    startForegroundPolling()
                }
            }
        }
    }

    private val ignoredTransientPackages = setOf(
        "com.ireddragonicy.gamespace",
        "com.android.systemui",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.inputmethod.latin",
        "com.google.android.inputmethod.latin",
        "android",
    )

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "GameSpaceService starting (sheng monitor)")
        val pm = getSystemService(android.os.PowerManager::class.java)
        screenInteractive = pm?.isInteractive != false
        runCatching {
            val filter = android.content.IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        }
        com.ireddragonicy.gamespace.root.GameSpacePrefs.exportZygiskConfig(applicationContext)
        startAsForeground()
        registerProcessObserver()
        if (screenInteractive) {
            startForegroundPolling()
        }
        setBackgroundPriority()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        when (intent?.action) {
            "game_start" -> {
                intent.getStringExtra("package_name")?.let { pkg ->
                    serviceScope.launch { enterGame(pkg) }
                }
            }
            "game_stop" -> {
                serviceScope.launch { leaveGame() }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenReceiver) }
        monitorJob?.cancel()
        serviceScope.cancel()
        if (hwOverlaysDisabledByUs) {
            FrameworkCompat.setDisableHwOverlays(false)
            hwOverlaysDisabledByUs = false
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startAsForeground() {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "GameSpace Monitor",
                    NotificationManager.IMPORTANCE_MIN,
                ).apply {
                    description = "Detects launched games and manages thermal/game overlays"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
            val notif = Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_game_mode)
                .setContentTitle("GameSpace active")
                .setContentText("Monitoring games and thermal profiles")
                .setOngoing(true)
                .build()
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        }.onFailure {
            Log.w(TAG, "startForeground failed: ${it.message}")
        }
    }

    private fun registerProcessObserver() {
        val ok = FrameworkCompat.registerProcessObserver(
            object : IProcessObserver.Stub() {
                override fun onProcessStarted(
                    pid: Int, processUid: Int, packageUid: Int,
                    packageName: String?, processName: String?,
                ) = Unit

                override fun onForegroundActivitiesChanged(
                    pid: Int, uid: Int, foregroundActivities: Boolean,
                ) {
                    if (foregroundActivities) {
                        serviceScope.launch { checkForegroundNow() }
                    }
                }

                override fun onForegroundServicesChanged(
                    pid: Int, uid: Int, serviceTypes: Int,
                ) = Unit

                override fun onProcessDied(pid: Int, uid: Int) = Unit
            }
        )
        Log.i(TAG, "Process observer registered: $ok")
    }

    private fun startForegroundPolling() {
        if (!screenInteractive) return
        monitorJob?.cancel()
        monitorJob = serviceScope.launch {
            while (isActive && screenInteractive) {
                runCatching { checkForegroundNow() }
                    .onFailure { Log.w(TAG, "Foreground check error: ${it.message}") }
                val interval = if (activeGamePackage != null) ACTIVE_POLL_INTERVAL_MS else IDLE_POLL_INTERVAL_MS
                delay(interval)
            }
        }
    }

    @Synchronized
    private fun checkForegroundNow() {
        val pkg = detectForegroundPackage() ?: return
        if (pkg == lastObservedPackage) return
        lastObservedPackage = pkg

        thermalController.onForegroundPackage(pkg)

        if (pkg in ignoredTransientPackages) {
            return
        }

        if (isTrackedGame(pkg)) {
            if (activeGamePackage != pkg) {
                enterGame(pkg)
            }
        } else {
            if (activeGamePackage != null) {
                leaveGame()
            }
        }
    }

    private fun isTrackedGame(pkg: String): Boolean {
        val registered = systemSettings.userGames
        if (registered.any { it.packageName == pkg }) return true

        if (!systemSettings.autoGameDetect) return false

        val isCategoryGame = runCatching {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            ai.category == ApplicationInfo.CATEGORY_GAME
        }.getOrDefault(false)

        if (isCategoryGame) {
            Log.i(TAG, "Auto-detected CATEGORY_GAME app: $pkg")
            val updated = registered.toMutableList().apply { add(UserGame(pkg)) }
            systemSettings.userGames = updated
            return true
        }
        return false
    }

    private fun enterGame(packageName: String) {
        Log.i(TAG, "Game started: $packageName")
        activeGamePackage = packageName
        SessionService.start(applicationContext, packageName)

        runCatching {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            FrameworkCompat.setThreadGroupAndCpuset(Process.myTid(), FrameworkCompat.THREAD_GROUP_SYSTEM)
            FrameworkCompat.setProcessGroup(Process.myPid(), FrameworkCompat.THREAD_GROUP_SYSTEM)
        }

        runCatching { gameOptimization.optimizeGameLaunch(packageName) }

        // Apply per-game native downscale & GPU composition
        val resFactor = perAppStore.resolution(packageName).toFloatOrNull() ?: 1.0f
        if (resFactor < 0.99f) {
            val gm = getSystemService(GameManager::class.java)
            FrameworkCompat.applyNativeDownscale(gm, packageName, resFactor)
        }

        if (perAppStore.gpuComposition(packageName)) {
            FrameworkCompat.setDisableHwOverlays(true)
            hwOverlaysDisabledByUs = true
        }

        // Sync per-game graphics props for Phase 2 / EGL tuning
        syncPerGameProps(packageName)
    }

    private fun leaveGame() {
        val prev = activeGamePackage ?: return
        Log.i(TAG, "Game left: $prev")
        activeGamePackage = null
        SessionService.stop(applicationContext)

        if (hwOverlaysDisabledByUs) {
            FrameworkCompat.setDisableHwOverlays(false)
            hwOverlaysDisabledByUs = false
        }

        // Clear Phase 2 AFME/SGSR runtime props when returning outside a game
        RootShell.setPropAsync("persist.sys.afme.enable", "0")
        RootShell.setPropAsync("persist.sys.afme.fg", "0")
        RootShell.setPropAsync("persist.sys.sgsr.enable", "0")
        RootShell.setPropAsync("persist.sys.sgsr.mode", "0")
        RootShell.setPropAsync("persist.sys.afme.af", "0")

        setBackgroundPriority()
    }

    private fun syncPerGameProps(pkg: String) {
        val mult = perAppStore.afmeMultiplier(pkg)
        val method = perAppStore.afmeMethod(pkg)
        val factor = perAppStore.afmeFactor(pkg)
        val sgsr = perAppStore.sgsrMode(pkg)
        val af = perAppStore.gpuAf(pkg)
        val smooth = perAppStore.smoothMotion(pkg)
        val vrs = perAppStore.vrsLevel(pkg)
        val armed = mult > 0 || sgsr > 0 || af > 0

        val displayHz = runCatching {
            val dm = getSystemService(android.hardware.display.DisplayManager::class.java)
            val display = dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            val currentHz = display?.mode?.refreshRate?.toInt() ?: 120
            val hz = if (mult >= 2 && currentHz < 120) {
                val modes = display?.supportedModes
                if (modes?.any { it.refreshRate in 118f..122f } == true) 120
                else (modes?.maxOfOrNull { it.refreshRate }?.toInt() ?: 120)
            } else {
                currentHz
            }
            hz.coerceIn(60, 240)
        }.getOrDefault(120)

        RootShell.setPropAsync("persist.sys.afme.enable", if (armed) "1" else "0")
        RootShell.setPropAsync("persist.sys.afme.fg", if (mult > 0) "1" else "0")
        if (mult > 0) RootShell.setPropAsync("persist.sys.afme.multiplier", mult.toString())
        RootShell.setPropAsync("persist.sys.afme.method", if (method == 1 || sgsr == 3) "1" else "0")
        RootShell.setPropAsync("persist.sys.afme.factor", if (factor == "auto") "" else factor)
        RootShell.setPropAsync("persist.sys.afme.display_hz", displayHz.toString())
        RootShell.setPropAsync("persist.sys.afme.smooth_motion", if (smooth) "1" else "0")
        RootShell.setPropAsync("persist.sys.afme.vrs_fg", if (vrs >= 0) "1" else "0")
        RootShell.setPropAsync("persist.sys.afme.hud_mask", "1")
        RootShell.setPropAsync("persist.sys.afme.anti_ghost", "1")

        RootShell.setPropAsync("persist.sys.sgsr.enable", if (sgsr > 0) "1" else "0")
        RootShell.setPropAsync("persist.sys.sgsr.mode", sgsr.toString())
        RootShell.setPropAsync("persist.sys.afme.af", af.toString())

        val msaa = perAppStore.gpuMsaa(pkg)
        RootShell.setPropAsync("debug.egl.force_msaa", msaa.toString())
    }

    private fun setBackgroundPriority() {
        runCatching {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            FrameworkCompat.setThreadGroupAndCpuset(Process.myTid(), FrameworkCompat.THREAD_GROUP_BACKGROUND)
            FrameworkCompat.setProcessGroup(Process.myPid(), FrameworkCompat.THREAD_GROUP_BACKGROUND)
        }
    }

    @Suppress("DEPRECATION")
    private fun detectForegroundPackage(): String? {
        // 1. Privileged ActivityManager.getRunningTasks (fast, zero-fork)
        runCatching {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val top = am?.getRunningTasks(1)?.firstOrNull()?.topActivity?.packageName
            if (!top.isNullOrEmpty()) return top
        }

        // 2. UsageStatsManager recent ACTIVITY_RESUMED event
        runCatching {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            val now = System.currentTimeMillis()
            val events = usm?.queryEvents(now - 15_000L, now)
            val event = UsageEvents.Event()
            var latestPkg: String? = null
            while (events != null && events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED && !event.packageName.isNullOrEmpty()) {
                    latestPkg = event.packageName
                }
            }
            if (!latestPkg.isNullOrEmpty()) return latestPkg
        }

        // 3. RootShell fallback via dumpsys activity
        if (RootShell.isRootAvailable) {
            val out = RootShell.exec(
                "dumpsys activity activities 2>/dev/null | grep -m1 -E 'topResumedActivity|mResumedActivity'"
            )
            if (!out.isNullOrEmpty()) {
                val match = RESUMED_PKG_REGEX.find(out)
                if (match != null) return match.groupValues[1]
            }
        }
        return null
    }

    companion object {
        private const val CHANNEL_ID = "gamespace_monitor"
        private const val NOTIF_ID = 4101
        private const val ACTIVE_POLL_INTERVAL_MS = 1500L
        private const val IDLE_POLL_INTERVAL_MS = 2500L
        private val RESUMED_PKG_REGEX = Regex("""\s([a-zA-Z0-9_]+(?:\.[a-zA-Z0-9_]+)+)/""")
    }
}
