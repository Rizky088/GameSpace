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
package com.ireddragonicy.gamespace.gamebar.brightness

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.hardware.display.BrightnessInfo
import android.hardware.display.DisplayManager
import android.provider.Settings
import android.view.Display
import com.android.settingslib.display.BrightnessUtils.*
import com.ireddragonicy.gamespace.root.FrameworkCompat
import com.ireddragonicy.gamespace.root.GameSpacePrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BrightnessRepository @Inject constructor(private val context: Context) {

    private val contentResolver: ContentResolver = context.contentResolver
    private val displayManager: DisplayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val display: Display?
        get() = runCatching { context.display }.getOrNull()
            ?: displayManager.getDisplay(Display.DEFAULT_DISPLAY)

    private val _brightnessInfo = MutableStateFlow<BrightnessInfo?>(null)
    val brightnessInfo: StateFlow<BrightnessInfo?> = _brightnessInfo

    private val _isAuto = MutableStateFlow<Boolean?>(null)
    val isAuto: StateFlow<Boolean?> = _isAuto

    private var observerRegistered = false
    private var observer: ContentObserver? = null

    fun refresh() {
        _isAuto.value = GameSpacePrefs.getSystemInt(
            context,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
        ) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC

        _brightnessInfo.value = FrameworkCompat.getBrightnessInfo(display)
    }

    fun setBrightness(percent: Float) {
        val clampedPct = percent.coerceIn(0f, 1f)
        val info = _brightnessInfo.value
        val linear = if (info != null) {
            val gamma = GAMMA_SPACE_MIN + clampedPct * (GAMMA_SPACE_MAX - GAMMA_SPACE_MIN)
            convertGammaToLinearFloat(
                gamma.toInt(),
                info.brightnessMinimum,
                info.brightnessMaximum,
            ).coerceIn(0f, 1f)
        } else {
            clampedPct
        }

        val id = display?.displayId ?: Display.DEFAULT_DISPLAY
        val applied = FrameworkCompat.setBrightness(displayManager, id, linear)
        if (!applied) {
            val intVal = (linear * 255f).toInt().coerceIn(1, 255)
            GameSpacePrefs.putSystemInt(context, Settings.System.SCREEN_BRIGHTNESS, intVal)
        }
    }

    fun setAutoMode(enabled: Boolean) {
        GameSpacePrefs.putSystemInt(
            context,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            if (enabled) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
            else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
        )
        refresh()
    }

    fun start() {
        if (observerRegistered) return
        observerRegistered = true
        observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                refresh()
            }
        }

        runCatching {
            contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS),
                false, observer!!
            )
            contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS_MODE),
                false, observer!!
            )
        }
        refresh()
    }

    fun dispose() {
        if (!observerRegistered || observer == null) return
        observerRegistered = false
        runCatching { contentResolver.unregisterContentObserver(observer!!) }
    }
}
