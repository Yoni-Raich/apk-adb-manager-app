package com.apkmanager.app.repository

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AdbReconnectTest {
    @Test fun newPortDuringFailedConnectIsNotLost() = runBlocking {
        var advertised: Int? = null
        val calls = mutableListOf<Int>()
        val connected = tryConnectionPorts(32000, { advertised }) { port ->
            calls.add(port)
            advertised = 33000
            port == 33000
        }
        assertTrue(connected)
        assertEquals(listOf(32000, 33000), calls)
    }

    @Test fun preferFreshPortWithoutRetryLoop() = runBlocking {
        val calls = mutableListOf<Int>()
        assertFalse(tryConnectionPorts(32000, { 33000 }) { calls.add(it); false })
        assertEquals(listOf(33000), calls)
        assertFalse(tryConnectionPorts(0, { null }) { error("invalid port") })
    }

    @Test fun transientErrorsDoNotPromptPairing() {
        listOf("TLS handshake failed", "SocketTimeoutException", "SSL connection closed", "refused").forEach {
            assertFalse(connectionError(Exception(it)).keyRejected)
        }
        assertTrue(connectionError(Exception("SSL", Exception("CERTIFICATE_UNKNOWN"))).keyRejected)
    }
}
