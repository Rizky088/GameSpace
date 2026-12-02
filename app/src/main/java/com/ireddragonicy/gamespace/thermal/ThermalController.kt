/*
 * Copyright (C) 2026 IRedDragonICY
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
package com.ireddragonicy.gamespace.thermal

import android.app.ActivityManager
import android.app.IProcessObserver
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Handler
import android.os.HandlerThread
import android.provider.Settings
import android.util.Log
import com.ireddragonicy.gamespace.device.DeviceProfiles
import com.ireddragonicy.gamespace.root.FrameworkCompat
import com.ireddragonicy.gamespace.root.GameSpacePrefs
import com.ireddragonicy.gamespace.root.RootShell
import com.ireddragonicy.gamespace.thermal.custom.CustomThermalProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Thermal & charging control plane inside GameSpace (Magisk/priv-app port).
 *
 * Drives stock Xiaomi `mi_thermald` via `/sys/class/thermal/thermal_message/sconfig`,
 * controls true bypass charging via `/sys/class/qcom-battery/charging_suspend_battery`
 * (with fallback to xm_power/input_suspend), manages charging current limits, HBM,
 * DC dimming, and runs an integrated 1 Hz custom thermal curve loop whenever a
 * user-defined custom profile (`index >= 1000`) is active.
 */
@Singleton
class ThermalController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val perfTuner: PerfTuner,
) {
    private val thread = HandlerThread("GameSpaceThermal").apply { start() }
    private val handler = Handler(thread.looper)
    private val resolver = context.contentResolver

    // ── Cached settings ─────────────────────────────────────────────────────
    private var thermalProfile = 0
    private var tempLimit = ThermalProfiles.DEFAULT_TEMP_LIMIT_DECI_C
    private var tempOffset = 0 // Feature B: aggressiveness headroom, signed deci-°C
    private var chargeMaxWatt = ThermalProfiles.MAX_WATT
    private var chargeMinWatt = ThermalProfiles.MIN_WATT
    private val appProfiles = HashMap<String, Int>()

    // ── Applied state ───────────────────────────────────────────────────────
    private var foregroundPackage = ""
    private var activeProfileIndex = -1
    private var appliedSconfig = -1
    private var originalSconfig = -1
    private var originalBattChargeCurr = 5_000_000
    private var appliedMaxUa = -1
    private var gameBoostActive = false
    private var customSeq = 0L
    private var screenOn = true

    // ── Built-in 1 Hz custom thermal curve engine ───────────────────────────
    private var activeCustomProfile: CustomThermalProfile? = null
    private val activeCpuThrottleLevel = IntArray(4) { -1 }
    private val lastWrittenCpuMax = LongArray(4) { -1L }
    private var activeGpuThrottleLevel = -1
    private var lastWrittenGpuMaxHz = -1L

    private val customThermalTick = object : Runnable {
        override fun run() {
            val profile = activeCustomProfile ?: return
            runCatching { tickCustomThermal(profile) }
                .onFailure { Log.w(TAG, "Custom thermal tick error: ${it.message}") }
            val delayMs = if (screenOn) 1_000L else 3_000L
            handler.postDelayed(this, delayMs)
        }
    }

    // ── Battery saver integration ───────────────────────────────────────────
    private var batterySaverActive = false
    private var savedProfileBeforeBatterySaver = -1
    private var savedPeakRefreshRate = 144f

    // ── HBM / DC dimming state ──────────────────────────────────────────────
    private var hbmActive = false
    private var savedBrightness = 128
    private var savedAutoBrightness = 0
    private var hbmTimeoutMinutes = 5
    private var dcDimmingActive = false

    private val hbmTimeoutRunnable = Runnable {
        if (hbmActive) {
            Log.i(TAG, "HBM auto-timeout after $hbmTimeoutMinutes minutes")
            GameSpacePrefs.putInt(context, ThermalProfiles.KEY_HBM_ENABLED, 0)
        }
    }

    private val prefListener: (String) -> Unit = { key ->
        if (key in OBSERVED_PREF_KEYS) {
            handler.post { onSettingChanged(key) }
        }
    }

    @Volatile
    private var started = false

    /** Idempotent — called from the Application once the process is up. */
    fun start() {
        if (started) return
        started = true
        handler.post { init() }
    }

    /** Called by GameSpaceService whenever foreground app changes (works even without IProcessObserver). */
    fun onForegroundPackage(packageName: String) {
        if (packageName.isEmpty()) return
        handler.post { handleForegroundPackage(packageName) }
    }

    /** Apply a custom profile directly (e.g., from CustomProfileEditor "Test now" / "Apply"). */
    fun applyCustomProfileDirect(profile: CustomThermalProfile) {
        handler.post { activateCustomProfile(profile, customIndex = -1) }
    }

    private fun init() {
        Log.i(TAG, "ThermalController starting (Magisk/sheng control plane)")

        originalSconfig = KernelNodeIO.readInt(ThermalNodes.SCONFIG) ?: 0
        originalBattChargeCurr = KernelNodeIO.readInt(ThermalNodes.BATT_CONST_CHG_CURR)
            ?.takeIf { it > 500_000 } ?: 5_000_000

        // Clear stale powersave_mode if Battery Saver is off after a crash/reboot
        val lowPower = GameSpacePrefs.getGlobalInt(context, Settings.Global.LOW_POWER_MODE, 0) == 1
        if (!lowPower && KernelNodeIO.read(ThermalNodes.POWERSAVE_MODE) == "1") {
            KernelNodeIO.write(ThermalNodes.POWERSAVE_MODE, "0")
            Log.w(TAG, "Cleared stale powersave_mode=1 (Battery Saver is OFF)")
        }

        loadSettings()
        loadAppProfiles()
        registerForegroundObserver()
        registerObservers()
        registerScreenStateReceiver()
        registerChargerReceiver()

        // Prime thermal properties (compatible if mi_thermal_engine is present)
        RootShell.setProp(ThermalProfiles.PROP_TEMP_LIMIT, tempLimit.toString())
        RootShell.setProp(
            ThermalProfiles.PROP_MAX_FCC,
            (chargeMaxWatt * ThermalProfiles.UA_PER_WATT).toString()
        )
        RootShell.setProp(
            ThermalProfiles.PROP_MIN_FCC,
            (chargeMinWatt * ThermalProfiles.UA_PER_WATT).toString()
        )
        RootShell.setProp(ThermalProfiles.PROP_TEMP_OFFSET, tempOffset.toString())

        applyAll()
    }

    // ── Settings loading ────────────────────────────────────────────────────

    private fun loadSettings() {
        thermalProfile = GameSpacePrefs.getInt(context, ThermalProfiles.KEY_THERMAL_PROFILE, 0)
        tempLimit = GameSpacePrefs.getInt(
            context, ThermalProfiles.KEY_TEMP_LIMIT, ThermalProfiles.DEFAULT_TEMP_LIMIT_DECI_C
        )
        chargeMaxWatt = GameSpacePrefs.getInt(
            context, ThermalProfiles.KEY_CHARGE_MAX_WATT, ThermalProfiles.MAX_WATT
        ).coerceIn(ThermalProfiles.MIN_WATT, ThermalProfiles.MAX_WATT)
        chargeMinWatt = GameSpacePrefs.getInt(
            context, ThermalProfiles.KEY_CHARGE_MIN_WATT, ThermalProfiles.MIN_WATT
        ).coerceIn(ThermalProfiles.MIN_WATT, chargeMaxWatt)
        if (tempLimit !in 250..480) tempLimit = ThermalProfiles.DEFAULT_TEMP_LIMIT_DECI_C
        if (!ThermalProfiles.isValidIndex(thermalProfile)) thermalProfile = 0
        tempOffset = GameSpacePrefs.getInt(context, ThermalProfiles.KEY_TEMP_OFFSET, 0)
            .coerceIn(-150, 150) // ±15.0°C in deci-°C
    }

    private fun loadAppProfiles() {
        appProfiles.clear()
        val json = GameSpacePrefs.getString(context, ThermalProfiles.KEY_APP_PROFILES) ?: return
        if (json.isEmpty()) return
        try {
            val obj = JSONObject(json)
            obj.keys().forEach { pkg ->
                val idx = obj.getInt(pkg)
                if (ThermalProfiles.isValidIndex(idx)) appProfiles[pkg] = idx
            }
            Log.i(TAG, "Loaded ${appProfiles.size} per-app profiles")
        } catch (e: JSONException) {
            Log.e(TAG, "Failed to parse app profiles JSON", e)
        }
    }

    // ── Foreground app detection ────────────────────────────────────────────

    private fun registerForegroundObserver() {
        val registered = FrameworkCompat.registerProcessObserver(
            object : IProcessObserver.Stub() {
                override fun onProcessStarted(
                    pid: Int, processUid: Int, packageUid: Int,
                    packageName: String?, processName: String?,
                ) = Unit

                override fun onForegroundActivitiesChanged(
                    pid: Int, uid: Int, foregroundActivities: Boolean,
                ) {
                    if (foregroundActivities) handler.post { onForegroundChanged(uid) }
                }

                override fun onForegroundServicesChanged(
                    pid: Int, uid: Int, serviceTypes: Int,
                ) = Unit

                override fun onProcessDied(pid: Int, uid: Int) = Unit
            }
        )
        if (registered) {
            Log.i(TAG, "Foreground observer registered for per-app profiles")
        } else {
            Log.i(TAG, "Using GameSpaceService foreground callbacks for per-app thermal profiles")
        }
    }

    @Suppress("DEPRECATION")
    private fun onForegroundChanged(uid: Int) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        val topPackage = runCatching {
            am.getRunningTasks(1).firstOrNull()?.topActivity?.packageName
        }.getOrNull() ?: return
        handleForegroundPackage(topPackage)
    }

    private fun handleForegroundPackage(topPackage: String) {
        val profileIdx = appProfiles[topPackage]

        if (topPackage != foregroundPackage) {
            foregroundPackage = topPackage
            if (!batterySaverActive) {
                if (profileIdx != null) {
                    applyProfileIndex(profileIdx)
                    Log.i(TAG, "App foreground: $topPackage → profile index $profileIdx")
                } else {
                    applyGlobalProfile()
                    Log.i(TAG, "App foreground: $topPackage → global profile")
                }
            }
        } else {
            // Re-apply if the configuration was changed dynamically
            if (!batterySaverActive && profileIdx != null && activeProfileIndex != profileIdx) {
                applyProfileIndex(profileIdx)
            }
        }
    }

    // ── Apply logic ─────────────────────────────────────────────────────────

    private fun applyAll() {
        if (!batterySaverActive) applyGlobalProfile()
        applyTempLimit()
        applyTempOffset()
        applyChargeSpeed()
        applyBypassCharging()
        applyHbm()
        applyDcDimming()
    }

    private fun applyGlobalProfile() = applyProfileIndex(thermalProfile)

    /** Single entry point: applies built-in or custom (>= 1000) profiles. */
    private fun applyProfileIndex(index: Int) {
        if (index >= ThermalProfiles.CUSTOM_PROFILE_BASE) {
            val customIdx = index - ThermalProfiles.CUSTOM_PROFILE_BASE
            if (!applyCustomProfileByIndex(customIdx)) {
                Log.w(TAG, "Custom profile #$customIdx not found, falling back to Default")
                applySconfig(1)
            }
        } else {
            stopCustomThermalLoop(restoreHardwareLimits = true)
            applySconfig(index)
        }
    }

    private fun applySconfig(profileIndex: Int) {
        val sconfig = ThermalProfiles.PROFILE_SCONFIG[profileIndex]

        if (sconfig == -1) { // Auto → restore original
            if (appliedSconfig != -1 && originalSconfig >= 0) {
                KernelNodeIO.write(ThermalNodes.SCONFIG, originalSconfig)
                KernelNodeIO.write(ThermalNodes.POWERSAVE_MODE, "0")
                appliedSconfig = -1
                activeProfileIndex = -1
                applyGameBoost(false)
                RootShell.setProp(ThermalProfiles.PROP_SS_PROFILE, "default")
                Log.i(TAG, "Auto → restored sconfig=$originalSconfig ss=default")
            }
            return
        }

        val targetSconfig = if (sconfig == -2) 0 else sconfig
        val powersave = sconfig == -2

        if (targetSconfig != appliedSconfig || activeProfileIndex != profileIndex) {
            KernelNodeIO.write(ThermalNodes.SCONFIG, targetSconfig)
            KernelNodeIO.write(ThermalNodes.POWERSAVE_MODE, powersave)
            appliedSconfig = targetSconfig
            activeProfileIndex = profileIndex

            val ssName = ThermalProfiles.PROFILE_SS_NAMES[profileIndex]
            RootShell.setProp(ThermalProfiles.PROP_SS_PROFILE, ssName)

            val boost = ThermalProfiles.isGamingSconfig(sconfig)
            applyGameBoost(boost)

            Log.i(
                TAG, "Profile: ${ThermalProfiles.PROFILE_NAMES[profileIndex]}" +
                    " (sconfig=$targetSconfig ss=$ssName" +
                    (if (powersave) " +powersave" else "") +
                    (if (boost) " +gameBoost" else "") + ")"
            )
        }
    }

    /**
     * Apply a user-created custom profile by array index.
     * Writes chunked properties (if mi_thermal_engine is present) AND runs the
     * integrated 1 Hz custom thermal curve engine on devices running stock mi_thermald.
     */
    private fun applyCustomProfileByIndex(arrayIndex: Int): Boolean {
        val json = GameSpacePrefs.getString(context, ThermalProfiles.KEY_CUSTOM_PROFILES) ?: return false
        if (json.isEmpty()) return false

        return try {
            val profiles = JSONArray(json)
            if (arrayIndex < 0 || arrayIndex >= profiles.length()) return false
            val profileObj = profiles.getJSONObject(arrayIndex)
            val parsed = CustomThermalProfile.fromJson(profileObj)
            activateCustomProfile(parsed, arrayIndex)
            true
        } catch (e: JSONException) {
            Log.e(TAG, "Failed to apply custom profile #$arrayIndex", e)
            false
        }
    }

    private fun activateCustomProfile(profile: CustomThermalProfile, customIndex: Int) {
        val profileObj = profile.toJson()
        val clusters = profileObj.getJSONArray("clusters").toString()
        val chunks = clusters.chunked(ThermalProfiles.PROP_CHUNK_SIZE)
        if (chunks.size <= ThermalProfiles.PROP_CHUNK_MAX) {
            chunks.forEachIndexed { i, chunk ->
                RootShell.setProp("${ThermalProfiles.PROP_CUSTOM_CHUNK_PREFIX}$i", chunk)
            }
            RootShell.setProp(ThermalProfiles.PROP_CUSTOM_GPU, serializeGpu(profileObj))
            RootShell.setProp(ThermalProfiles.PROP_CUSTOM_MON, serializeMonitor(profileObj))
            RootShell.setProp(ThermalProfiles.PROP_CUSTOM_SIC, serializeSic(profileObj))
            RootShell.setProp(ThermalProfiles.PROP_CUSTOM_COUNT, chunks.size.toString())
            RootShell.setProp(ThermalProfiles.PROP_CUSTOM_SEQ, (++customSeq).toString())
            RootShell.setProp(ThermalProfiles.PROP_SS_PROFILE, "custom")
        }

        val customSconfig = ThermalProfiles.PROFILE_SCONFIG[ThermalProfiles.PROFILE_PERFORMANCE]
        KernelNodeIO.write(ThermalNodes.SCONFIG, customSconfig)
        KernelNodeIO.write(ThermalNodes.POWERSAVE_MODE, "0")
        appliedSconfig = customSconfig
        if (customIndex >= 0) {
            activeProfileIndex = ThermalProfiles.CUSTOM_PROFILE_BASE + customIndex
        }
        applyGameBoost(true)

        // Start built-in 1 Hz curve loop
        stopCustomThermalLoop(restoreHardwareLimits = false)
        activeCustomProfile = profile
        activeCpuThrottleLevel.fill(-1)
        lastWrittenCpuMax.fill(-1L)
        activeGpuThrottleLevel = -1
        lastWrittenGpuMaxHz = -1L

        if (profile.sic.maxFccUa > 0L) {
            applyChargeLimitUa(profile.sic.maxFccUa.toInt())
        }

        handler.post(customThermalTick)
        Log.i(TAG, "Custom profile '${profile.name}' active (built-in 1 Hz curve engine)")
    }

    private fun stopCustomThermalLoop(restoreHardwareLimits: Boolean) {
        val wasActive = activeCustomProfile != null
        activeCustomProfile = null
        handler.removeCallbacks(customThermalTick)
        if (wasActive && restoreHardwareLimits) {
            perfTuner.cpuClusters.forEach { cluster ->
                KernelNodeIO.write(ThermalNodes.cpuScalingMax(cluster.policyDir), cluster.hwMaxKhz)
            }
            val gpu = perfTuner.gpuInfo
            if (gpu.hwMaxHz > 0L) {
                KernelNodeIO.write(ThermalNodes.GPU_DEVFREQ_MAX, gpu.hwMaxHz)
                KernelNodeIO.write(ThermalNodes.GPU_MAX_CLOCK_MHZ, gpu.hwMaxHz / 1_000_000L)
            }
            activeCpuThrottleLevel.fill(-1)
            lastWrittenCpuMax.fill(-1L)
            activeGpuThrottleLevel = -1
            lastWrittenGpuMaxHz = -1L
        }
    }

    private fun tickCustomThermal(profile: CustomThermalProfile) {
        val dev = DeviceProfiles.get(context)
        val offsetMc = tempOffset * 100L // positive offset = more headroom before throttling

        val cpuTempMc = readMaxTempMc(dev.cpuTempPaths) ?: return
        val effectiveCpuMc = cpuTempMc - offsetMc

        perfTuner.cpuClusters.forEach { cluster ->
            val idx = cluster.index
            val levels = profile.clusters.getOrNull(idx)?.sortedBy { it.trigMc } ?: return@forEach
            if (levels.isEmpty()) return@forEach

            var curLevel = activeCpuThrottleLevel.getOrElse(idx) { -1 }
            // Step up if temperature exceeds higher trigger(s)
            while (curLevel + 1 < levels.size && effectiveCpuMc >= levels[curLevel + 1].trigMc) {
                curLevel++
            }
            // Step down if temperature cooled below current clear threshold
            while (curLevel >= 0 && effectiveCpuMc <= levels[curLevel].clrMc) {
                curLevel--
            }
            if (idx in activeCpuThrottleLevel.indices) {
                activeCpuThrottleLevel[idx] = curLevel
            }

            val targetKhz = if (curLevel >= 0) {
                levels[curLevel].freq.coerceIn(cluster.hwMinKhz, cluster.hwMaxKhz)
            } else {
                cluster.hwMaxKhz
            }
            if (idx in lastWrittenCpuMax.indices && lastWrittenCpuMax[idx] != targetKhz) {
                KernelNodeIO.write(ThermalNodes.cpuScalingMax(cluster.policyDir), targetKhz)
                lastWrittenCpuMax[idx] = targetKhz
            }
        }

        // GPU curve
        val gpuLevels = profile.gpuLevels.sortedBy { it.trigMc }
        val gpu = perfTuner.gpuInfo
        if (gpuLevels.isNotEmpty() && gpu.hwMaxHz > 0L) {
            val gpuTempMc = readMaxTempMc(dev.gpuTempPaths) ?: cpuTempMc
            val effectiveGpuMc = gpuTempMc - offsetMc
            var curGpu = activeGpuThrottleLevel
            while (curGpu + 1 < gpuLevels.size && effectiveGpuMc >= gpuLevels[curGpu + 1].trigMc) {
                curGpu++
            }
            while (curGpu >= 0 && effectiveGpuMc <= gpuLevels[curGpu].clrMc) {
                curGpu--
            }
            activeGpuThrottleLevel = curGpu
            val targetHz = if (curGpu >= 0) {
                (gpuLevels[curGpu].freq * 1_000_000L).coerceIn(gpu.hwMinHz, gpu.hwMaxHz)
            } else {
                gpu.hwMaxHz
            }
            if (lastWrittenGpuMaxHz != targetHz) {
                KernelNodeIO.write(ThermalNodes.GPU_DEVFREQ_MAX, targetHz)
                KernelNodeIO.write(ThermalNodes.GPU_MAX_CLOCK_MHZ, targetHz / 1_000_000L)
                lastWrittenGpuMaxHz = targetHz
            }
        }

        // Monitor backlight cap
        val mon = profile.monitor
        if (mon.backlightMc > 0L && mon.backlightCap in 1..255 && effectiveCpuMc >= mon.backlightMc) {
            val curBl = GameSpacePrefs.getSystemInt(context, Settings.System.SCREEN_BRIGHTNESS, 128)
            if (curBl > mon.backlightCap) {
                GameSpacePrefs.putSystemInt(context, Settings.System.SCREEN_BRIGHTNESS, mon.backlightCap)
            }
        }
    }

    private fun readMaxTempMc(paths: List<String>): Long? {
        var maxMc: Long? = null
        // Sample up to 6 zones per tick to keep 1 Hz CPU cost minimal
        for (path in paths.take(6)) {
            val raw = KernelNodeIO.readLong(path) ?: continue
            val mc = when {
                raw in 100..999 -> raw * 100L // deci-C -> mC
                raw in 1..99 -> raw * 1000L   // C -> mC
                raw in 1000..150_000 -> raw   // already mC
                else -> continue
            }
            if (maxMc == null || mc > maxMc) maxMc = mc
        }
        return maxMc
    }

    private fun serializeGpu(profile: JSONObject): String {
        val gpu = profile.optJSONArray("gpu") ?: return ""
        val sb = StringBuilder()
        val n = minOf(gpu.length(), ThermalProfiles.CUSTOM_GPU_MAX)
        for (i in 0 until n) {
            val lv = gpu.optJSONObject(i) ?: continue
            val trig = lv.optInt("trig")
            val freqMhz = lv.optInt("freq")
            if (trig <= 0 || freqMhz <= 0) continue
            if (sb.isNotEmpty()) sb.append(';')
            sb.append(trig).append(',').append(lv.optInt("clr")).append(',').append(freqMhz)
        }
        return sb.toString()
    }

    private fun serializeMonitor(profile: JSONObject): String {
        val m = profile.optJSONObject("monitor") ?: return ""
        return "${m.optInt("boost")},${m.optInt("hotplug")},${m.optInt("bl")},${m.optInt("blcap")}"
    }

    private fun serializeSic(profile: JSONObject): String {
        val s = profile.optJSONObject("sic") ?: return ""
        return "${s.optInt("target")},${s.optInt("maxfcc")}"
    }

    /**
     * Game boost: writes WALT sched_boost + thermal_message/boost on all Qualcomm
     * kernels, and conditionally writes migt/metis nodes only when those modules exist.
     */
    private fun applyGameBoost(enable: Boolean) {
        if (enable == gameBoostActive) return
        gameBoostActive = enable

        if (KernelNodeIO.exists(ThermalNodes.MIGT_FRAME_BOOST)) {
            KernelNodeIO.write(ThermalNodes.MIGT_FRAME_BOOST, enable)
            KernelNodeIO.write(ThermalNodes.MIGT_FLT_TARGET_FPS, if (enable) 120 else 0)
            KernelNodeIO.write(ThermalNodes.MIGT_FLT_PREBOOST, enable)
            KernelNodeIO.write(ThermalNodes.MIGT_GLK_DISABLE, !enable)
        }
        if (KernelNodeIO.exists(ThermalNodes.METIS_FBOOST)) {
            KernelNodeIO.write(ThermalNodes.METIS_FBOOST, enable)
        }
        KernelNodeIO.write(ThermalNodes.SCHED_BOOST, enable)
        KernelNodeIO.write(ThermalNodes.THERMAL_BOOST, enable)
        Log.i(TAG, "Game boost ${if (enable) "ENABLED" else "DISABLED"}")
    }

    private fun applyTempLimit() {
        RootShell.setProp(ThermalProfiles.PROP_TEMP_LIMIT, tempLimit.toString())
    }

    private fun applyTempOffset() {
        RootShell.setProp(ThermalProfiles.PROP_TEMP_OFFSET, tempOffset.toString())
    }

    private fun applyChargeSpeed() {
        val maxUa = chargeMaxWatt * ThermalProfiles.UA_PER_WATT
        val minUa = chargeMinWatt * ThermalProfiles.UA_PER_WATT
        RootShell.setProp(ThermalProfiles.PROP_MAX_FCC, maxUa.toString())
        RootShell.setProp(ThermalProfiles.PROP_MIN_FCC, minUa.toString())
        if (maxUa != appliedMaxUa) {
            applyChargeLimitUa(maxUa)
            appliedMaxUa = maxUa
            Log.d(TAG, "Charge range: $chargeMinWatt-$chargeMaxWatt W")
        }
    }

    private fun applyChargeLimitUa(maxUa: Int) {
        if (KernelNodeIO.exists(ThermalNodes.WIRED_CHG_CURR)) {
            KernelNodeIO.write(ThermalNodes.WIRED_CHG_CURR, maxUa)
            KernelNodeIO.write(ThermalNodes.WIRED_CHG_CURR2, maxUa)
            return
        }
        // Xiaomi Pad 6S Pro (sheng) qcom-battery + power_supply path
        val unrestricted = chargeMaxWatt >= ThermalProfiles.MAX_WATT
        if (KernelNodeIO.exists(ThermalNodes.QCOM_RESTRICT_CHG)) {
            if (unrestricted) {
                KernelNodeIO.write(ThermalNodes.QCOM_RESTRICT_CHG, 0)
            } else {
                val clamped = maxUa.coerceIn(500_000, originalBattChargeCurr.coerceAtLeast(1_000_000))
                KernelNodeIO.write(ThermalNodes.QCOM_RESTRICT_CUR, clamped)
                KernelNodeIO.write(ThermalNodes.QCOM_RESTRICT_CHG, 1)
            }
        }
        if (KernelNodeIO.exists(ThermalNodes.BATT_CONST_CHG_CURR)) {
            val target = if (unrestricted) {
                originalBattChargeCurr
            } else {
                maxUa.coerceIn(500_000, originalBattChargeCurr.coerceAtLeast(1_000_000))
            }
            KernelNodeIO.write(ThermalNodes.BATT_CONST_CHG_CURR, target)
        }
    }

    private fun applyBypassCharging() {
        val bypass = GameSpacePrefs.getInt(context, ThermalProfiles.KEY_BYPASS_CHARGING, 0) == 1
        val node = ThermalNodes.resolveBypassNode()
        if (node != null) {
            val ok = KernelNodeIO.write(node, bypass)
            Log.i(TAG, "Bypass charging ${if (bypass) "ON" else "OFF"} via $node (ok=$ok)")
        } else {
            Log.w(TAG, "No bypass charging sysfs node found on this device")
        }
    }

    // ── HBM (High Brightness Mode) ──────────────────────────────────────────

    private fun applyHbm() {
        val enable = GameSpacePrefs.getInt(context, ThermalProfiles.KEY_HBM_ENABLED, 0) == 1
        hbmTimeoutMinutes = GameSpacePrefs.getInt(context, ThermalProfiles.KEY_HBM_TIMEOUT, 5)

        if (enable && !hbmActive) {
            savedBrightness = GameSpacePrefs.getSystemInt(context, Settings.System.SCREEN_BRIGHTNESS, 128)
            savedAutoBrightness = GameSpacePrefs.getSystemInt(
                context, Settings.System.SCREEN_BRIGHTNESS_MODE, 0
            )
            GameSpacePrefs.putSystemInt(
                context, Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            KernelNodeIO.write(ThermalNodes.DISP_PARAM, ThermalNodes.DISP_PARAM_HBM_ON)
            GameSpacePrefs.putSystemInt(context, Settings.System.SCREEN_BRIGHTNESS, 255)
            hbmActive = true

            handler.removeCallbacks(hbmTimeoutRunnable)
            if (hbmTimeoutMinutes > 0) {
                handler.postDelayed(hbmTimeoutRunnable, hbmTimeoutMinutes * 60_000L)
            }
            Log.i(TAG, "HBM ON (saved brightness=$savedBrightness, timeout=${hbmTimeoutMinutes}min)")
        } else if (!enable && hbmActive) {
            KernelNodeIO.write(ThermalNodes.DISP_PARAM, ThermalNodes.DISP_PARAM_HBM_OFF)
            GameSpacePrefs.putSystemInt(context, Settings.System.SCREEN_BRIGHTNESS, savedBrightness)
            GameSpacePrefs.putSystemInt(
                context, Settings.System.SCREEN_BRIGHTNESS_MODE, savedAutoBrightness
            )
            hbmActive = false
            handler.removeCallbacks(hbmTimeoutRunnable)
            Log.i(TAG, "HBM OFF (restored brightness=$savedBrightness)")
        }
    }

    private fun applyDcDimming() {
        val enable = GameSpacePrefs.getInt(context, ThermalProfiles.KEY_DC_DIMMING, 0) == 1
        if (enable != dcDimmingActive) {
            KernelNodeIO.write(
                ThermalNodes.DISP_PARAM,
                if (enable) ThermalNodes.DISP_PARAM_DC_ON else ThermalNodes.DISP_PARAM_DC_OFF
            )
            dcDimmingActive = enable
        }
    }

    // ── Battery Saver integration ───────────────────────────────────────────

    private fun onBatterySaverChanged() {
        val lowPower = GameSpacePrefs.getGlobalInt(context, Settings.Global.LOW_POWER_MODE, 0) == 1

        if (lowPower && !batterySaverActive) {
            batterySaverActive = true
            savedProfileBeforeBatterySaver =
                if (activeProfileIndex >= 0) activeProfileIndex else thermalProfile

            stopCustomThermalLoop(restoreHardwareLimits = true)
            KernelNodeIO.write(ThermalNodes.SCONFIG, 0)
            KernelNodeIO.write(ThermalNodes.POWERSAVE_MODE, "1")
            appliedSconfig = 0
            activeProfileIndex = ThermalProfiles.PROFILE_BATTERY_SAVER
            applyGameBoost(false)
            RootShell.setProp(ThermalProfiles.PROP_SS_PROFILE, "battery_saver")
            Log.i(TAG, "Battery Saver ON (saved profile=$savedProfileBeforeBatterySaver)")

            runCatching {
                savedPeakRefreshRate = GameSpacePrefs.getSystemFloat(
                    context, "peak_refresh_rate", 144f
                )
                GameSpacePrefs.putSystemFloat(context, "peak_refresh_rate", 60f)
            }.onFailure { Log.w(TAG, "Failed to force 60Hz", it) }
        } else if (!lowPower && batterySaverActive) {
            batterySaverActive = false
            KernelNodeIO.write(ThermalNodes.POWERSAVE_MODE, "0")

            when {
                savedProfileBeforeBatterySaver == ThermalProfiles.PROFILE_BATTERY_SAVER -> {
                    applySconfig(1)
                }
                savedProfileBeforeBatterySaver >= 0 &&
                    ThermalProfiles.isValidIndex(savedProfileBeforeBatterySaver) -> {
                    activeProfileIndex = -1
                    applyProfileIndex(savedProfileBeforeBatterySaver)
                }
                else -> {
                    KernelNodeIO.write(ThermalNodes.SCONFIG, originalSconfig)
                    appliedSconfig = -1
                    activeProfileIndex = -1
                    RootShell.setProp(ThermalProfiles.PROP_SS_PROFILE, "default")
                }
            }
            Log.i(TAG, "Battery Saver OFF → restored profile $savedProfileBeforeBatterySaver")

            runCatching {
                GameSpacePrefs.putSystemFloat(context, "peak_refresh_rate", savedPeakRefreshRate)
            }.onFailure { Log.w(TAG, "Failed to restore refresh rate", it) }
        }
    }

    private fun registerScreenStateReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        context.registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    val on = intent.action == Intent.ACTION_SCREEN_ON
                    handler.post {
                        screenOn = on
                        KernelNodeIO.write(ThermalNodes.SCREEN_STATE, on)
                    }
                }
            },
            filter,
            null,
            handler,
            Context.RECEIVER_NOT_EXPORTED,
        )
        KernelNodeIO.write(ThermalNodes.SCREEN_STATE, true)
    }

    private fun registerChargerReceiver() {
        val filter = IntentFilter(Intent.ACTION_POWER_CONNECTED)
        context.registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    // Force re-apply after PD negotiation settles (re-enforces bypass charging too)
                    handler.postDelayed({
                        Log.i(TAG, "Charger connected: re-applying charge limit & bypass state")
                        appliedMaxUa = -1
                        applyChargeSpeed()
                        applyBypassCharging()
                    }, 2000)
                }
            },
            filter,
            null,
            handler,
            Context.RECEIVER_NOT_EXPORTED,
        )
    }

    // ── Observers ───────────────────────────────────────────────────────────

    private fun registerObservers() {
        GameSpacePrefs.addListener(prefListener)

        runCatching {
            resolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.LOW_POWER_MODE),
                false,
                object : ContentObserver(handler) {
                    override fun onChange(selfChange: Boolean) = onBatterySaverChanged()
                },
            )
        }
    }

    private fun onSettingChanged(key: String) {
        loadSettings()

        when (key) {
            ThermalProfiles.KEY_APP_PROFILES -> {
                loadAppProfiles()
                val fgProfile = appProfiles[foregroundPackage]
                if (fgProfile != null) {
                    if (!batterySaverActive) applyProfileIndex(fgProfile)
                    return
                }
            }
            ThermalProfiles.KEY_CUSTOM_PROFILES -> {
                if (thermalProfile >= ThermalProfiles.CUSTOM_PROFILE_BASE &&
                    !batterySaverActive
                ) {
                    applyGlobalProfile()
                    return
                }
            }
            ThermalProfiles.KEY_BYPASS_CHARGING -> {
                applyBypassCharging(); return
            }
            ThermalProfiles.KEY_HBM_ENABLED,
            ThermalProfiles.KEY_HBM_TIMEOUT -> {
                applyHbm(); return
            }
            ThermalProfiles.KEY_DC_DIMMING -> {
                applyDcDimming(); return
            }
        }
        applyAll()
    }

    companion object {
        private const val TAG = "GameSpaceThermal"

        private val OBSERVED_PREF_KEYS = setOf(
            ThermalProfiles.KEY_THERMAL_PROFILE,
            ThermalProfiles.KEY_TEMP_LIMIT,
            ThermalProfiles.KEY_TEMP_OFFSET,
            ThermalProfiles.KEY_CHARGE_MAX_WATT,
            ThermalProfiles.KEY_CHARGE_MIN_WATT,
            ThermalProfiles.KEY_APP_PROFILES,
            ThermalProfiles.KEY_CUSTOM_PROFILES,
            ThermalProfiles.KEY_BYPASS_CHARGING,
            ThermalProfiles.KEY_HBM_ENABLED,
            ThermalProfiles.KEY_HBM_TIMEOUT,
            ThermalProfiles.KEY_DC_DIMMING,
        )
    }
}
