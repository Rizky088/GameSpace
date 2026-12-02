/*
* Copyright (C) 2026 IRedDragonICY
*
* Licensed under the Apache License, Version 2.0 (the "License");
* you may not use this file except in compliance with the License.
* You may obtain a copy of the License at
*
*      http://www.apache.org/licenses/LICENSE-2.0
*/
package com.ireddragonicy.gamespace.device

import android.content.Context
import android.os.Build
import android.os.SystemProperties
import com.ireddragonicy.gamespace.root.RootShell
import com.ireddragonicy.gamespace.thermal.KernelNodeIO
import java.io.File

data class ThermalZoneSpec(
    val index: Int,
    val type: String,
    val tempPath: String,
)

data class CpuClusterSpec(
    val policyIndex: Int,
    val policyDir: String,
    val cpuIds: List<Int>,
    val name: String,
    val hwMinKhz: Long,
    val hwMaxKhz: Long,
)

data class GpuSpec(
    val baseDir: String,
    val curFreqPaths: List<String>,
    val busyPercentPath: String?,
    val availableFreqsPath: String?,
    val devfreqMinPath: String?,
    val devfreqMaxPath: String?,
    val governorPath: String?,
    val availableGovernorsPath: String?,
)

data class DeviceProfile(
    val model: String,
    val platform: String,
    val thermalZones: List<ThermalZoneSpec>,
    val cpuClusters: List<CpuClusterSpec>,
    val gpu: GpuSpec?,
    val batteryTempPath: String?,
    val batteryCurrentNowPath: String?,
    val batteryVoltageNowPath: String?,
    val batteryCapacityPath: String?,
    val colorModeMap: Map<Int, Int>,
    val usesAospColorFallback: Boolean,
) {
    val cpuTempPaths: List<String>
        get() = thermalZones
            .filter {
                val t = it.type.lowercase()
                t.contains("cpu") || t.contains("core") || t.contains("cluster") ||
                    t.contains("big") || t.contains("little") || t.contains("prime")
            }
            .map { it.tempPath }
            .ifEmpty { fallbackCpuTempPaths() }

    val gpuTempPaths: List<String>
        get() = thermalZones
            .filter {
                val t = it.type.lowercase()
                t.contains("gpu") || t.contains("kgsl") || t.contains("adreno")
            }
            .map { it.tempPath }
            .ifEmpty { fallbackGpuTempPaths() }

    val ddrTempPath: String?
        get() = thermalZones
            .firstOrNull {
                val t = it.type.lowercase()
                t.contains("ddr") || t.contains("dram") || t.contains("mem")
            }
            ?.tempPath
            ?: fallbackDdrTempPath()

    val primaryCpuPolicyDir: String?
        get() = cpuClusters.lastOrNull()?.policyDir

    private fun fallbackCpuTempPaths(): List<String> = listOf(
        "/sys/class/thermal/thermal_zone53/temp",
        "/sys/class/thermal/thermal_zone9/temp",
    )

    private fun fallbackGpuTempPaths(): List<String> = listOf(
        "/sys/class/thermal/thermal_zone33/temp",
        "/sys/class/thermal/thermal_zone24/temp",
    )

    private fun fallbackDdrTempPath(): String? =
        "/sys/class/thermal/thermal_zone25/temp"
}

object DeviceProfiles {
    @Volatile
    private var instance: DeviceProfile? = null

    fun get(context: Context): DeviceProfile {
        return instance ?: synchronized(this) {
            instance ?: detect(context.applicationContext).also { instance = it }
        }
    }

    private fun detect(context: Context): DeviceProfile {
        val thermalZones = scanThermalZones()
        val cpuClusters = scanCpuClusters()
        val gpu = scanGpu()
        val battery = scanBattery()
        val color = detectColorModeMap(context)

        val platform = runCatching {
            SystemProperties.get("ro.board.platform", Build.BOARD)
        }.getOrDefault(Build.BOARD).ifEmpty { Build.BOARD }

        return DeviceProfile(
            model = Build.MODEL,
            platform = platform,
            thermalZones = thermalZones,
            cpuClusters = cpuClusters,
            gpu = gpu,
            batteryTempPath = battery.first,
            batteryCurrentNowPath = battery.second,
            batteryVoltageNowPath = battery.third,
            batteryCapacityPath = battery.fourth,
            colorModeMap = color.first,
            usesAospColorFallback = color.second,
        )
    }

    private fun scanThermalZones(): List<ThermalZoneSpec> {
        val zones = mutableListOf<ThermalZoneSpec>()
        runCatching {
            for (i in 0 until 128) {
                val typeFile = File("/sys/class/thermal/thermal_zone$i/type")
                val tempFile = File("/sys/class/thermal/thermal_zone$i/temp")
                if (!typeFile.exists() || !tempFile.exists()) continue
                val type = runCatching { typeFile.readText().trim() }.getOrNull() ?: continue
                if (type.isNotEmpty()) {
                    zones.add(
                        ThermalZoneSpec(
                            index = i,
                            type = type,
                            tempPath = tempFile.absolutePath,
                        )
                    )
                }
            }
        }

        // Single-shot root scan when SELinux hides /sys/class/thermal from app domain
        if (zones.isEmpty() && RootShell.isRootAvailable) {
            val out = RootShell.exec(
                "for z in /sys/class/thermal/thermal_zone*; do " +
                    "[ -r \"\$z/type\" ] && [ -e \"\$z/temp\" ] && " +
                    "echo \"\${z##*thermal_zone}|\$(cat \"\$z/type\" 2>/dev/null)|\$z/temp\"; done"
            )
            out?.lineSequence()?.forEach { line ->
                val parts = line.split('|')
                if (parts.size == 3) {
                    val idx = parts[0].trim().toIntOrNull() ?: return@forEach
                    val type = parts[1].trim()
                    val tempPath = parts[2].trim()
                    if (type.isNotEmpty() && tempPath.isNotEmpty()) {
                        zones.add(ThermalZoneSpec(idx, type, tempPath))
                    }
                }
            }
            zones.sortBy { it.index }
        }

        if (zones.isEmpty()) {
            // Fallback for SM8550/sheng & SM8735/onyx
            val cpu = intArrayOf(1, 2, 3, 4, 5, 6, 7, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 53)
            val gpu = intArrayOf(24, 33, 34, 35, 36, 37, 38, 39, 40)
            cpu.forEach {
                zones.add(ThermalZoneSpec(it, "cpu-fallback-$it", "/sys/class/thermal/thermal_zone$it/temp"))
            }
            gpu.forEach {
                zones.add(ThermalZoneSpec(it, "gpu-fallback-$it", "/sys/class/thermal/thermal_zone$it/temp"))
            }
            zones.add(ThermalZoneSpec(25, "ddr-fallback", "/sys/class/thermal/thermal_zone25/temp"))
        }

        return zones
    }

    private fun scanCpuClusters(): List<CpuClusterSpec> {
        val result = mutableListOf<CpuClusterSpec>()
        runCatching {
            val policyNames = KernelNodeIO.listDir("/sys/devices/system/cpu/cpufreq")
                .filter { it.startsWith("policy") }
                .sortedBy { it.removePrefix("policy").toIntOrNull() ?: 0 }

            policyNames.forEach { policyName ->
                val policyIndex = policyName.removePrefix("policy").toIntOrNull() ?: return@forEach
                val dir = "/sys/devices/system/cpu/cpufreq/$policyName"
                val affected = KernelNodeIO.read("$dir/affected_cpus")
                    ?.split(' ', '\t', '\n')
                    ?.mapNotNull { it.toIntOrNull() }
                    ?: emptyList()
                val min = KernelNodeIO.readLong("$dir/cpuinfo_min_freq") ?: 0L
                val max = KernelNodeIO.readLong("$dir/cpuinfo_max_freq") ?: 0L
                if (max <= 0L) return@forEach

                val name = when {
                    max > 3_050_000L -> "Prime"
                    max > 2_450_000L -> "Gold"
                    else -> "Silver"
                }

                result.add(
                    CpuClusterSpec(
                        policyIndex = policyIndex,
                        policyDir = dir,
                        cpuIds = affected,
                        name = name,
                        hwMinKhz = min,
                        hwMaxKhz = max,
                    )
                )
            }
        }

        if (result.isEmpty()) {
            // Known Qualcomm layouts: sheng (0,3,7) and onyx (0,2,5,7)
            listOf(
                Triple(0, listOf(0, 1, 2), "Silver"),
                Triple(2, listOf(2, 3, 4), "Gold"),
                Triple(3, listOf(3, 4, 5, 6), "Gold"),
                Triple(5, listOf(5, 6), "Gold+"),
                Triple(7, listOf(7), "Prime"),
            ).forEach { (policy, ids, name) ->
                val dir = "/sys/devices/system/cpu/cpufreq/policy$policy"
                if (KernelNodeIO.exists(dir)) {
                    val min = KernelNodeIO.readLong("$dir/cpuinfo_min_freq") ?: 0L
                    val max = KernelNodeIO.readLong("$dir/cpuinfo_max_freq") ?: 0L
                    if (max > 0L) {
                        result.add(
                            CpuClusterSpec(
                                policyIndex = policy,
                                policyDir = dir,
                                cpuIds = ids,
                                name = name,
                                hwMinKhz = min,
                                hwMaxKhz = max,
                            )
                        )
                    }
                }
            }
        }

        return result
    }

    private fun scanGpu(): GpuSpec? {
        val kgsl = "/sys/class/kgsl/kgsl-3d0"
        if (KernelNodeIO.exists(kgsl)) {
            return GpuSpec(
                baseDir = kgsl,
                curFreqPaths = listOf(
                    "$kgsl/gpuclk",
                    "$kgsl/devfreq/cur_freq",
                ),
                busyPercentPath = "$kgsl/gpu_busy_percentage",
                availableFreqsPath = "$kgsl/gpu_available_frequencies",
                devfreqMinPath = "$kgsl/devfreq/min_freq",
                devfreqMaxPath = "$kgsl/devfreq/max_freq",
                governorPath = "$kgsl/devfreq/governor",
                availableGovernorsPath = "$kgsl/devfreq/available_governors",
            )
        }

        // Generic devfreq fallback
        runCatching {
            val gpuName = KernelNodeIO.listDir("/sys/class/devfreq").firstOrNull {
                it.contains("gpu", true) || it.contains("kgsl", true) || it.contains("3d0", true)
            }
            if (gpuName != null) {
                val gpuDir = "/sys/class/devfreq/$gpuName"
                if (KernelNodeIO.exists("$gpuDir/cur_freq")) {
                    return GpuSpec(
                        baseDir = gpuDir,
                        curFreqPaths = listOf("$gpuDir/cur_freq"),
                        busyPercentPath = "$gpuDir/load".takeIf { KernelNodeIO.exists(it) },
                        availableFreqsPath = "$gpuDir/available_frequencies".takeIf { KernelNodeIO.exists(it) },
                        devfreqMinPath = "$gpuDir/min_freq".takeIf { KernelNodeIO.exists(it) },
                        devfreqMaxPath = "$gpuDir/max_freq".takeIf { KernelNodeIO.exists(it) },
                        governorPath = "$gpuDir/governor".takeIf { KernelNodeIO.exists(it) },
                        availableGovernorsPath = "$gpuDir/available_governors".takeIf { KernelNodeIO.exists(it) },
                    )
                }
            }
        }

        return null
    }

    private fun scanBattery(): Quad<String?, String?, String?, String?> {
        val battery = "/sys/class/power_supply/battery"
        if (KernelNodeIO.exists(battery)) {
            return Quad(
                "$battery/temp".takeIf { KernelNodeIO.exists(it) },
                "$battery/current_now".takeIf { KernelNodeIO.exists(it) },
                "$battery/voltage_now".takeIf { KernelNodeIO.exists(it) },
                "$battery/capacity".takeIf { KernelNodeIO.exists(it) },
            )
        }

        runCatching {
            val candidate = KernelNodeIO.listDir("/sys/class/power_supply").firstOrNull { name ->
                val type = KernelNodeIO.read("/sys/class/power_supply/$name/type")
                type.equals("Battery", ignoreCase = true)
            }
            if (candidate != null) {
                val dir = "/sys/class/power_supply/$candidate"
                return Quad(
                    "$dir/temp".takeIf { KernelNodeIO.exists(it) },
                    "$dir/current_now".takeIf { KernelNodeIO.exists(it) },
                    "$dir/voltage_now".takeIf { KernelNodeIO.exists(it) },
                    "$dir/capacity".takeIf { KernelNodeIO.exists(it) },
                )
            }
        }

        return Quad(null, null, null, null)
    }

    private fun detectColorModeMap(context: Context): Pair<Map<Int, Int>, Boolean> {
        val vendorMap = mapOf(
            0 to 269, // Original
            1 to 258, // Vivid
            2 to 256, // Saturated
            3 to 268, // P3
            4 to 267, // sRGB
        )

        val aospMap = mapOf(
            0 to 0, // Natural
            1 to 1, // Boosted
            2 to 2, // Saturated
            3 to 3, // Automatic
            4 to 0, // sRGB-ish fallback
        )

        val cdm = runCatching {
            context.getSystemService(android.hardware.display.ColorDisplayManager::class.java)
        }.getOrNull()

        val allowed = runCatching {
            val m = cdm?.javaClass?.getMethod("getAllowedColorModes")
            (m?.invoke(cdm) as? IntArray)?.toList() ?: emptyList()
        }.getOrDefault(emptyList())

        val hasMiuiProp = runCatching { SystemProperties.get("ro.miui.ui.version.name", "") }
            .getOrDefault("").isNotEmpty()

        val hasVendorModes = if (allowed.isNotEmpty()) {
            allowed.any { it >= 256 }
        } else {
            hasMiuiProp
        }

        return if (hasVendorModes) {
            vendorMap to false
        } else {
            aospMap to true
        }
    }

    private data class Quad<A, B, C, D>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D,
    )
}
