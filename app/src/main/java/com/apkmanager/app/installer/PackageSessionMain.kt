package com.apkmanager.app.installer

import android.content.Context
import android.app.ActivityManager
import android.content.AttributionSource
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Bundle
import android.os.Looper
import android.os.Process
import android.util.Log
import kotlin.system.exitProcess

internal const val SHELL_UID = 2000

/** Entry point for the paired ADB shell. No network socket, shell RPC or boot receiver. */
object PackageSessionMain {
    @JvmStatic
    fun main(args: Array<String>) {
        try {
            check(Process.myUid() == SHELL_UID && args.size == 1)
            Looper.prepareMainLooper()
            // app_process has no Application. Obtain a resolver attributed to the actual shell UID.
            val thread = Class.forName("android.app.ActivityThread")
            val instance = thread.getMethod("systemMain").invoke(null)
            val system = thread.getMethod("getSystemContext").invoke(instance) as Context
            val shell = system.createPackageContext("com.android.shell", 0)
            val owner = shell.packageManager.getPackageUid("com.apkmanager.app", 0)
            val service = LocalPackageService(owner)
            val reply = attach(args.single(), service)
            val app = checkNotNull(reply?.getBinder("lease"))
            app.linkToDeath({ exitProcess(0) }, 0)
            Looper.loop()
        } catch (e: Throwable) {
            Log.w("PackageSession", "Cannot start local package service", e)
        }
        exitProcess(1)
    }

    // A shell command has no registered ApplicationThread. Like Android's "content" command,
    // use the external provider API with the shell's own UID and release the handle immediately.
    private fun attach(ticket: String, service: IBinder): Bundle? {
        val authority = "com.apkmanager.app.session"
        val token = Binder()
        val manager = ActivityManager::class.java.getMethod("getService").invoke(null)
        val am = Class.forName("android.app.IActivityManager")
        val acquire = am.methods.single { it.name == "getContentProviderExternal" && it.parameterCount == 4 }
        val release = am.methods.single { it.name == "removeContentProviderExternalAsUser" }
        val holder = checkNotNull(acquire.invoke(manager, authority, 0, token, "APK Manager"))
        try {
            val provider = holder.javaClass.getField("provider").get(holder)
            val api = Class.forName("android.content.IContentProvider")
            val data = Bundle().apply { putBinder("service", service) }
            val result = if (Build.VERSION.SDK_INT >= 31) {
                val caller = AttributionSource.Builder(Process.myUid()).setPackageName("com.android.shell").build()
                api.methods.single { it.name == "call" && it.parameterCount == 5 }
                    .invoke(provider, caller, authority, "attach", ticket, data)
            } else {
                api.methods.single { it.name == "call" && it.parameterCount == 6 }
                    .invoke(provider, "com.android.shell", null, authority, "attach", ticket, data)
            }
            return result as? Bundle
        } finally {
            release.invoke(manager, authority, token, 0)
        }
    }
}
