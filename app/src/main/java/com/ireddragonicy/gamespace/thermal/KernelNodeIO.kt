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

import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.ireddragonicy.gamespace.root.RootShell
import java.io.File
import java.io.FileDescriptor
import java.util.concurrent.ConcurrentHashMap

/**
 * Zero-overhead sysfs/procfs I/O for GKI kernel nodes exposed by .ko modules
 * (thermal_message, kgsl, walt, qcom-battery, mi_display, …).
 *
 * Uses fd-cached pread/pwrite when direct DAC/SELinux access is available and
 * transparently falls back to the persistent Magisk [RootShell] session when
 * direct access is denied by SELinux or root ownership.
 */
object KernelNodeIO {

    private const val TAG = "KernelNodeIO"
    private const val READ_BUF_SIZE = 4096

    /** A cached, pre-opened node handle. */
    private class NodeHandle(val path: String, val writable: Boolean) {
        var fd: FileDescriptor? = null
        val buf = ByteArray(READ_BUF_SIZE)

        fun ensureOpen(): FileDescriptor? {
            fd?.let { return it }
            return try {
                val flags = if (writable) OsConstants.O_RDWR else OsConstants.O_RDONLY
                Os.open(path, flags, 0).also { fd = it }
            } catch (e: Exception) {
                null // Missing node or EACCES
            }
        }

        fun close() {
            fd?.let { runCatching { Os.close(it) } }
            fd = null
        }
    }

    private val readHandles = ConcurrentHashMap<String, NodeHandle>()
    private val writeHandles = ConcurrentHashMap<String, NodeHandle>()

    /** Paths that require RootShell due to SELinux or root-only DAC. */
    private val rootReadPaths = ConcurrentHashMap.newKeySet<String>()
    private val rootWritePaths = ConcurrentHashMap.newKeySet<String>()

    /** Paths confirmed absent (avoids repeated root probes on unsupported nodes). */
    private val missingPaths = ConcurrentHashMap.newKeySet<String>()

    /** Nodes that already logged a failure — avoids logspam on absent hardware. */
    private val warned = ConcurrentHashMap.newKeySet<String>()

    fun exists(path: String): Boolean {
        if (File(path).exists()) {
            missingPaths.remove(path)
            return true
        }
        if (path in missingPaths) return false
        if (RootShell.isRootAvailable) {
            if (RootShell.exists(path)) {
                return true
            }
            missingPaths.add(path)
        }
        return false
    }

    fun listDir(path: String): List<String> {
        val direct = runCatching { File(path).list()?.toList() }.getOrNull()
        if (!direct.isNullOrEmpty()) return direct
        if (RootShell.isRootAvailable) {
            return RootShell.listDir(path)
        }
        return emptyList()
    }

    /**
     * Read the node content as a trimmed string, or null on failure.
     * Falls back to RootShell transparently on EACCES.
     */
    fun read(path: String): String? {
        if (path in missingPaths) return null
        if (path in rootReadPaths) {
            return RootShell.readFile(path)
        }
        val handle = readHandles.getOrPut(path) { NodeHandle(path, writable = false) }
        synchronized(handle) {
            repeat(2) { attempt ->
                val fd = handle.ensureOpen()
                if (fd == null) {
                    if (RootShell.isRootAvailable) {
                        val rootVal = RootShell.readFile(path)
                        if (rootVal != null) {
                            rootReadPaths.add(path)
                            return rootVal
                        }
                        if (!RootShell.exists(path)) missingPaths.add(path)
                    }
                    return failOnce(path, "open for read")
                }
                try {
                    val n = Os.pread(fd, handle.buf, 0, READ_BUF_SIZE, 0)
                    if (n <= 0) return null
                    return String(handle.buf, 0, n).trim()
                } catch (e: Exception) { // ErrnoException | InterruptedIOException
                    handle.close()
                    if (attempt == 1) {
                        if (RootShell.isRootAvailable) {
                            val rootVal = RootShell.readFile(path)
                            if (rootVal != null) {
                                rootReadPaths.add(path)
                                return rootVal
                            }
                        }
                        return failOnce(path, "pread failed: $e")
                    }
                }
            }
        }
        return null
    }

    /** Read the node as a Long (handles trailing newline/whitespace). */
    fun readLong(path: String): Long? = read(path)?.toLongOrNull()

    /** Read the node as an Int. */
    fun readInt(path: String): Int? = read(path)?.toIntOrNull()

    /**
     * Write a string to the node. Returns true on success.
     * Falls back to RootShell transparently on EACCES.
     */
    fun write(path: String, value: String): Boolean {
        if (path in missingPaths) return false
        if (path in rootWritePaths) {
            return RootShell.writeFile(path, value)
        }
        val handle = writeHandles.getOrPut(path) { NodeHandle(path, writable = true) }
        val bytes = value.toByteArray()
        synchronized(handle) {
            repeat(2) { attempt ->
                val fd = handle.ensureOpen()
                if (fd == null) {
                    if (RootShell.isRootAvailable) {
                        if (RootShell.writeFile(path, value)) {
                            rootWritePaths.add(path)
                            return true
                        }
                        if (!RootShell.exists(path)) missingPaths.add(path)
                    }
                    failOnce(path, "open for write")
                    return false
                }
                try {
                    Os.pwrite(fd, bytes, 0, bytes.size, 0)
                    return true
                } catch (e: Exception) { // ErrnoException | InterruptedIOException
                    handle.close()
                    if (attempt == 1) {
                        if (RootShell.isRootAvailable && RootShell.writeFile(path, value)) {
                            rootWritePaths.add(path)
                            return true
                        }
                        failOnce(path, "pwrite '$value' failed: $e")
                        return false
                    }
                }
            }
        }
        return false
    }

    fun write(path: String, value: Long): Boolean = write(path, value.toString())

    fun write(path: String, value: Int): Boolean = write(path, value.toString())

    fun write(path: String, enabled: Boolean): Boolean = write(path, if (enabled) "1" else "0")

    /**
     * Read a space/newline separated list of Longs (e.g. scaling_available_frequencies,
     * kgsl gpu_available_frequencies).
     */
    fun readLongList(path: String): List<Long> =
        read(path)?.split(' ', '\n', '\t')?.mapNotNull { it.toLongOrNull() } ?: emptyList()

    /** Read a whitespace-separated token list (e.g. available_governors). */
    fun readTokenList(path: String): List<String> =
        read(path)?.split(' ', '\n', '\t')?.filter { it.isNotBlank() } ?: emptyList()

    /** Drop all cached descriptors (e.g. after a .ko reload event). */
    fun invalidateAll() {
        readHandles.values.forEach { synchronized(it) { it.close() } }
        writeHandles.values.forEach { synchronized(it) { it.close() } }
        rootReadPaths.clear()
        rootWritePaths.clear()
        missingPaths.clear()
        warned.clear()
    }

    private fun failOnce(path: String, what: String): Nothing? {
        if (warned.add(path)) Log.w(TAG, "$what failed: $path")
        return null
    }
}
