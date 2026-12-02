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
package com.ireddragonicy.gamespace.thermal.custom

import android.content.Context
import android.util.Log
import com.ireddragonicy.gamespace.root.GameSpacePrefs
import com.ireddragonicy.gamespace.thermal.PerfTuner
import com.ireddragonicy.gamespace.thermal.ThermalController
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONArray
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single writer for custom thermal profiles.
 *
 * Responsibilities:
 *  1. Read/write JSON to [GameSpacePrefs] ("mithermal_custom_profiles") observed
 *     by [ThermalController].
 *  2. Apply a profile directly to [ThermalController]'s built-in 1 Hz curve loop
 *     (and daemon properties) for Test/Apply Now.
 *  3. Validate and snap all frequencies to real kernel OPP tables via [PerfTuner].
 */
@Singleton
class CustomProfileRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val perfTuner: PerfTuner,
    private val thermalController: ThermalController,
) {
    fun loadAll(): List<CustomThermalProfile> {
        val json = GameSpacePrefs.getString(context, CustomProfileContract.KEY_CUSTOM_PROFILES)
        if (json.isNullOrEmpty()) return emptyList()
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).map { CustomThermalProfile.fromJson(arr.getJSONObject(it)) }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse custom profiles", e)
            emptyList()
        }
    }

    fun getById(id: String): CustomThermalProfile? = loadAll().firstOrNull { it.id == id }

    /** Semua opsi seed: 16 vendor + profil user sendiri. */
    fun listImportSources(): List<ProfileSource> {
        val customs = loadAll().map { p ->
            ProfileSource.Custom(
                id = p.id,
                name = p.name.ifBlank { "(unnamed)" },
                description = "${p.totalCpuLevels} CPU · ${p.gpuLevels.size} GPU levels",
            )
        }
        return CurveSuggestionEngine.VENDOR_TEMPLATES + customs
    }

    /** Source → profil editable (belum di-save). Vendor = generate, Custom = deep copy. */
    fun materialize(source: ProfileSource, baseId: String? = null): CustomThermalProfile {
        val id = baseId ?: ("custom_" + System.currentTimeMillis())
        return when (source) {
            is ProfileSource.Vendor ->
                CurveSuggestionEngine.generateFromVendor(perfTuner, source, source.name, id)
            is ProfileSource.Custom -> {
                val orig = getById(source.id) ?: CustomThermalProfile(id = id, name = source.name)
                orig.deepCopy(id, orig.name + " (copy)")
            }
        }
    }

    private fun CustomThermalProfile.deepCopy(newId: String, newName: String) =
        CustomThermalProfile(
            id = newId, name = newName,
            clusters = clusters.map { lv -> lv.map { it.copy() }.toMutableList() },
            gpuLevels = gpuLevels.map { it.copy() }.toMutableList(),
            monitor = monitor.copy(),
            sic = sic.copy(),
        )

    fun save(profile: CustomThermalProfile) {
        normalize(profile)
        val all = loadAll().toMutableList()
        val idx = all.indexOfFirst { it.id == profile.id }
        if (idx >= 0) all[idx] = profile else all.add(profile)
        writeAll(all)
        Log.i(TAG, "Custom profile saved: ${profile.name} (${profile.id})")
    }

    fun delete(id: String) {
        writeAll(loadAll().filter { it.id != id })
        Log.i(TAG, "Custom profile deleted: $id")
    }

    private fun writeAll(profiles: List<CustomThermalProfile>) {
        val arr = JSONArray()
        profiles.forEach { arr.put(it.toJson()) }
        GameSpacePrefs.putString(context, CustomProfileContract.KEY_CUSTOM_PROFILES, arr.toString())
    }

    /**
     * Snap every frequency to the nearest kernel-supported OPP.
     * CPU in kHz from [PerfTuner.CpuCluster.availableKhz],
     * GPU in MHz from [PerfTuner.GpuInfo.availableHz].
     */
    fun normalize(profile: CustomThermalProfile) {
        perfTuner.cpuClusters.forEach { cluster ->
            val table = cluster.availableKhz
            if (table.isEmpty()) return@forEach
            val levels = profile.clusters.getOrNull(cluster.index) ?: return@forEach
            levels.forEach { lv -> lv.freq = snap(lv.freq, table) }
        }
        val gpuMhz = perfTuner.gpuInfo.availableHz.map { it / 1_000_000L }
        if (gpuMhz.isNotEmpty()) {
            profile.gpuLevels.forEach { lv -> lv.freq = snap(lv.freq, gpuMhz) }
        }
    }

    private fun snap(value: Long, table: List<Long>): Long {
        if (table.isEmpty()) return value
        return table.minByOrNull { kotlin.math.abs(it - value) } ?: value
    }

    /**
     * Validate a profile. Returns a list of error messages (empty means valid).
     * Rules: name required, clear < trigger (hysteresis), triggers ascending
     * within each cluster.
     */
    fun validate(profile: CustomThermalProfile): List<String> {
        val errors = mutableListOf<String>()
        if (profile.name.isBlank()) errors.add("Profile name is required")

        val fallbackNames = listOf("Silver", "Gold", "Prime", "Extra")
        profile.clusters.forEachIndexed { c, levels ->
            val label = perfTuner.cpuClusters.firstOrNull { it.index == c }?.name
                ?: fallbackNames.getOrElse(c) { "CPU$c" }
            levels.forEachIndexed { i, lv ->
                if (lv.clrMc >= lv.trigMc) {
                    errors.add("$label level ${i + 1}: clear temp must be below trigger")
                }
                if (i > 0 && lv.trigMc <= levels[i - 1].trigMc) {
                    errors.add("$label level ${i + 1}: trigger must increase from previous level")
                }
            }
        }
        profile.gpuLevels.forEachIndexed { i, lv ->
            if (lv.clrMc >= lv.trigMc) errors.add("GPU level ${i + 1}: clear temp must be below trigger")
            if (i > 0 && lv.trigMc <= profile.gpuLevels[i - 1].trigMc) {
                errors.add("GPU level ${i + 1}: trigger must increase")
            }
        }
        return errors
    }

    /**
     * Apply a profile directly to ThermalController's 1 Hz custom curve engine
     * (and mirror properties for mi_thermal_engine if present).
     */
    fun applyToDaemon(profile: CustomThermalProfile) {
        normalize(profile)
        thermalController.applyCustomProfileDirect(profile)
        Log.i(TAG, "Profile '${profile.name}' applied directly via ThermalController")
    }

    companion object {
        private const val TAG = "CustomProfileRepo"
    }
}
