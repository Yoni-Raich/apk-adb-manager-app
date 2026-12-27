package com.apkmanager.app.installer

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import com.apkmanager.app.ApkManagerApplication

/** Only accepts a shell callback for one pending, user-enabled launch. Never returns the service. */
class SessionProvider : ContentProvider() {
    private val lease = Binder()

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (Binder.getCallingUid() != SHELL_UID || method != "attach" || arg == null) return null
        val service = extras?.getBinder("service") ?: return null
        val app = context?.applicationContext as? ApkManagerApplication ?: return null
        if (!app.adbRepository.offline.attach(arg, service)) return null
        return Bundle().apply { putBinder("lease", lease) }
    }

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
