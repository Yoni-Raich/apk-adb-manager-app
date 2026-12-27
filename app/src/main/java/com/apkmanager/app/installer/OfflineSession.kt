package com.apkmanager.app.installer

import android.content.Context
import android.os.IBinder
import android.os.Process
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** One opt-in, process-scoped Binder session. Only the preference survives process death. */
class OfflineSession(context: Context) {
    enum class State { OFF, WAITING, STARTING, READY, FAILED }

    private val prefs = context.getSharedPreferences("local_install", Context.MODE_PRIVATE)
    private val apk = context.applicationInfo.sourceDir
    private val status = MutableStateFlow(if (prefs.getBoolean("enabled", false)) State.WAITING else State.OFF)
    val state = status.asStateFlow()
    private var pending: String? = null
    private var signal: CompletableDeferred<Unit>? = null
    private var binder: IBinder? = null

    @Synchronized
    fun service(): IPackageActions? = binder?.takeIf { it.isBinderAlive }?.let { IPackageActions.Stub.asInterface(it) }

    @Synchronized
    fun enable() {
        prefs.edit().putBoolean("enabled", true).apply()
        if (status.value == State.OFF || status.value == State.FAILED) status.value = State.WAITING
    }

    suspend fun stop(disable: Boolean) {
        val previous = synchronized(this) {
            if (disable) prefs.edit().putBoolean("enabled", false).apply()
            if (status.value != State.OFF) status.value = if (disable) State.OFF else State.WAITING
            pending = null
            signal?.complete(Unit)
            signal = null
            service().also { binder = null }
        }
        if (previous != null) withContext(Dispatchers.IO) { runCatching { previous.destroy() } }
    }

    @Synchronized
    internal fun attach(ticket: String, remote: IBinder): Boolean {
        if (pending != ticket || status.value != State.STARTING) return false
        remote.linkToDeath({
            synchronized(this) {
                if (binder === remote) {
                    binder = null
                    status.value = State.WAITING
                }
            }
        }, 0)
        pending = null
        binder = remote
        status.value = State.READY
        signal?.complete(Unit)
        signal = null
        return true
    }

    suspend fun start(launch: suspend (String) -> Unit) {
        val ticket = UUID.randomUUID().toString()
        val ready = CompletableDeferred<Unit>()
        synchronized(this) {
            if (status.value != State.WAITING) return
            status.value = State.STARTING
            pending = ticket
            signal = ready
        }
        try {
            // The shell context resolves the primary user's package. Never cross profiles.
            check(Process.myUserHandle().hashCode() == 0)
            check(apk.matches(Regex("/[a-zA-Z0-9_./~=+-]+")))
            withTimeoutOrNull(9000) {
                launch("CLASSPATH='$apk' /system/bin/setsid /system/bin/app_process /system/bin " +
                    "--nice-name=apkmanager.packages com.apkmanager.app.installer.PackageSessionMain " +
                    "$ticket </dev/null >/dev/null 2>&1 &")
                ready.await()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Other install methods remain available.
        } finally {
            synchronized(this) {
                if (pending == ticket) {
                    pending = null
                    signal = null
                    status.value = State.FAILED
                }
            }
        }
    }
}
