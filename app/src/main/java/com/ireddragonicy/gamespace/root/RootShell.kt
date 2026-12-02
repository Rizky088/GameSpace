/*
 * Copyright (C) 2026 Rizky088 & IRedDragonICY
 * SPDX-License-Identifier: Apache-2.0
 */
package com.ireddragonicy.gamespace.root

import android.util.Log
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Persistent Magisk root shell session for zero-fork sysfs, setprop,
 * settings, and native helper execution.
 */
object RootShell {
    private const val TAG = "GameSpaceRoot"
    private const val SENTINEL_PREFIX = "__GS_DONE_"

    private val lock = Any()
    private val seq = AtomicLong(0L)
    private val rootChecked = AtomicBoolean(false)
    @Volatile
    private var rootAvailable = false

    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null

    val isRootAvailable: Boolean
        get() {
            if (!rootChecked.get()) {
                synchronized(lock) {
                    if (!rootChecked.get()) {
                        rootAvailable = ensureSessionLocked() && execLocked("id")?.contains("uid=0") == true
                        rootChecked.set(true)
                        Log.i(TAG, "Root availability: $rootAvailable")
                    }
                }
            }
            return rootAvailable
        }

    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun ensureSessionLocked(): Boolean {
        val p = process
        if (p != null && p.isAlive && writer != null && reader != null) {
            return true
        }
        closeLocked()
        return try {
            val pb = ProcessBuilder("su")
            pb.redirectErrorStream(true)
            val proc = pb.start()
            process = proc
            writer = BufferedWriter(OutputStreamWriter(proc.outputStream))
            reader = BufferedReader(InputStreamReader(proc.inputStream))
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open root shell: ${e.message}")
            closeLocked()
            false
        }
    }

    private fun closeLocked() {
        runCatching { writer?.close() }
        runCatching { reader?.close() }
        runCatching { process?.destroy() }
        writer = null
        reader = null
        process = null
    }

    private fun execLocked(command: String): String? {
        if (!ensureSessionLocked()) return null
        val w = writer ?: return null
        val r = reader ?: return null
        val token = "${SENTINEL_PREFIX}${seq.incrementAndGet()}__"
        return try {
            w.write(command)
            w.newLine()
            w.write("echo $token:\$?")
            w.newLine()
            w.flush()

            val sb = StringBuilder()
            while (true) {
                val line = r.readLine() ?: run {
                    closeLocked()
                    return null
                }
                if (line.startsWith(token)) {
                    break
                }
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(line)
            }
            sb.toString()
        } catch (e: Exception) {
            Log.w(TAG, "Root exec failed ($command): ${e.message}")
            closeLocked()
            null
        }
    }

    fun exec(command: String): String? = synchronized(lock) {
        val res = execLocked(command)
        if (res == null && process == null) {
            // One transparent reconnect attempt
            execLocked(command)
        } else {
            res
        }
    }

    fun execSuccess(command: String): Boolean {
        synchronized(lock) {
            if (!ensureSessionLocked()) return false
            val w = writer ?: return false
            val r = reader ?: return false
            val token = "${SENTINEL_PREFIX}${seq.incrementAndGet()}__"
            try {
                w.write(command)
                w.newLine()
                w.write("echo $token:\$?")
                w.newLine()
                w.flush()

                while (true) {
                    val line = r.readLine() ?: run {
                        closeLocked()
                        return false
                    }
                    if (line.startsWith(token)) {
                        val code = line.substringAfter(':', "1").trim().toIntOrNull() ?: 1
                        return code == 0
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Root execSuccess failed: ${e.message}")
                closeLocked()
                return false
            }
        }
    }

    fun readFile(path: String): String? {
        val out = exec("cat ${quote(path)} 2>/dev/null") ?: return null
        return out.trim().takeIf { it.isNotEmpty() }
    }

    fun writeFile(path: String, value: String): Boolean {
        return execSuccess("printf '%s' ${quote(value)} > ${quote(path)} 2>/dev/null")
    }

    fun exists(path: String): Boolean {
        return execSuccess("[ -e ${quote(path)} ]")
    }

    fun listDir(path: String): List<String> {
        val out = exec("ls -1 ${quote(path)} 2>/dev/null") ?: return emptyList()
        return out.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    }

    private val propExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    fun setProp(name: String, value: String): Boolean {
        return execSuccess(
            "setprop ${quote(name)} ${quote(value)} 2>/dev/null || resetprop ${quote(name)} ${quote(value)} 2>/dev/null"
        )
    }

    fun setPropAsync(name: String, value: String) {
        propExecutor.execute { setProp(name, value) }
    }

    fun getProp(name: String, default: String = ""): String {
        val out = exec("getprop ${quote(name)} 2>/dev/null")?.trim()
        return if (out.isNullOrEmpty()) default else out
    }

    fun putSetting(namespace: String, key: String, value: String): Boolean {
        return execSuccess("settings put ${quote(namespace)} ${quote(key)} ${quote(value)} 2>/dev/null")
    }

    fun getSetting(namespace: String, key: String): String? {
        val out = exec("settings get ${quote(namespace)} ${quote(key)} 2>/dev/null")?.trim()
        return if (out.isNullOrEmpty() || out == "null") null else out
    }
}
