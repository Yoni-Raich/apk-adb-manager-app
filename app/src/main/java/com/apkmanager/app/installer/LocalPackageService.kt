package com.apkmanager.app.installer

import android.os.Binder
import android.os.UserHandle
import android.os.ParcelFileDescriptor
import com.apkmanager.app.adb.AdbClient
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/** Shizuku checks access for its own service. The built-in service pins the app UID and profile. */
class LocalPackageService(private val owner: Int? = null) : IPackageActions.Stub() {
    private fun checkOwner(userId: Int? = null) {
        if (owner == null) return
        check(Binder.getCallingUid() == owner)
        check(userId == null || userId == UserHandle.getUserHandleForUid(owner).hashCode())
    }

    override fun destroy(): Nothing {
        checkOwner()
        exitProcess(0)
    }

    override fun uninstall(packageName: String, userId: Int): String = result {
        checkOwner(userId)
        require(AdbClient.isValidPackageName(packageName) && userId >= 0)
        pm("uninstall", "--user", userId.toString(), packageName)
    }

    override fun install(parts: Array<ParcelFileDescriptor>, userId: Int): String = result {
        try {
            checkOwner(userId)
            require(userId >= 0 && parts.isNotEmpty() && parts.all { it.statSize > 0 })
            val reply = pm("install-create", "-r", "--user", userId.toString(), "-S", parts.sumOf { it.statSize }.toString())
            val session = requireNotNull(Regex("""\[(\d+)]""").find(reply)?.groupValues?.get(1)) {
                "Android did not return a session ID"
            }
            try {
                parts.forEachIndexed { index, part ->
                    pm("install-write", "-S", part.statSize.toString(), session, "part$index.apk", "-", input = part)
                }
                pm("install-commit", session)
            } catch (e: Exception) {
                runCatching { pm("install-abandon", session) }
                throw e
            }
        } finally {
            parts.forEach { runCatching { it.close() } }
        }
    }

    private inline fun result(action: () -> Unit): String = try {
        action()
        ""
    } catch (e: Exception) {
        e.message?.takeIf { it.isNotEmpty() }?.take(500) ?: "Package operation failed"
    }

    private fun pm(vararg args: String, input: ParcelFileDescriptor? = null): String {
        val process = ProcessBuilder("/system/bin/pm", *args).redirectErrorStream(true).start()
        try {
            process.outputStream.use { out ->
                if (input != null) ParcelFileDescriptor.AutoCloseInputStream(input).use { it.copyTo(out, 65536) }
            }
            check(process.waitFor(120, TimeUnit.SECONDS)) { "Android package manager timed out" }
            val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
            check(process.exitValue() == 0 && output.lineSequence().any { it.startsWith("Success") }) {
                output.ifBlank { "Android rejected the request" }
            }
            return output
        } finally {
            process.destroy()
        }
    }
}
