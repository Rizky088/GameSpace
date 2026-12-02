/*
 * Copyright (C) 2025 IRedDragonICY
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
package com.ireddragonicy.gamespace.gamebar

import android.util.Log
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.ireddragonicy.gamespace.root.RootShell
import kotlinx.coroutines.*
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress

/**
 * Monitors network latency (ping) to the current game's server.
 *
 * Reads /proc/net/{tcp,tcp6,udp,udp6} via [RootShell] filtered by the game's UID,
 * decodes remote IPv4/IPv6 addresses, and runs ICMP ping to measure RTT.
 */
class NetworkPingMonitor {

    companion object {
        private const val TAG = "NetworkPingMonitor"
        private const val PING_INTERVAL_MS = 4000L
        private const val PING_TIMEOUT_SEC = 1
        private const val PROC_TCP = "/proc/net/tcp"
        private const val PROC_TCP6 = "/proc/net/tcp6"
        private const val PROC_UDP = "/proc/net/udp"
        private const val PROC_UDP6 = "/proc/net/udp6"
    }

    val latencyMs: MutableState<Int> = mutableStateOf(-1)

    var lastServerIp: String? = null
        private set

    val allServerPings: MutableState<List<Pair<String, Int>>> = mutableStateOf(emptyList())

    private var monitorJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val hostNameCache = mutableMapOf<String, String>()

    private fun getHostName(ip: String): String {
        return hostNameCache.getOrPut(ip) {
            scope.launch {
                try {
                    val host = InetAddress.getByName(ip).hostName
                    if (host != ip) {
                        hostNameCache[ip] = host
                    }
                } catch (_: Exception) {
                }
            }
            ip
        }
    }

    fun start(gameUid: Int) {
        stop()
        Log.i(TAG, "Starting ping monitor for UID=$gameUid")

        monitorJob = scope.launch {
            while (isActive) {
                try {
                    val serverIps = resolveAllGameServerIps(gameUid)
                    if (serverIps.isNotEmpty()) {
                        val pings = serverIps.take(6).map { ip ->
                            val host = getHostName(ip)
                            val display = if (host != ip) "$host\n$ip" else ip
                            Pair(display, measurePing(ip))
                        }.sortedBy { it.second.takeIf { p -> p > 0 } ?: Int.MAX_VALUE }

                        allServerPings.value = pings
                        lastServerIp = pings.firstOrNull()?.first

                        val bestPing = pings.firstOrNull { it.second > 0 }?.second ?: -1
                        latencyMs.value = bestPing
                    } else {
                        latencyMs.value = -1
                        lastServerIp = null
                        allServerPings.value = emptyList()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Ping monitor error", e)
                    latencyMs.value = -1
                    allServerPings.value = emptyList()
                }
                delay(PING_INTERVAL_MS)
            }
        }
    }

    fun stop() {
        monitorJob?.cancel()
        monitorJob = null
        latencyMs.value = -1
        lastServerIp = null
        allServerPings.value = emptyList()
        Log.i(TAG, "Ping monitor stopped")
    }

    private fun resolveAllGameServerIps(gameUid: Int): List<String> {
        if (!RootShell.isRootAvailable) return emptyList()
        val ips = linkedSetOf<String>()
        val uidStr = gameUid.toString()

        fun scan(path: String, ipv6: Boolean, requireEstablished: Boolean) {
            val out = RootShell.exec("cat $path 2>/dev/null") ?: return
            for (line in out.lineSequence().drop(1)) {
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size < 8) continue
                val uid = parts[7]
                if (uid != uidStr) continue
                val stateHex = parts[3]
                if (requireEstablished && stateHex != "01") continue
                val remHex = parts[2].substringBefore(':')
                val ip = if (ipv6) decodeIpv6Hex(remHex) else decodeIpv4Hex(remHex)
                if (!ip.isNullOrEmpty() && !isLocalIp(ip)) {
                    ips.add(ip)
                }
            }
        }

        runCatching {
            scan(PROC_TCP, ipv6 = false, requireEstablished = true)
            scan(PROC_TCP6, ipv6 = true, requireEstablished = true)
            scan(PROC_UDP, ipv6 = false, requireEstablished = false)
            scan(PROC_UDP6, ipv6 = true, requireEstablished = false)
        }.onFailure {
            Log.w(TAG, "Failed to parse /proc/net socket tables", it)
        }
        return ips.toList()
    }

    private fun decodeIpv4Hex(hex: String): String? {
        if (hex.length != 8) return null
        val b3 = hex.substring(0, 2).toIntOrNull(16) ?: return null
        val b2 = hex.substring(2, 4).toIntOrNull(16) ?: return null
        val b1 = hex.substring(4, 6).toIntOrNull(16) ?: return null
        val b0 = hex.substring(6, 8).toIntOrNull(16) ?: return null
        return "$b0.$b1.$b2.$b3"
    }

    private fun decodeIpv6Hex(hex: String): String? {
        if (hex.length != 32) return null
        // Check IPv4-mapped IPv6 (0000000000000000FFFF0000XXXXXXXX in little-endian 32-bit words)
        if (hex.startsWith("0000000000000000FFFF0000", ignoreCase = true)) {
            return decodeIpv4Hex(hex.substring(24, 32))
        }
        val bytes = ByteArray(16)
        for (word in 0 until 4) {
            val base = word * 8
            for (b in 0 until 4) {
                val byteHex = hex.substring(base + (3 - b) * 2, base + (3 - b) * 2 + 2)
                bytes[word * 4 + b] = (byteHex.toIntOrNull(16) ?: return null).toByte()
            }
        }
        return runCatching { InetAddress.getByAddress(bytes).hostAddress }.getOrNull()
    }

    /** Check if IP is local/private/loopback — we want public game server IPs only. */
    private fun isLocalIp(ip: String): Boolean {
        if (ip.startsWith("127.") || ip.startsWith("0.") || ip == "0.0.0.0") return true
        if (ip.startsWith("10.")) return true
        if (ip.startsWith("192.168.")) return true
        if (ip.startsWith("172.")) {
            val second = ip.split(".").getOrNull(1)?.toIntOrNull() ?: return false
            if (second in 16..31) return true
        }
        if (ip.startsWith("169.254.")) return true  // Link-local
        if (ip.startsWith("::1") || ip.startsWith("fe80")) return true  // IPv6 loopback/link-local
        return false
    }

    /**
     * Measure ping RTT to the given IP using ICMP ping command.
     * Returns RTT in ms, or -1 on timeout/failure.
     */
    private fun measurePing(ip: String): Int {
        return try {
            val process = Runtime.getRuntime().exec(
                arrayOf("ping", "-c", "1", "-W", PING_TIMEOUT_SEC.toString(), ip)
            )
            val reader = BufferedReader(InputStreamReader(process.inputStream))
            var rtt = -1

            reader.forEachLine { line ->
                // Parse "time=42.3 ms" from ping output
                if (line.contains("time=")) {
                    val timeStr = line.substringAfter("time=").substringBefore(" ms")
                    rtt = timeStr.toFloatOrNull()?.toInt() ?: -1
                }
            }

            process.waitFor()
            reader.close()
            rtt
        } catch (e: Exception) {
            Log.w(TAG, "Ping failed for $ip", e)
            -1
        }
    }
}
