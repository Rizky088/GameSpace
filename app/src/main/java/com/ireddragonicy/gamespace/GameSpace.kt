/*
 * Copyright (C) 2021 Chaldeaprjkt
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
package com.ireddragonicy.gamespace

import android.app.Application
import android.content.Context
import android.content.Intent
import android.util.Log
import com.ireddragonicy.gamespace.gamebar.GameSpaceService
import com.ireddragonicy.gamespace.root.GameSpacePrefs
import com.ireddragonicy.gamespace.thermal.ThermalController
import dagger.hilt.android.HiltAndroidApp
import org.lsposed.hiddenapibypass.HiddenApiBypass
import javax.inject.Inject

@HiltAndroidApp
class GameSpace : Application() {

    private val TAG = "GameSpace"

    /**
     * Thermal & charging control plane started with the application process
     * so profile and bypass-charging policy stay live whenever GameSpace runs.
     */
    @Inject lateinit var thermalController: ThermalController

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        runCatching {
            HiddenApiBypass.addHiddenApiExemptions("")
        }.onFailure {
            Log.w(TAG, "HiddenApiBypass initialization skipped: ${it.message}")
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Application created")
        GameSpacePrefs.init(this)
        thermalController.start()
        startGameSpaceService()
    }

    fun startGameSpaceService() {
        try {
            val intent = Intent(this, GameSpaceService::class.java)
            startForegroundService(intent)
            Log.i(TAG, "GameSpaceService started")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start GameSpaceService", e)
        }
    }
}
