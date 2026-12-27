package com.apkmanager.app.installer

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import java.io.File

internal data class ApkIdentity(val name: String, val version: Long, val signers: Set<String>)

internal object DownloadPolicy {
    fun check(context: Context, file: File, expected: Collection<String>, requireInstalled: Boolean) {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val apk = requireNotNull(pm.getPackageArchiveInfo(file.absolutePath, flags)) {
            "Cannot verify the downloaded APK."
        }
        val installed = try {
            pm.getPackageInfo(apk.packageName, flags)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        validate(apk.identity(), expected, installed?.identity(), requireInstalled)
    }

    private fun PackageInfo.identity() = ApkIdentity(packageName, longVersionCode,
        signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet().orEmpty())

    // Conservative policy: rotated signing keys require explicit review outside silent updates.
    fun validate(apk: ApkIdentity, expected: Collection<String>, installed: ApkIdentity?, requireInstalled: Boolean) {
        require(apk.name in expected) { "Wrong app in this release: ${apk.name}. Installation stopped." }
        require(apk.signers.isNotEmpty()) { "No verified signing certificate." }
        require(!requireInstalled || installed != null) { "App no longer installed. Refresh the list." }
        if (installed != null) {
            require(apk.name == installed.name && installed.signers == apk.signers) {
                "Signing certificate differs from the installed app."
            }
            require(apk.version >= installed.version) { "This APK is older than the installed app." }
        }
    }
}
