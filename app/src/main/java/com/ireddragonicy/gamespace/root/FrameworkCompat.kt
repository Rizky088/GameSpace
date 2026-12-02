/*
 * Copyright (C) 2026 Rizky088 & IRedDragonICY
 * SPDX-License-Identifier: Apache-2.0
 */
package com.ireddragonicy.gamespace.root

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.GameManager
import android.app.IProcessObserver
import android.hardware.display.BrightnessInfo
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.media.AudioManager
import android.os.Process
import android.util.Log
import android.view.Display
import android.view.InputEvent
import android.view.InputMonitor
import android.view.View
import android.view.WindowManager
import android.window.TaskFpsCallback
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import java.util.concurrent.Executor

/**
 * Clean reflection bridge for hidden methods on public Android SDK classes.
 * Works cleanly alongside HiddenApiBypass on Android 14-17 without shadowing
 * public android.jar classes at compile time.
 */
object FrameworkCompat {
    private const val TAG = "FrameworkCompat"

    const val THREAD_GROUP_BACKGROUND = 0
    const val THREAD_GROUP_SYSTEM = 2
    const val INJECT_INPUT_EVENT_MODE_ASYNC = 0

    fun registerTaskFpsCallback(
        wm: WindowManager,
        taskId: Int,
        executor: Executor,
        callback: TaskFpsCallback,
    ): Boolean = runCatching {
        val m = WindowManager::class.java.getMethod(
            "registerTaskFpsCallback",
            Int::class.javaPrimitiveType,
            Executor::class.java,
            TaskFpsCallback::class.java,
        )
        m.invoke(wm, taskId, executor, callback)
        true
    }.onFailure {
        Log.w(TAG, "registerTaskFpsCallback failed: ${it.message}")
    }.getOrDefault(false)

    fun unregisterTaskFpsCallback(
        wm: WindowManager,
        callback: TaskFpsCallback,
    ) {
        runCatching {
            val m = WindowManager::class.java.getMethod(
                "unregisterTaskFpsCallback",
                TaskFpsCallback::class.java,
            )
            m.invoke(wm, callback)
        }
    }

    fun getBrightnessInfo(display: Display?): BrightnessInfo? {
        if (display == null) return null
        return runCatching {
            val m = Display::class.java.getMethod("getBrightnessInfo")
            m.invoke(display) as? BrightnessInfo
        }.getOrNull()
    }

    fun setBrightness(displayManager: DisplayManager, displayId: Int, brightness: Float): Boolean =
        runCatching {
            val m = DisplayManager::class.java.getMethod(
                "setBrightness",
                Int::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
            )
            m.invoke(displayManager, displayId, brightness)
            true
        }.getOrDefault(false)

    fun setLaunchWindowingMode(options: ActivityOptions, windowingMode: Int) {
        runCatching {
            val m = ActivityOptions::class.java.getMethod(
                "setLaunchWindowingMode",
                Int::class.javaPrimitiveType,
            )
            m.invoke(options, windowingMode)
        }
    }

    fun createBackgroundBlurDrawable(view: View): BackgroundBlurDrawable? = runCatching {
        val vriMethod = View::class.java.getMethod("getViewRootImpl")
        val vri = vriMethod.invoke(view) ?: return null
        val createMethod = vri.javaClass.getMethod("createBackgroundBlurDrawable")
        createMethod.invoke(vri) as? BackgroundBlurDrawable
    }.getOrNull()

    fun injectInputEvent(inputManager: InputManager, event: InputEvent, mode: Int): Boolean =
        runCatching {
            val m = InputManager::class.java.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType,
            )
            (m.invoke(inputManager, event, mode) as? Boolean) ?: true
        }.getOrDefault(false)

    fun monitorGestureInput(
        inputManager: InputManager,
        name: String,
        displayId: Int,
    ): InputMonitor? = runCatching {
        val m = InputManager::class.java.getMethod(
            "monitorGestureInput",
            String::class.java,
            Int::class.javaPrimitiveType,
        )
        m.invoke(inputManager, name, displayId) as? InputMonitor
    }.getOrNull()

    fun setThreadGroupAndCpuset(tid: Int, group: Int) {
        runCatching {
            val m = Process::class.java.getMethod(
                "setThreadGroupAndCpuset",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
            m.invoke(null, tid, group)
        }
    }

    fun setProcessGroup(pid: Int, group: Int) {
        runCatching {
            val m = Process::class.java.getMethod(
                "setProcessGroup",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
            m.invoke(null, pid, group)
        }
    }

    fun getRingerModeInternal(audioManager: AudioManager): Int = runCatching {
        val m = AudioManager::class.java.getMethod("getRingerModeInternal")
        (m.invoke(audioManager) as? Int) ?: audioManager.ringerMode
    }.getOrDefault(audioManager.ringerMode)

    fun setRingerModeInternal(audioManager: AudioManager, mode: Int) {
        val ok = runCatching {
            val m = AudioManager::class.java.getMethod(
                "setRingerModeInternal",
                Int::class.javaPrimitiveType,
            )
            m.invoke(audioManager, mode)
            true
        }.getOrDefault(false)
        if (!ok) {
            runCatching { audioManager.ringerMode = mode }
        }
    }

    fun registerProcessObserver(observer: IProcessObserver): Boolean = runCatching {
        val getSvc = ActivityManager::class.java.getMethod("getService")
        val am = getSvc.invoke(null) ?: return false
        val reg = am.javaClass.getMethod("registerProcessObserver", IProcessObserver::class.java)
        reg.invoke(am, observer)
        true
    }.onFailure {
        Log.w(TAG, "registerProcessObserver unavailable: ${it.message}")
    }.getOrDefault(false)

    /**
     * Apply per-game render downscale & GameMode via Android's native GameManager API
     * (works natively on AOSP/AOSPA 14-17 with MANAGE_GAME_MODE from /system/priv-app).
     */
    fun applyNativeDownscale(gameManager: GameManager?, packageName: String, scaleFactor: Float): Boolean {
        if (gameManager == null) return false
        val clamped = scaleFactor.coerceIn(0.3f, 1.0f)
        return runCatching {
            if (clamped >= 0.99f) {
                // Restore standard mode
                val setMode = GameManager::class.java.getMethod(
                    "setGameMode",
                    String::class.java,
                    Int::class.javaPrimitiveType,
                )
                setMode.invoke(gameManager, packageName, GameManager.GAME_MODE_STANDARD)
                true
            } else {
                val cfgBuilderCls = Class.forName("android.app.GameModeConfiguration\$Builder")
                val builder = cfgBuilderCls.getConstructor().newInstance()
                val setScale = cfgBuilderCls.getMethod(
                    "setScalingFactor",
                    Float::class.javaPrimitiveType,
                )
                setScale.invoke(builder, clamped)
                val cfg = cfgBuilderCls.getMethod("build").invoke(builder)

                val cfgCls = Class.forName("android.app.GameModeConfiguration")
                val update = GameManager::class.java.getMethod(
                    "updateCustomGameModeConfiguration",
                    String::class.java,
                    cfgCls,
                )
                update.invoke(gameManager, packageName, cfg)

                val setMode = GameManager::class.java.getMethod(
                    "setGameMode",
                    String::class.java,
                    Int::class.javaPrimitiveType,
                )
                // GAME_MODE_CUSTOM = 4
                setMode.invoke(gameManager, packageName, 4)
                true
            }
        }.onFailure {
            Log.w(TAG, "GameManager downscale failed for $packageName ($clamped): ${it.message}")
        }.getOrDefault(false)
    }

    /** Toggle SurfaceFlinger GPU composition (Disable HW Overlays) via root service call. */
    fun setDisableHwOverlays(enabled: Boolean) {
        RootShell.exec("service call SurfaceFlinger 1008 i32 ${if (enabled) 1 else 0} 2>/dev/null")
    }

    fun registerNotificationListenerAsSystemService(
        listener: android.service.notification.NotificationListenerService,
        context: android.content.Context,
        component: android.content.ComponentName,
    ): Boolean = runCatching {
        val m = android.service.notification.NotificationListenerService::class.java.getMethod(
            "registerAsSystemService",
            android.content.Context::class.java,
            android.content.ComponentName::class.java,
            Int::class.javaPrimitiveType,
        )
        // UserHandle.USER_CURRENT = -2
        m.invoke(listener, context, component, -2)
        true
    }.onFailure {
        Log.w(TAG, "registerAsSystemService unavailable: ${it.message}")
    }.getOrDefault(false)

    fun unregisterNotificationListenerAsSystemService(
        listener: android.service.notification.NotificationListenerService,
    ) {
        runCatching {
            val m = android.service.notification.NotificationListenerService::class.java.getMethod(
                "unregisterAsSystemService"
            )
            m.invoke(listener)
        }
    }

    fun setForceUseSpeaker(useSpeaker: Boolean) {
        runCatching {
            val cls = Class.forName("android.media.AudioSystem")
            val m = cls.getMethod(
                "setForceUse",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
            // FOR_COMMUNICATION = 0, FORCE_NONE = 0, FORCE_SPEAKER = 1
            m.invoke(null, 0, if (useSpeaker) 1 else 0)
        }
    }
}
