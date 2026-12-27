package com.apkmanager.app.repository

import android.content.Context
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.apkmanager.app.adb.AdbClient
import com.apkmanager.app.adb.AdbInstaller
import com.apkmanager.app.adb.AdbPairing
import com.apkmanager.app.adb.AdbServiceDiscovery
import com.apkmanager.app.data.ConnectionState
import com.apkmanager.app.data.PreferencesManager
import com.apkmanager.app.installer.SystemInstaller
import com.apkmanager.app.installer.LocalPackages
import com.apkmanager.app.installer.OfflineSession
import com.apkmanager.app.util.WirelessDebugging
import com.apkmanager.app.util.WirelessStatus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

/**
 * Owns the Wireless ADB connection for the whole app.
 *
 * The flow it drives, so no screen has to:
 * 1. [onForeground] refreshes [wirelessStatus], switches Wireless Debugging back on when
 *    allowed ([PreferencesManager.keepWirelessDebuggingOn] + WRITE_SECURE_SETTINGS) and
 *    starts mDNS discovery of the connect endpoint.
 * 2. Every newly advertised connect port is tried once automatically if the device is paired.
 * 3. [pairAndConnect] finds the pairing port by mDNS, pairs with just the 6-digit code,
 *    then waits for the connect endpoint and connects.
 * 4. After the first connection the app grants itself WRITE_SECURE_SETTINGS over ADB so
 *    step 1 can re-enable Wireless Debugging on its own later.
 */
class AdbRepository(private val context: Context) {

    companion object {
        private const val TAG = "AdbRepository"

        /** Shown when an action that has no non-ADB fallback runs without a connection. */
        const val ADB_REQUIRED_MESSAGE = "Wireless ADB isn't connected."

        private const val PAIRING_PORT_TIMEOUT_MS = 6_000L
        private const val CONNECT_PORT_TIMEOUT_MS = 12_000L
    }

    /** Outcome of [pairAndConnect]. */
    sealed class PairOutcome {
        data object Connected : PairOutcome()
        data object PairedNotConnected : PairOutcome()
        data class Failed(val message: String) : PairOutcome()
    }

    val local = LocalPackages(context)
    val offline = OfflineSession(context)

    fun setOfflineEnabled(enabled: Boolean) {
        scope.launch {
            if (enabled) {
                offline.enable()
                prepareOffline()
            } else operations.withLock { offline.stop(disable = true) }
        }
    }

    private suspend fun prepareOffline() {
        if (!foreground || autoConnectSuppressed || !isConnected || !wirelessStatus.value.developerOptions) return
        offline.start { command -> check(adbClient.executeShell(command).exitCode == 0) }
    }
    private val operations = Mutex()
    private val adbClient = AdbClient(context)
    private val preferencesManager = PreferencesManager(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** mDNS discovery of the ADB connection endpoint (`_adb-tls-connect._tcp`). */
    val connectDiscovery = AdbServiceDiscovery(context)

    /**
     * mDNS discovery of the temporary pairing endpoint (`_adb-tls-pairing._tcp`).
     * Kept separate: a pairing port must never be used as the connection port.
     */
    val pairingDiscovery = AdbServiceDiscovery(context)

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _wirelessStatus = MutableStateFlow(WirelessDebugging.status(context))
    val wirelessStatus: StateFlow<WirelessStatus> = _wirelessStatus.asStateFlow()

    val isPaired: Flow<Boolean> = preferencesManager.isPaired
    val autoConnectEnabled: Flow<Boolean> = preferencesManager.autoConnect
    val keepWirelessDebuggingOn: Flow<Boolean> = preferencesManager.keepWirelessDebuggingOn

    val isConnected: Boolean get() = adbClient.isConnected

    // Foreground, discovery and install requests can all arrive while the port is changing.
    private val session = Mutex()
    @Volatile private var foreground = false
    @Volatile private var autoConnectSuppressed = false
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var activeWifi: Network? = null
    private var networkRecheck: Job? = null

    // Android can report a Wi-Fi network before it is the active network and before
    // adbd has published the replacement port. Recheck briefly, without polling at idle.
    private fun scheduleNetworkRecheck() {
        networkRecheck?.cancel()
        networkRecheck = scope.launch {
            for (wait in listOf(1200L, 3000L, 5000L)) {
                delay(wait)
                if (!foreground || autoConnectSuppressed) return@launch
                refreshWirelessStatus()
                val status = wirelessStatus.value
                if (!status.developerOptions || !preferencesManager.autoConnect.first() ||
                    !preferencesManager.isPaired.first()) return@launch
                if (status.wifi && status.wirelessDebugging &&
                    connectionState.value.isConnected && isConnected) return@launch
                if ((connectionState.value as? ConnectionState.Error)?.keyRejected == true) return@launch
                if (!connectionState.value.isLoading) scope.launch { resumeWireless() }
            }
        }
    }

    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = networkChanged(network, true)
        override fun onLost(network: Network) = networkChanged(network, false)
    }

    private fun networkChanged(network: Network, available: Boolean) {
        scope.launch {
            if (!foreground || (!available && activeWifi != network)) return@launch
            val previous = activeWifi
            activeWifi = if (available) network else null
            val previousStatus = wirelessStatus.value
            refreshWirelessStatus()
            // Android also reports the current network immediately upon registration.
            if (available && previous == null && previousStatus.wifi && previousStatus == wirelessStatus.value) return@launch
            connectDiscovery.stopDiscovery()
            scheduleNetworkRecheck()
            resumeWireless()
        }
    }

    init {
        scope.launch {
            connectDiscovery.services.collect { services ->
                val port = services.firstOrNull()?.port ?: return@collect
                session.withLock {
                    if (!foreground || connectDiscovery.services.value.none { it.port == port }) return@withLock
                    if ((_connectionState.value as? ConnectionState.Connected)?.port == port && isConnected) return@withLock
                    refreshWirelessStatus()
                    if (!verifyLocked() && !wirelessStatus.value.wifi) scheduleNetworkRecheck()
                }
            }
        }
        observeWirelessSettings()
    }

    private fun observeWirelessSettings() {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                val wasOn = _wirelessStatus.value.wirelessDebugging
                refreshWirelessStatus()
                if (foreground && wasOn != _wirelessStatus.value.wirelessDebugging) scheduleNetworkRecheck()
                if (wasOn && !_wirelessStatus.value.wirelessDebugging) {
                    connectDiscovery.stopDiscovery()
                    scope.launch { session.withLock { dropTransport() } }
                } else if (foreground && !wasOn && _wirelessStatus.value.wirelessDebugging) {
                    scope.launch { resumeWireless() }
                }
            }
        }
        val resolver = context.contentResolver
        resolver.registerContentObserver(
            Settings.Global.getUriFor(WirelessDebugging.ADB_WIFI_ENABLED), false, observer
        )
        resolver.registerContentObserver(
            Settings.Global.getUriFor(WirelessDebugging.ADB_ALLOWED_CONNECTION_TIME), false, observer
        )
        resolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED), false, observer
        )
    }

    fun refreshWirelessStatus() {
        _wirelessStatus.value = WirelessDebugging.status(context)
        if (!_wirelessStatus.value.developerOptions && offline.state.value != OfflineSession.State.OFF) {
            scope.launch { operations.withLock { offline.stop(disable = true) } }
        }
    }

    /** Call when the app comes to the foreground. */
    fun onForeground() {
        if (foreground) return
        foreground = true
        local.refresh()
        refreshWirelessStatus()
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        runCatching { connectivity?.registerNetworkCallback(request, wifiCallback) }
            .onFailure { Log.w(TAG, "Wi-Fi monitoring unavailable", it) }
        scope.launch {
            resumeWireless()
            if (foreground && !isConnected && wirelessStatus.value.wifi) scheduleNetworkRecheck()
        }
    }

    private suspend fun resumeWireless() {
        if (!foreground) return
        if (!autoConnectSuppressed && preferencesManager.autoConnect.first()) ensureWirelessDebuggingOn()
        if (!foreground) return
        if (_wirelessStatus.value.wirelessDebugging) connectDiscovery.startDiscovery()
        if (verifyOrReconnect()) prepareOffline()
    }

    fun onBackground() {
        foreground = false
        activeWifi = null
        networkRecheck?.cancel()
        runCatching { connectivity?.unregisterNetworkCallback(wifiCallback) }
        connectDiscovery.stopDiscovery()
    }

    /**
     * Switches Wireless Debugging on by itself when the user allows it and the app holds
     * WRITE_SECURE_SETTINGS. Discovery then picks up the new port and auto-connect runs.
     */
    private suspend fun ensureWirelessDebuggingOn() {
        val status = _wirelessStatus.value
        if (!status.developerOptions || status.wirelessDebugging || !status.canSelfEnable || !status.wifi) return
        if (!preferencesManager.isPaired.first() || !preferencesManager.keepWirelessDebuggingOn.first()) return
        if (!foreground || autoConnectSuppressed) return
        if (WirelessDebugging.enable(context)) {
            Log.d(TAG, "Wireless Debugging re-enabled automatically")
        }
        refreshWirelessStatus()
    }

    /**
     * Actively tests if the ADB connection is truly responsive.
     * If broken, reconnects to the discovered mDNS port or the last known port.
     */
    suspend fun verifyOrReconnect(): Boolean = session.withLock { verifyLocked() }

    // A closed ADB socket must not end the separate local Binder session.
    private suspend fun dropTransport() {
        _connectionState.value = ConnectionState.Disconnected
        withContext(Dispatchers.IO) { adbClient.disconnect() }
    }

    private suspend fun verifyLocked(explicit: Boolean = false): Boolean {
        val status = wirelessStatus.value
        val activePort = (_connectionState.value as? ConnectionState.Connected)?.port
        val advertised = connectDiscovery.services.value.firstOrNull()?.port
        if (!status.wifi || !status.wirelessDebugging) {
            dropTransport()
            return false
        }
        if (activePort != null && advertised != null && advertised != activePort) dropTransport()
        if (adbClient.isConnected && adbClient.ping()) {
            if (!_connectionState.value.isConnected) {
                _connectionState.value = ConnectionState.Connected(preferencesManager.lastPort.first())
            }
            return true
        }
        if (_connectionState.value.isConnected) _connectionState.value = ConnectionState.Disconnected
        if (autoConnectSuppressed || !preferencesManager.isPaired.first()) return false
        if (!explicit && !preferencesManager.autoConnect.first()) return false

        val saved = preferencesManager.lastPort.first()
        return tryConnectionPorts(saved, { connectDiscovery.services.value.firstOrNull()?.port }) {
            connectLocked(it)
        }
    }

    suspend fun reconnect(): Boolean = session.withLock {
        autoConnectSuppressed = false
        refreshWirelessStatus()
        connectDiscovery.startDiscovery()
        verifyLocked(explicit = true)
    }

    /**
     * Pairs with just the 6-digit [code]. The pairing port comes from mDNS unless
     * [pairingPort] is given. On success, waits for the connect endpoint and connects.
     */
    suspend fun pairAndConnect(code: String, pairingPort: Int? = null): PairOutcome = session.withLock {
        try {
            pairLocked(code, pairingPort)
        } finally {
            if (_connectionState.value.isLoading) _connectionState.value = ConnectionState.Disconnected
            if (!foreground) connectDiscovery.stopDiscovery()
        }
    }

    private suspend fun pairLocked(code: String, pairingPort: Int?): PairOutcome {
        val port = pairingPort ?: awaitPairingPort()
            ?: return PairOutcome.Failed(
                "Couldn't find the pairing screen. Open \"Pair device with pairing code\" in Wireless debugging and try again."
            )

        _connectionState.value = ConnectionState.Pairing("Pairing…")
        when (val result = adbClient.pair(port, code)) {
            is AdbPairing.PairingResult.Success -> {
                preferencesManager.saveIsPaired(true)
                autoConnectSuppressed = false
            }
            AdbPairing.PairingResult.IdentityUnavailable -> {
                return PairOutcome.Failed("Cannot read the saved key. Retry first. To reset it, open Wireless ADB, then Advanced and Forget pairing.")
            }
            is AdbPairing.PairingResult.Failure -> {
                Log.w(TAG, "Pairing failed: ${result.error}")
                _connectionState.value = ConnectionState.Disconnected
                return PairOutcome.Failed("Pairing failed. Check the code — it changes every time the dialog opens.")
            }
        }

        _connectionState.value = ConnectionState.Pairing("Paired — connecting…")
        connectDiscovery.startDiscovery(AdbServiceDiscovery.SERVICE_TYPE_CONNECT)
        val connectPort = withTimeoutOrNull(CONNECT_PORT_TIMEOUT_MS) {
            connectDiscovery.services.first { it.isNotEmpty() }.first().port
        }
        _connectionState.value = ConnectionState.Disconnected
        if (connectPort == null) return PairOutcome.PairedNotConnected
        return if (connectLocked(connectPort)) PairOutcome.Connected else PairOutcome.PairedNotConnected
    }

    /** Waits briefly for the system pairing dialog to advertise its port. */
    suspend fun awaitPairingPort(): Int? {
        pairingDiscovery.startDiscovery(AdbServiceDiscovery.SERVICE_TYPE_PAIRING)
        return withTimeoutOrNull(PAIRING_PORT_TIMEOUT_MS) {
            pairingDiscovery.services.first { it.isNotEmpty() }.first().port
        }
    }

    /**
     * Connects to the ADB daemon on [port].
     */
    suspend fun connect(port: Int): Boolean = session.withLock {
        autoConnectSuppressed = false
        connectLocked(port)
    }

    private suspend fun connectLocked(port: Int): Boolean {
        _connectionState.value = ConnectionState.Connecting(port)
        try {
            return openPort(port)
        } finally {
            if (_connectionState.value.isLoading) _connectionState.value = ConnectionState.Disconnected
        }
    }

    private suspend fun openPort(port: Int): Boolean {
        val result = adbClient.connect(port)
        if (autoConnectSuppressed) {
            adbClient.disconnect()
            _connectionState.value = ConnectionState.Disconnected
            return false
        }

        return if (result.isSuccess) {
            preferencesManager.saveLastPort(port)
            _connectionState.value = ConnectionState.Connected(port)
            scope.launch { grantSecureSettingsIfNeeded() }
            scope.launch { prepareOffline() }
            true
        } else {
            _connectionState.value = connectionError(result.exceptionOrNull())
            false
        }
    }

    /**
     * Lets the app turn Wireless Debugging back on later without the Settings app.
     * `pm grant` of a development permission is allowed from the ADB shell.
     */
    private suspend fun grantSecureSettingsIfNeeded() {
        if (WirelessDebugging.canWriteSecureSettings(context)) return
        if (!preferencesManager.keepWirelessDebuggingOn.first()) return
        try {
            adbClient.executeShell("pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS")
        } catch (e: Exception) {
            Log.w(TAG, "Could not grant WRITE_SECURE_SETTINGS", e)
        }
        refreshWirelessStatus()
    }

    suspend fun setKeepWirelessDebuggingOn(keepOn: Boolean) {
        preferencesManager.saveKeepWirelessDebuggingOn(keepOn)
        if (keepOn && adbClient.isConnected) grantSecureSettingsIfNeeded()
    }

    suspend fun setAutoConnect(enabled: Boolean) {
        preferencesManager.saveAutoConnect(enabled)
    }

    /**
     * Disconnects on purpose; auto-connect stays off until the user connects again.
     */
    fun disconnect() {
        autoConnectSuppressed = true
        scope.launch { operations.withLock { offline.stop(disable = false) } }
        adbClient.disconnect()
        _connectionState.value = ConnectionState.Disconnected
    }

    /**
     * Pushes a local file to a remote destination via ADB sync.
     */
    suspend fun pushFile(localFile: java.io.File, remotePath: String) {
        adbClient.pushFile(localFile, remotePath)
    }

    /** Serialize commits and never retry a mutation on a different backend. */
    suspend fun install(apkUris: List<Uri>): AdbInstaller.InstallResult = operations.withLock {
        try {
            val active = offline.service()
            if (active == null) local.refresh()
            when {
                active != null -> local.install(apkUris, active)
                local.state.value == LocalPackages.State.READY -> local.install(apkUris)
                !verifyOrReconnect() -> SystemInstaller.install(context, apkUris)
                apkUris.size == 1 -> adbClient.installApk(apkUris.first())
                else -> adbClient.installSplitApks(apkUris)
            }
        } catch (e: Exception) {
            AdbInstaller.InstallResult.Failure(e.message ?: "Install failed")
        }
    }

    suspend fun uninstallPackage(packageName: String): AdbInstaller.InstallResult = operations.withLock {
        try {
            require(AdbClient.isValidPackageName(packageName))
            val active = offline.service()
            if (active == null) local.refresh()
            when {
                active != null -> local.uninstall(packageName, active)
                local.state.value == LocalPackages.State.READY -> local.uninstall(packageName)
                verifyOrReconnect() -> adbClient.uninstallPackage(packageName)
                else -> AdbInstaller.InstallResult.Failure(ADB_REQUIRED_MESSAGE)
            }
        } catch (e: Exception) {
            AdbInstaller.InstallResult.Failure(e.message ?: "Uninstall failed")
        }
    }

    /**
     * Lists installed packages with paths and installers in a single batch command.
     */
    suspend fun listPackagesDetailed(includeSystemApps: Boolean = false): List<com.apkmanager.app.adb.PackageEntry> {
        verifyOrReconnect()
        return adbClient.listPackagesDetailed(includeSystemApps)
    }

    /**
     * Lists installed packages.
     */
    suspend fun listPackages(includeSystemApps: Boolean = false): List<String> {
        verifyOrReconnect()
        return adbClient.listPackages(includeSystemApps)
    }

    /**
     * Gets package details.
     */
    suspend fun getPackageInfo(packageName: String): Map<String, String> {
        verifyOrReconnect()
        return adbClient.getPackageInfo(packageName)
    }

    /**
     * Gets the APK path for a package.
     */
    suspend fun getApkPath(packageName: String): String? {
        verifyOrReconnect()
        return adbClient.getApkPath(packageName)
    }

    /**
     * Executes a raw shell command via ADB.
     */
    suspend fun executeShell(command: String): com.apkmanager.app.adb.ShellResult {
        verifyOrReconnect()
        return try {
            adbClient.executeShell(command)
        } catch (e: Exception) {
            if (!adbClient.isConnected) {
                _connectionState.value = ConnectionState.Disconnected
            }
            throw e
        }
    }

    /**
     * Gets the preferences manager.
     */
    fun getPreferences(): PreferencesManager = preferencesManager

    suspend fun clearPairingState() = session.withLock {
        offline.stop(disable = true)
        disconnect()
        preferencesManager.saveIsPaired(false)
        preferencesManager.saveLastPort(0)
        try {
            adbClient.forgetIdentity()
        } catch (e: Exception) {
            Log.w(TAG, "Could not remove pairing", e)
            _connectionState.value = ConnectionState.Error("Could not remove the saved key.")
        }
    }
}
