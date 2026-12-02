/*
 * Copyright (C) 2021 Chaldeaprjkt
 *               2022-2026 crDroid Android Project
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
package com.ireddragonicy.gamespace.data

import android.annotation.SuppressLint
import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import com.ireddragonicy.gamespace.root.GameSpacePrefs
import com.ireddragonicy.gamespace.thermal.ThermalProfiles
import com.ireddragonicy.gamespace.utils.GameModeUtils
import javax.inject.Inject

class SystemSettings @Inject constructor(
    private val context: Context,
    private val gameModeUtils: GameModeUtils
) {

    private val wakelock = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.FULL_WAKE_LOCK, "GameSpace")

    var headsup
        get() = GameSpacePrefs.getGlobalInt(context, "heads_up_notifications_enabled", 1) == 1
        set(it) {
            GameSpacePrefs.putGlobalInt(context, "heads_up_notifications_enabled", it.toInt())
        }

    var autoBrightness
        get() = GameSpacePrefs.getSystemInt(
            context,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC,
        ) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        set(auto) {
            GameSpacePrefs.putSystemInt(
                context,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                if (auto) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
            )
        }

    var statusbarBrightness
        get() = GameSpacePrefs.getSystemInt(context, "status_bar_brightness_control", 0) == 1
        set(value) {
            GameSpacePrefs.putSystemInt(context, "status_bar_brightness_control", value.toInt())
        }

    var bypassChargeEnabled
        get() = GameSpacePrefs.getInt(context, ThermalProfiles.KEY_BYPASS_CHARGING, 0) == 1
        set(value) {
            GameSpacePrefs.putInt(context, ThermalProfiles.KEY_BYPASS_CHARGING, value.toInt())
        }

    var stayAwake: Boolean
        get() = wakelock.isHeld
        @SuppressLint("WakelockTimeout")
        set(enable) {
            if (enable) {
                if (!wakelock.isHeld) wakelock.acquire()
            } else {
                if (wakelock.isHeld) wakelock.release()
            }
        }

    var threeScreenshot
        get() = GameSpacePrefs.getSystemInt(context, "three_finger_gesture", 0)
        set(value) {
            GameSpacePrefs.putSystemInt(context, "three_finger_gesture", value)
        }

    var userGames
        get() = GameSpacePrefs.getString(context, "gamespace_game_list")
            ?.split(";")
            ?.toList()?.filter { it.isNotEmpty() }
            ?.map { UserGame.fromSettings(it) } ?: emptyList()
        set(games) {
            GameSpacePrefs.putString(
                context,
                "gamespace_game_list",
                if (games.isEmpty()) "" else games.joinToString(";") { it.toString() },
            )
            gameModeUtils.setupBatteryMode(games.isNotEmpty())
        }

    var autoGameDetect
        get() = GameSpacePrefs.getInt(context, "gamespace_auto_game_detect", 1) == 1
        set(value) {
            GameSpacePrefs.putInt(context, "gamespace_auto_game_detect", value.toInt())
        }

    var pulseBassHaptics
        get() = GameSpacePrefs.getSecureInt(context, "pulse_bass_haptics", 0)
        set(value) {
            GameSpacePrefs.putSecureInt(context, "pulse_bass_haptics", value)
        }

    private fun Boolean.toInt() = if (this) 1 else 0
}
