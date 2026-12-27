package com.apkmanager.app.installer

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import com.apkmanager.app.adb.AdbInstaller.InstallResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku

/** Optional package-only client. The external Shizuku manager owns start, stop and consent. */
class LocalPackages(private val context: Context) {
    enum class State { MISSING, STOPPED, NEEDS_PERMISSION, DENIED, READY, UNSUPPORTED }

    private val status = MutableStateFlow(State.STOPPED)
    val state = status.asStateFlow()
    private val userId get() = Process.myUserHandle().hashCode()

    init {
        Shizuku.addBinderReceivedListenerSticky { refresh() }
        Shizuku.addBinderDeadListener { status.value = State.STOPPED }
        Shizuku.addRequestPermissionResultListener { code, _ -> if (code == 43) refresh() }
        refresh()
    }

    fun refresh() {
        status.value = runCatching {
            when {
                !Shizuku.pingBinder() -> if (context.packageManager.getLaunchIntentForPackage(MANAGER) == null)
                    State.MISSING else State.STOPPED
                Shizuku.isPreV11() || Shizuku.getVersion() < 12 || Shizuku.getUid() != 2000 -> State.UNSUPPORTED
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> State.READY
                Shizuku.shouldShowRequestPermissionRationale() -> State.DENIED
                else -> State.NEEDS_PERMISSION
            }
        }.getOrDefault(State.STOPPED)
    }

    fun requestAccess() {
        refresh()
        if (status.value == State.NEEDS_PERMISSION) {
            runCatching { Shizuku.requestPermission(43) }.onFailure { refresh() }
        }
    }

    suspend fun install(uris: List<Uri>, session: IPackageActions? = null) = perform(session) { service ->
        val parts = mutableListOf<ParcelFileDescriptor>()
        try {
            uris.forEach { uri ->
                parts.add(requireNotNull(context.contentResolver.openFileDescriptor(uri, "r")))
            }
            service.install(parts.toTypedArray(), userId)
        } finally {
            parts.forEach { runCatching { it.close() } }
        }
    }

    suspend fun uninstall(name: String, session: IPackageActions? = null) = perform(session) { it.uninstall(name, userId) }

    private suspend fun perform(
        session: IPackageActions?,
        action: (IPackageActions) -> String
    ): InstallResult = withContext(Dispatchers.IO) {
        if (session != null) return@withContext try {
            val error = action(session)
            if (error.isEmpty()) InstallResult.Success() else InstallResult.Failure(error)
        } catch (_: Exception) {
            InstallResult.Failure("Local session ended. Check the app before trying again.")
        }
        val ready = CompletableDeferred<IPackageActions>()
        val args = Shizuku.UserServiceArgs(ComponentName(context, LocalPackageService::class.java))
            .processNameSuffix("packages").daemon(false).version(1)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                ready.complete(IPackageActions.Stub.asInterface(service))
            }
            override fun onServiceDisconnected(name: ComponentName) {
                ready.completeExceptionally(IllegalStateException("Shizuku disconnected"))
            }
        }
        try {
            refresh()
            check(status.value == State.READY) { "Open Shizuku and check access." }
            Shizuku.bindUserService(args, connection)
            val service = withTimeout(12000) { ready.await() }
            val error = action(service)
            if (error.isEmpty()) InstallResult.Success() else InstallResult.Failure(error)
        } catch (e: Exception) {
            refresh()
            // Do not replay an operation whose commit may already have succeeded.
            InstallResult.Failure("Shizuku: ${e.message ?: "check app status before retrying"}")
        } finally {
            runCatching { Shizuku.unbindUserService(args, connection, true) }
        }
    }

    companion object { const val MANAGER = "moe.shizuku.privileged.api" }
}
