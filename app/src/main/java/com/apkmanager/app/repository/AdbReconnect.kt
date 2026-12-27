package com.apkmanager.app.repository

import com.apkmanager.app.adb.AdbServiceDiscovery
import com.apkmanager.app.data.ConnectionState

/** A new mDNS announcement can arrive while the saved port is still being tried. */
internal suspend fun tryConnectionPorts(
    saved: Int,
    current: () -> Int?,
    connect: suspend (Int) -> Boolean
): Boolean {
    val first = current() ?: saved.takeIf(AdbServiceDiscovery::isValidAdbPort) ?: return false
    if (connect(first)) return true
    val next = current() ?: return false
    return next != first && connect(next)
}

internal fun connectionError(error: Throwable?): ConnectionState.Error {
    val detail = generateSequence(error) { it.cause }.take(5).joinToString { it.toString() }.lowercase()
    return when {
        "certificate_unknown" in detail || "certificate unknown" in detail || "unknown_ca" in detail ->
            ConnectionState.Error("Android rejected the ADB key. Check paired devices in Wireless debugging.", keyRejected = true)
        "ssl" in detail || "tls" in detail ->
            ConnectionState.Error("Secure connection failed. Check the port and retry.")
        "refused" in detail || "timeout" in detail || "timed out" in detail ->
            ConnectionState.Error("Waiting for Wireless debugging. Your pairing is saved.")
        else -> ConnectionState.Error("Could not connect. Check Wireless debugging and retry.")
    }
}
