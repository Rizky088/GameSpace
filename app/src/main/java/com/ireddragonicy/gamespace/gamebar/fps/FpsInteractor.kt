/*
 * Copyright (C) 2025 AxionOS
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
package com.ireddragonicy.gamespace.gamebar.fps

import android.app.ActivityTaskManager
import android.content.Context
import android.os.SystemClock
import android.os.SystemProperties
import android.view.WindowManager
import android.window.TaskFpsCallback
import com.ireddragonicy.gamespace.root.FrameworkCompat
import com.ireddragonicy.gamespace.root.RootShell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FpsInteractor @Inject constructor(private val context: Context) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val taskManager by lazy { runCatching { ActivityTaskManager.getService() }.getOrNull() }

    private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _realFpsHistory = MutableStateFlow<List<Float>>(emptyList())
    val realFpsHistory: StateFlow<List<Float>> get() = _realFpsHistory

    private val _genFpsHistory = MutableStateFlow<List<Float>>(emptyList())
    val genFpsHistory: StateFlow<List<Float>> get() = _genFpsHistory

    private val _totalFpsHistory = MutableStateFlow<List<Float>>(emptyList())
    val totalFpsHistory: StateFlow<List<Float>> get() = _totalFpsHistory

    val fpsHistory: StateFlow<List<Float>> get() = _realFpsHistory
    val interpolatedFpsHistory: StateFlow<List<Float>> get() = _totalFpsHistory

    private val _dynamicMaxFps = MutableStateFlow(60f)
    val dynamicMaxFps: StateFlow<Float> get() = _dynamicMaxFps

    private val _isAfmeActive = MutableStateFlow(false)
    val isAfmeActive: StateFlow<Boolean> get() = _isAfmeActive

    private val _afmeMultiplier = MutableStateFlow(1)
    val afmeMultiplier: StateFlow<Int> get() = _afmeMultiplier

    @Suppress("DEPRECATION")
    val maxRefreshRate: Float
        get() = runCatching {
            val dm = context.getSystemService(android.hardware.display.DisplayManager::class.java)
            val display = dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            display?.supportedModes?.maxOfOrNull { it.refreshRate }
                ?: display?.mode?.refreshRate
                ?: wm.defaultDisplay?.mode?.refreshRate
        }.getOrNull() ?: 144f

    private val historySize = 100
    private val realBuffer = ArrayDeque<Float>(historySize)
    private val genBuffer = ArrayDeque<Float>(historySize)
    private val totalBuffer = ArrayDeque<Float>(historySize)

    private val fpsFlow = MutableSharedFlow<Float>(extraBufferCapacity = 64)

    @Volatile private var lastCallbackAtMs = 0L
    private var sfFallbackJob: Job? = null
    @Volatile private var drmFpsNode: String? = null
    @Volatile private var drmFpsProbed = false

    private val fpsCallback = object : TaskFpsCallback() {
        override fun onFpsReported(fps: Float) {
            lastCallbackAtMs = SystemClock.uptimeMillis()
            fpsFlow.tryEmit(fps)
        }
    }

    @Volatile private var layerStats: Triple<Int, Int, Int>? = null
    @Volatile private var layerStatsAtMs: Long = 0L

    private fun startAfmeStatsReader() {
        coroutineScope.launch(Dispatchers.IO) {
            while (isActive) {
                var proc: Process? = null
                try {
                    val cmd = if (RootShell.isRootAvailable) {
                        arrayOf(RootShell.suBinary, "-c", "logcat -s AFME:I -T 1 -v brief")
                    } else {
                        arrayOf("logcat", "-s", "AFME:I", "-T", "1", "-v", "brief")
                    }
                    proc = ProcessBuilder(*cmd)
                        .redirectErrorStream(true)
                        .start()
                    proc.inputStream.bufferedReader().forEachLine { line ->
                        val m = AFME_STATS_RE.find(line) ?: return@forEachLine
                        val real = m.groupValues[1].toInt()
                        val gen = m.groupValues[2].toInt()
                        val total = m.groupValues[3].toInt()
                        layerStats = Triple(real, gen, total)
                        layerStatsAtMs = SystemClock.uptimeMillis()
                        if (total > 0) {
                            fpsFlow.tryEmit(total.toFloat())
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.w("FpsInteractor", "AFME stats reader died: ${e.message}")
                } finally {
                    proc?.destroy()
                }
                delay(3000)
            }
        }
    }

    init {
        startAfmeStatsReader()
        coroutineScope.launch {
            fpsFlow
                .sample(500)
                .collect { reportedFps ->
                    val nowMs = SystemClock.uptimeMillis()
                    val stats = layerStats
                    val freshAfmeStats = stats != null && (nowMs - layerStatsAtMs) < 3000L
                    val afmePropOn = runCatching {
                        SystemProperties.getBoolean("persist.sys.afme.enable", false)
                    }.getOrDefault(false)
                    val afmeOn = afmePropOn || (freshAfmeStats && stats != null && stats.second > 0)
                    val mult = runCatching {
                        SystemProperties.getInt("persist.sys.afme.multiplier", 2)
                    }.getOrDefault(2).coerceIn(2, 4)

                    _isAfmeActive.value = afmeOn
                    _afmeMultiplier.value = if (afmeOn) mult else 1

                    val realFps: Float
                    val genFps: Float
                    val totalFps: Float

                    if (afmeOn && freshAfmeStats && stats != null && stats.third > 0) {
                        realFps = stats.first.toFloat()
                        genFps = stats.second.toFloat().coerceAtLeast(0f)
                        totalFps = stats.third.toFloat()
                    } else {
                        realFps = reportedFps
                        genFps = 0f
                        totalFps = reportedFps
                    }

                    val smoothedReal = (realBuffer.lastOrNull() ?: realFps) * 0.5f + realFps * 0.5f
                    if (realBuffer.size >= historySize) realBuffer.removeFirst()
                    realBuffer.addLast(smoothedReal)

                    val smoothedGen = (genBuffer.lastOrNull() ?: genFps) * 0.5f + genFps * 0.5f
                    if (genBuffer.size >= historySize) genBuffer.removeFirst()
                    genBuffer.addLast(smoothedGen)

                    val smoothedTotal = (totalBuffer.lastOrNull() ?: totalFps) * 0.5f + totalFps * 0.5f
                    if (totalBuffer.size >= historySize) totalBuffer.removeFirst()
                    totalBuffer.addLast(smoothedTotal)

                    val maxSource = if (afmeOn) totalBuffer else realBuffer
                    val dynamicMax = maxSource.maxOrNull()?.coerceAtLeast(15f) ?: 60f

                    _realFpsHistory.value = realBuffer.toList()
                    _genFpsHistory.value = genBuffer.toList()
                    _totalFpsHistory.value = totalBuffer.toList()
                    _dynamicMaxFps.value = dynamicMax
                }
        }
    }

    fun start() {
        val taskId = runCatching { taskManager?.focusedRootTaskInfo?.taskId }.getOrNull()
        val registered = if (taskId != null) {
            FrameworkCompat.registerTaskFpsCallback(wm, taskId, Runnable::run, fpsCallback)
        } else {
            false
        }
        startHardwareFpsFallback(immediate = !registered)
    }

    fun dispose() {
        sfFallbackJob?.cancel()
        sfFallbackJob = null
        FrameworkCompat.unregisterTaskFpsCallback(wm, fpsCallback)
    }

    private fun resolveDrmFpsNode(): String? {
        if (drmFpsProbed) return drmFpsNode
        drmFpsProbed = true
        val candidates = listOf(
            "/sys/devices/platform/soc/ae00000.qcom,mdss_mdp/drm/card0/card0-sde-crtc-0/measured_fps",
            "/sys/class/drm/card0-sde-crtc-0/measured_fps",
            "/sys/class/drm/sde-crtc-0/measured_fps",
            "/sys/class/graphics/fb0/measured_fps",
        )
        for (path in candidates) {
            if (com.ireddragonicy.gamespace.thermal.KernelNodeIO.exists(path)) {
                drmFpsNode = path
                return path
            }
        }
        return null
    }

    /**
     * Hardware DRM CRTC measured_fps fallback (Qualcomm SDE) when TaskFpsCallback
     * is unavailable or silent on non-system-UID builds.
     */
    private fun startHardwareFpsFallback(immediate: Boolean) {
        if (sfFallbackJob?.isActive == true) return
        sfFallbackJob = coroutineScope.launch(Dispatchers.IO) {
            if (!immediate) delay(2000L)
            while (isActive) {
                val now = SystemClock.uptimeMillis()
                val callbackFresh = (now - lastCallbackAtMs) < 2500L
                val afmeFresh = (now - layerStatsAtMs) < 2500L && (layerStats?.third ?: 0) > 0
                if (!callbackFresh && !afmeFresh) {
                    val node = resolveDrmFpsNode()
                    if (node != null) {
                        val raw = com.ireddragonicy.gamespace.thermal.KernelNodeIO.read(node)
                        val match = DRM_FPS_RE.find(raw.orEmpty())
                        val fps = match?.groupValues?.get(1)?.toFloatOrNull()
                        if (fps != null) {
                            fpsFlow.tryEmit(fps.coerceIn(0f, maxRefreshRate))
                        }
                    }
                }
                delay(1000L)
            }
        }
    }

    companion object {
        private val AFME_STATS_RE =
            Regex("""AFME-STATS real=(\d+) gen=(\d+) total=(\d+)""")
        private val DRM_FPS_RE =
            Regex("""fps:\s*([0-9]+(?:\.[0-9]+)?)""")
    }
}
