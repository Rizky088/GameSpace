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
    val maxRefreshRate: Float by lazy {
        runCatching { wm.defaultDisplay?.mode?.refreshRate }.getOrNull() ?: 144f
    }

    private val historySize = 100
    private val realBuffer = ArrayDeque<Float>(historySize)
    private val genBuffer = ArrayDeque<Float>(historySize)
    private val totalBuffer = ArrayDeque<Float>(historySize)

    private val fpsFlow = MutableSharedFlow<Float>(extraBufferCapacity = 64)

    @Volatile private var lastCallbackAtMs = 0L
    private var sfFallbackJob: Job? = null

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
                        layerStats = Triple(
                            m.groupValues[1].toInt(),
                            m.groupValues[2].toInt(),
                            m.groupValues[3].toInt()
                        )
                        layerStatsAtMs = SystemClock.uptimeMillis()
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
                    val afmeOn = runCatching {
                        SystemProperties.getBoolean("persist.sys.afme.enable", false)
                    }.getOrDefault(false)
                    val mult = runCatching {
                        SystemProperties.getInt("persist.sys.afme.multiplier", 2)
                    }.getOrDefault(2).coerceIn(2, 4)

                    _isAfmeActive.value = afmeOn
                    _afmeMultiplier.value = if (afmeOn) mult else 1

                    val realFps: Float
                    val genFps: Float
                    val totalFps: Float

                    if (afmeOn) {
                        val stats = layerStats
                        val fresh = stats != null &&
                            SystemClock.uptimeMillis() - layerStatsAtMs < 3000L

                        if (fresh && stats != null && stats.third > 0) {
                            realFps = stats.first.toFloat()
                            genFps = stats.second.toFloat().coerceAtLeast(0f)
                            totalFps = stats.third.toFloat()
                        } else {
                            totalFps = reportedFps
                            realFps = reportedFps
                            genFps = 0f
                        }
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
        startSurfaceFlingerFallback(immediate = !registered)
    }

    fun dispose() {
        sfFallbackJob?.cancel()
        sfFallbackJob = null
        FrameworkCompat.unregisterTaskFpsCallback(wm, fpsCallback)
    }

    /**
     * RootShell SurfaceFlinger FPS fallback when TaskFpsCallback is unavailable
     * or silent on non-system-UID ROMs.
     */
    private fun startSurfaceFlingerFallback(immediate: Boolean) {
        if (sfFallbackJob?.isActive == true) return
        sfFallbackJob = coroutineScope.launch(Dispatchers.IO) {
            if (!immediate) delay(2500L)
            var prevFrames = -1L
            var prevTimeNs = -1L
            while (isActive) {
                val callbackFresh = (SystemClock.uptimeMillis() - lastCallbackAtMs) < 2500L
                if (!callbackFresh && RootShell.isRootAvailable) {
                    val out = RootShell.exec("service call SurfaceFlinger 1013 2>/dev/null")
                    val hexMatch = SF_PARCEL_HEX_RE.find(out.orEmpty())
                    val frames = hexMatch?.groupValues?.get(1)?.toLongOrNull(16)
                    val nowNs = SystemClock.elapsedRealtimeNanos()
                    if (frames != null) {
                        if (prevFrames >= 0L && prevTimeNs > 0L) {
                            val df = frames - prevFrames
                            val dtSec = (nowNs - prevTimeNs) / 1_000_000_000.0
                            if (df >= 0L && dtSec > 0.1) {
                                val fps = (df / dtSec).toFloat().coerceIn(0f, maxRefreshRate)
                                fpsFlow.tryEmit(fps)
                            }
                        }
                        prevFrames = frames
                        prevTimeNs = nowNs
                    }
                }
                delay(1000L)
            }
        }
    }

    companion object {
        private val AFME_STATS_RE =
            Regex("""AFME-STATS real=(\d+) gen=(\d+) total=(\d+)""")
        private val SF_PARCEL_HEX_RE =
            Regex("""Result:\s*Parcel\(\s*([0-9a-fA-F]+)""")
    }
}
