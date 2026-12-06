/*
 * Copyright (C) 2026 Rizky088 & IRedDragonICY
 * SPDX-License-Identifier: Apache-2.0
 */
package com.ireddragonicy.gamespace.root

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * Unified settings & state store for Magisk/priv-app GameSpace.
 *
 * Non-system-UID apps cannot write arbitrary custom keys to Settings.System
 * (SettingsProvider throws IllegalArgumentException). All GameSpace/MiThermal
 * keys therefore live here in SharedPreferences with instant in-process change
 * notifications, while real Android Settings keys use ContentResolver with a
 * transparent RootShell fallback.
 *
 * Also exports per-game graphics/AFME config to /data/adb/gamespace/config.json
 * so Phase 2's Zygisk AFME/SGSR layer can read armed packages cleanly.
 */
object GameSpacePrefs {
    private const val TAG = "GameSpacePrefs"
    private const val PREFS_NAME = "gamespace_store"
    private const val ZYGISK_CONFIG_DIR = "/data/adb/gamespace"
    private const val ZYGISK_CONFIG_PATH = "/data/adb/gamespace/config.json"

    @Volatile
    private var prefs: SharedPreferences? = null
    private val listeners = CopyOnWriteArraySet<(String) -> Unit>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private fun getPrefs(context: Context): SharedPreferences {
        return prefs ?: synchronized(this) {
            prefs ?: context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .also { prefs = it }
        }
    }

    fun init(context: Context) {
        getPrefs(context)
    }

    fun addListener(listener: (String) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (String) -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyKey(key: String) {
        listeners.forEach { listener ->
            runCatching { listener(key) }
        }
    }

    // ── App-owned GameSpace / MiThermal keys ────────────────────────────────

    fun getString(context: Context, key: String, default: String? = null): String? {
        val sp = getPrefs(context)
        if (sp.contains(key)) {
            return sp.getString(key, default)
        }
        // One-time migration fallback from Settings.System if pre-populated
        val legacy = runCatching { Settings.System.getString(context.contentResolver, key) }.getOrNull()
        if (legacy != null) {
            sp.edit().putString(key, legacy).apply()
            return legacy
        }
        return default
    }

    fun putString(context: Context, key: String, value: String?) {
        val editor = getPrefs(context).edit()
        if (value == null) editor.remove(key) else editor.putString(key, value)
        editor.apply()
        notifyKey(key)
        if (isZygiskSyncedKey(key)) {
            scheduleZygiskExport(context.applicationContext)
        }
    }

    fun getInt(context: Context, key: String, default: Int = 0): Int {
        val sp = getPrefs(context)
        if (sp.contains(key)) {
            return sp.getInt(key, default)
        }
        val legacy = runCatching { Settings.System.getInt(context.contentResolver, key) }.getOrNull()
        if (legacy != null) {
            sp.edit().putInt(key, legacy).apply()
            return legacy
        }
        return default
    }

    fun putInt(context: Context, key: String, value: Int) {
        getPrefs(context).edit().putInt(key, value).apply()
        notifyKey(key)
        if (isZygiskSyncedKey(key)) {
            scheduleZygiskExport(context.applicationContext)
        }
    }

    fun getFloat(context: Context, key: String, default: Float = 0f): Float {
        val sp = getPrefs(context)
        if (sp.contains(key)) return sp.getFloat(key, default)
        return default
    }

    fun putFloat(context: Context, key: String, value: Float) {
        getPrefs(context).edit().putFloat(key, value).apply()
        notifyKey(key)
    }

    fun exportZygiskConfig(context: Context) {
        scheduleZygiskExport(context.applicationContext)
    }

    private fun isZygiskSyncedKey(key: String): Boolean =
        key.startsWith("gamespace_afme_") ||
            key.startsWith("gamespace_sgsr_") ||
            key.startsWith("gamespace_vrs_") ||
            key.startsWith("gamespace_gpu_") ||
            key == "gamespace_smooth_motion" ||
            key == "gamespace_color_enhance" ||
            key == "gamespace_display_style" ||
            key == "gamespace_game_list"

    private fun scheduleZygiskExport(context: Context) {
        ioExecutor.execute {
            runCatching {
                val sp = getPrefs(context)
                val root = JSONObject()
                val keys = listOf(
                    "gamespace_game_list",
                    "gamespace_afme_multiplier",
                    "gamespace_afme_method",
                    "gamespace_afme_factor",
                    "gamespace_sgsr_mode",
                    "gamespace_smooth_motion",
                    "gamespace_vrs_level",
                    "gamespace_color_enhance",
                    "gamespace_display_style",
                    "gamespace_gpu_msaa",
                    "gamespace_gpu_af",
                    "gamespace_gpu_tex_quality",
                )
                for (k in keys) {
                    val v = sp.all[k] ?: continue
                    if (v is String && v.startsWith("{")) {
                        runCatching { root.put(k, JSONObject(v)) }.onFailure { root.put(k, v) }
                    } else {
                        root.put(k, v)
                    }
                }
                val hasAnyAfme = root.optJSONObject("gamespace_afme_multiplier")?.length()?.let { it > 0 } == true
                val displayHz = runCatching {
                    val dm = context.getSystemService(android.hardware.display.DisplayManager::class.java)
                    val display = dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
                    val curHz = display?.mode?.refreshRate?.toInt() ?: 120
                    val hz = if (hasAnyAfme && curHz < 120) {
                        val modes = display?.supportedModes
                        if (modes?.any { it.refreshRate in 118f..122f } == true) 120
                        else (modes?.maxOfOrNull { it.refreshRate }?.toInt() ?: 120)
                    } else {
                        curHz
                    }
                    hz.coerceIn(60, 240)
                }.getOrDefault(120)
                root.put("display_hz", displayHz)
                if (RootShell.isRootAvailable) {
                    RootShell.exec(
                        "mkdir -p $ZYGISK_CONFIG_DIR && chmod 0755 $ZYGISK_CONFIG_DIR && " +
                            "printf '%s' ${RootShell.quote(root.toString())} > $ZYGISK_CONFIG_PATH.tmp && " +
                            "chmod 0644 $ZYGISK_CONFIG_PATH.tmp && mv $ZYGISK_CONFIG_PATH.tmp $ZYGISK_CONFIG_PATH"
                    )
                }
            }.onFailure { Log.w(TAG, "Zygisk config export skipped: ${it.message}") }
        }
    }

    // ── Real Android Settings (ContentResolver + RootShell fallback) ────────

    fun getSystemInt(context: Context, key: String, default: Int): Int {
        return runCatching {
            Settings.System.getInt(context.contentResolver, key, default)
        }.getOrDefault(default)
    }

    fun putSystemInt(context: Context, key: String, value: Int) {
        val ok = runCatching {
            Settings.System.putInt(context.contentResolver, key, value)
        }.getOrDefault(false)
        if (!ok) {
            ioExecutor.execute { RootShell.putSetting("system", key, value.toString()) }
        }
    }

    fun getSystemFloat(context: Context, key: String, default: Float): Float {
        return runCatching {
            Settings.System.getFloat(context.contentResolver, key, default)
        }.getOrDefault(default)
    }

    fun putSystemFloat(context: Context, key: String, value: Float) {
        val ok = runCatching {
            Settings.System.putFloat(context.contentResolver, key, value)
        }.getOrDefault(false)
        if (!ok) {
            ioExecutor.execute { RootShell.putSetting("system", key, value.toString()) }
        }
    }

    fun getSecureInt(context: Context, key: String, default: Int): Int {
        return runCatching {
            Settings.Secure.getInt(context.contentResolver, key, default)
        }.getOrDefault(default)
    }

    fun putSecureInt(context: Context, key: String, value: Int) {
        val ok = runCatching {
            Settings.Secure.putInt(context.contentResolver, key, value)
        }.getOrDefault(false)
        if (!ok) {
            ioExecutor.execute { RootShell.putSetting("secure", key, value.toString()) }
        }
    }

    fun getSecureString(context: Context, key: String): String? {
        return runCatching {
            Settings.Secure.getString(context.contentResolver, key)
        }.getOrNull()
    }

    fun putSecureString(context: Context, key: String, value: String) {
        val ok = runCatching {
            Settings.Secure.putString(context.contentResolver, key, value)
        }.getOrDefault(false)
        if (!ok) {
            ioExecutor.execute { RootShell.putSetting("secure", key, value) }
        }
    }

    fun getGlobalInt(context: Context, key: String, default: Int): Int {
        return runCatching {
            Settings.Global.getInt(context.contentResolver, key, default)
        }.getOrDefault(default)
    }

    fun putGlobalInt(context: Context, key: String, value: Int) {
        val ok = runCatching {
            Settings.Global.putInt(context.contentResolver, key, value)
        }.getOrDefault(false)
        if (!ok) {
            ioExecutor.execute { RootShell.putSetting("global", key, value.toString()) }
        }
    }

    fun getGlobalString(context: Context, key: String): String? {
        return runCatching {
            Settings.Global.getString(context.contentResolver, key)
        }.getOrNull()
    }

    fun putGlobalString(context: Context, key: String, value: String) {
        val ok = runCatching {
            Settings.Global.putString(context.contentResolver, key, value)
        }.getOrDefault(false)
        if (!ok) {
            ioExecutor.execute { RootShell.putSetting("global", key, value) }
        }
    }

    fun postMain(block: () -> Unit) {
        mainHandler.post(block)
    }
}
