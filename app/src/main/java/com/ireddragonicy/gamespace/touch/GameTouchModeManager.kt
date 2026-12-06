/*
 * Copyright (C) 2025-2026 AxionOS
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

package com.ireddragonicy.gamespace.touch

import android.content.Context
import android.provider.Settings
import android.util.Log

/**
 * Manages game touch mode lifecycle for GameSpace sessions.
 *
 * Integrates with [XiaomiTouchFeatureClient] to activate/deactivate
 * touch optimizations when games are started/stopped via GameSpace.
 *
 * Features managed:
 * - HTSR (High Touch Sampling Rate)
 * - Super Touch (enhanced touch tracking)
 * - First Frame Boost (reduced first-touch latency)
 * - Hot Area (per-game touch zones)
 * - Game Vibration (4D haptics)
 * - Freeform window touch mode
 *
 * Usage:
 * ```kotlin
 * val manager = GameTouchModeManager(context)
 * manager.onGameStart("com.example.game")
 * // ... game session ...
 * manager.onGameStop()
 * ```
 *
 * All settings are persisted via Settings.System under the "gamespace_touch_*" namespace.
 */
class GameTouchModeManager(private val context: Context) {

    companion object {
        private const val TAG = "GameTouchModeManager"

        // Settings.System keys for user-configurable touch features
        const val KEY_HTSR_ENABLED = "gamespace_touch_htsr"
        const val KEY_SUPER_TOUCH_ENABLED = "gamespace_touch_super_touch"
        const val KEY_SUPER_TOUCH_LEVEL = "gamespace_touch_super_touch_level"
        const val KEY_FIRST_FRAME_BOOST = "gamespace_touch_first_frame_boost"
        const val KEY_GAME_VIBRATION = "gamespace_touch_vibration"
        const val KEY_HOT_AREA_ENABLED = "gamespace_touch_hot_area"
        private const val SYSTEM_KEY_TOUCH_POLLING_RATE = "touch_polling_rate"
    }

    private val client = XiaomiTouchFeatureClient
    private var currentPackage: String? = null
    private var isSessionActive = false
    private var savedSystemTouchPollingRate: Int? = null

    /** Whether the Xiaomi touch feature HAL is available */
    val isHalAvailable: Boolean
        get() = client.isAvailable

    // ──────────────────────────────────────────────────────────────────
    // Settings helpers
    // ──────────────────────────────────────────────────────────────────

    private fun getBoolSetting(key: String, default: Boolean = true): Boolean {
        return com.ireddragonicy.gamespace.root.GameSpacePrefs.getInt(
            context, key, if (default) 1 else 0
        ) == 1
    }

    private fun getIntSetting(key: String, default: Int): Int {
        return com.ireddragonicy.gamespace.root.GameSpacePrefs.getInt(context, key, default)
    }

    private fun getPerAppBoolSetting(key: String, packageName: String, default: Boolean): Boolean {
        val json = com.ireddragonicy.gamespace.root.GameSpacePrefs.getString(context, key) ?: return default
        return try { org.json.JSONObject(json).optBoolean(packageName, default) } catch (e: Exception) { default }
    }

    private fun getPerAppIntSetting(key: String, packageName: String, default: Int): Int {
        val json = com.ireddragonicy.gamespace.root.GameSpacePrefs.getString(context, key) ?: return default
        return try { org.json.JSONObject(json).optInt(packageName, default) } catch (e: Exception) { default }
    }

    private fun setSystemTouchPollingRate(enabled: Boolean) {
        if (savedSystemTouchPollingRate == null) {
            savedSystemTouchPollingRate = com.ireddragonicy.gamespace.root.GameSpacePrefs.getSystemInt(
                context, SYSTEM_KEY_TOUCH_POLLING_RATE, 0
            )
        }
        val target = if (enabled) 1 else 0
        com.ireddragonicy.gamespace.root.GameSpacePrefs.putSystemInt(
            context, SYSTEM_KEY_TOUCH_POLLING_RATE, target
        )
    }

    private fun restoreSystemTouchPollingRate() {
        val saved = savedSystemTouchPollingRate ?: return
        savedSystemTouchPollingRate = null
        com.ireddragonicy.gamespace.root.GameSpacePrefs.putSystemInt(
            context, SYSTEM_KEY_TOUCH_POLLING_RATE, saved
        )
    }

    // ──────────────────────────────────────────────────────────────────
    // Session lifecycle
    // ──────────────────────────────────────────────────────────────────

    fun onGameStart(packageName: String) {
        currentPackage = packageName
        isSessionActive = true

        if (client.isAvailable) {
            client.setModePackageName(XiaomiTouchFeatureClient.MODE_GAME_PACKAGE_NAME, packageName)
            client.setTouchMode(XiaomiTouchFeatureClient.MODE_GAME_START, 1)
        } else {
            Log.w(TAG, "Touch feature HAL not available, using AOSPA touch_polling_rate only")
        }
        applyUserSettings()

        Log.i(TAG, "Game touch session started: $packageName")
    }

    fun onGameStop() {
        if (!isSessionActive) return

        restoreSystemTouchPollingRate()

        if (client.isAvailable) {
            client.setTouchMode(XiaomiTouchFeatureClient.MODE_GAME_START, 0)
            client.setTouchMode(XiaomiTouchFeatureClient.MODE_DYNAMIC_RATE_APPS, 0)

            client.setSuperTouch(false)
            client.setFirstFrameBoost(false)
            client.setGameVibration(false)
            client.setHotAreaAppSet(false)
            client.setHotAreaAdaptive(false)
            client.setFreeformMode(false)
        }

        currentPackage = null
        isSessionActive = false
        Log.i(TAG, "Game touch session stopped")
    }

    fun applyUserSettings() {
        if (!isSessionActive) return

        val htsrEnabled = getBoolSetting(KEY_HTSR_ENABLED, true)
        setSystemTouchPollingRate(htsrEnabled)

        if (!client.isAvailable) return

        client.setTouchMode(XiaomiTouchFeatureClient.MODE_DYNAMIC_RATE_APPS, if (htsrEnabled) 1 else 0)

        val superTouchEnabled = getBoolSetting(KEY_SUPER_TOUCH_ENABLED, true)
        val superTouchLevel = getIntSetting(KEY_SUPER_TOUCH_LEVEL, 100)
        client.setSuperTouch(superTouchEnabled, superTouchLevel)

        if (superTouchEnabled) {
            client.setTouchMode(XiaomiTouchFeatureClient.MODE_GAME_SUPER_CORE,
                XiaomiTouchFeatureClient.SUPER_CORE_VSYNCBUFFER_ON)
            client.setTouchMode(XiaomiTouchFeatureClient.MODE_GAME_SUPER_CORE,
                XiaomiTouchFeatureClient.SUPER_CORE_PENDINGBUFFER_ON)
            client.setTouchMode(XiaomiTouchFeatureClient.MODE_GAME_SUPER_CORE,
                XiaomiTouchFeatureClient.SUPER_CORE_DYNAMIC_DROPBUFFER_ON)
        }

        client.setFirstFrameBoost(getBoolSetting(KEY_FIRST_FRAME_BOOST, true))
        client.setGameVibration(getBoolSetting(KEY_GAME_VIBRATION, false))

        val hotAreaEnabled = getBoolSetting(KEY_HOT_AREA_ENABLED, true)
        client.setHotAreaAppSet(hotAreaEnabled)
        client.setHotAreaAdaptive(hotAreaEnabled)

        currentPackage?.let { pkg ->
            val superReport = getPerAppBoolSetting("gamespace_touch_super_report", pkg, true)
            client.setTouchMode(XiaomiTouchFeatureClient.MODE_SUPER_REPORT_RATE, if (superReport) 1 else 0)

            val expertMode = getPerAppBoolSetting("gamespace_touch_expert_mode", pkg, false)
            if (expertMode) {
                val preset = getPerAppIntSetting("gamespace_touch_expert_preset", pkg, 1)
                client.setTouchMode(XiaomiTouchFeatureClient.MODE_EXPERT_PRESET, preset)
            } else {
                client.setTouchMode(XiaomiTouchFeatureClient.MODE_EXPERT_PRESET, 0)
                client.setTouchMode(XiaomiTouchFeatureClient.MODE_TUNE_TOUCH_UP_THRESHOLD, getPerAppIntSetting("gamespace_touch_threshold", pkg, 2))
                client.setTouchMode(XiaomiTouchFeatureClient.MODE_TUNE_JITTER_TOLERANCE, getPerAppIntSetting("gamespace_touch_tolerance", pkg, 2))
                client.setTouchMode(XiaomiTouchFeatureClient.MODE_TUNE_AIM_SENSITIVITY, getPerAppIntSetting("gamespace_touch_aim_sens", pkg, 2))
                client.setTouchMode(XiaomiTouchFeatureClient.MODE_TUNE_TAP_STABILITY, getPerAppIntSetting("gamespace_touch_tap_stab", pkg, 2))
                client.setTouchMode(XiaomiTouchFeatureClient.MODE_TUNE_EDGE_FILTER, getPerAppIntSetting("gamespace_touch_edge_filter", pkg, 2))
            }
        }

        Log.d(TAG, "Applied touch settings: " +
            "htsr=$htsrEnabled, " +
            "superTouch=$superTouchEnabled(lv=$superTouchLevel), " +
            "firstFrame=${getBoolSetting(KEY_FIRST_FRAME_BOOST)}, " +
            "vibration=${getBoolSetting(KEY_GAME_VIBRATION, false)}, " +
            "hotArea=$hotAreaEnabled"
        )
    }

    // ──────────────────────────────────────────────────────────────────
    // Individual toggle methods (for GamePanel UI)
    // ──────────────────────────────────────────────────────────────────

    fun toggleHTSR(enabled: Boolean) {
        com.ireddragonicy.gamespace.root.GameSpacePrefs.putInt(context, KEY_HTSR_ENABLED, if (enabled) 1 else 0)
        if (isSessionActive) {
            setSystemTouchPollingRate(enabled)
            if (client.isAvailable) {
                client.setTouchMode(XiaomiTouchFeatureClient.MODE_DYNAMIC_RATE_APPS, if (enabled) 1 else 0)
            }
        }
    }

    fun toggleSuperTouch(enabled: Boolean) {
        com.ireddragonicy.gamespace.root.GameSpacePrefs.putInt(context, KEY_SUPER_TOUCH_ENABLED, if (enabled) 1 else 0)
        if (isSessionActive) {
            val level = getIntSetting(KEY_SUPER_TOUCH_LEVEL, 100)
            client.setSuperTouch(enabled, level)
            client.setTouchMode(XiaomiTouchFeatureClient.MODE_GAME_SUPER_CORE,
                if (enabled) XiaomiTouchFeatureClient.SUPER_CORE_VSYNCBUFFER_ON
                else XiaomiTouchFeatureClient.SUPER_CORE_VSYNCBUFFER_OFF)
            client.setTouchMode(XiaomiTouchFeatureClient.MODE_GAME_SUPER_CORE,
                if (enabled) XiaomiTouchFeatureClient.SUPER_CORE_PENDINGBUFFER_ON
                else XiaomiTouchFeatureClient.SUPER_CORE_PENDINGBUFFER_OFF)
            client.setTouchMode(XiaomiTouchFeatureClient.MODE_GAME_SUPER_CORE,
                if (enabled) XiaomiTouchFeatureClient.SUPER_CORE_DYNAMIC_DROPBUFFER_ON
                else XiaomiTouchFeatureClient.SUPER_CORE_DYNAMIC_DROPBUFFER_OFF)
        }
    }

    fun setSuperTouchLevel(level: Int) {
        val clamped = level.coerceIn(0, 100)
        com.ireddragonicy.gamespace.root.GameSpacePrefs.putInt(context, KEY_SUPER_TOUCH_LEVEL, clamped)
        if (isSessionActive && getBoolSetting(KEY_SUPER_TOUCH_ENABLED, false)) {
            client.setTouchMode(XiaomiTouchFeatureClient.MODE_SUPER_TOUCH_LEVEL, clamped)
        }
    }

    fun toggleFirstFrameBoost(enabled: Boolean) {
        com.ireddragonicy.gamespace.root.GameSpacePrefs.putInt(context, KEY_FIRST_FRAME_BOOST, if (enabled) 1 else 0)
        if (isSessionActive) {
            client.setFirstFrameBoost(enabled)
        }
    }

    fun toggleGameVibration(enabled: Boolean) {
        com.ireddragonicy.gamespace.root.GameSpacePrefs.putInt(context, KEY_GAME_VIBRATION, if (enabled) 1 else 0)
        if (isSessionActive) {
            client.setGameVibration(enabled)
        }
    }

    fun toggleHotArea(enabled: Boolean) {
        com.ireddragonicy.gamespace.root.GameSpacePrefs.putInt(context, KEY_HOT_AREA_ENABLED, if (enabled) 1 else 0)
        if (isSessionActive) {
            client.setHotAreaAppSet(enabled)
            client.setHotAreaAdaptive(enabled)
        }
    }

    /**
     * Notify that the game entered freeform/multi-window mode.
     */
    fun onFreeformModeChanged(inFreeform: Boolean) {
        if (isSessionActive) {
            client.setFreeformMode(inFreeform)
        }
    }

    /**
     * Notify game scene change (for scene-aware touch tuning).
     */
    fun onGameSceneChanged(sceneId: Int) {
        if (isSessionActive) {
            client.setGameScene(sceneId)
        }
    }
}
