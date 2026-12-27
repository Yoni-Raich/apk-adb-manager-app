package com.apkmanager.app.repository

import com.apkmanager.app.installer.DownloadPolicy
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import com.apkmanager.app.adb.AdbInstaller
import com.apkmanager.app.data.updater.GitHubAsset
import com.apkmanager.app.data.updater.GitHubClient
import com.apkmanager.app.data.updater.GitHubRelease
import com.apkmanager.app.data.updater.UpdateStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Manages self-updating for APK Manager (com.apkmanager.app) directly from GitHub Releases
 * and performing silent ADB self-installation.
 */
class SelfUpdateRepository(
    private val context: Context,
    private val adbRepository: AdbRepository,
    private val gitHubClient: GitHubClient = GitHubClient()
) {

    companion object {
        private const val TAG = "SelfUpdateRepository"
        const val SELF_REPO = "Yoni-Raich/apk-adb-manager-app"
    }

    data class SelfUpdateInfo(
        val currentVersionName: String,
        val currentVersionCode: Long,
        val latestRelease: GitHubRelease? = null,
        val latestAsset: GitHubAsset? = null,
        val status: UpdateStatus = UpdateStatus.Idle
    )

    fun getCurrentVersionName(): String {
        return try {
            val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
            pkg.versionName ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }
    }

    fun getCurrentVersionCode(): Long {
        return try {
            val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
            PackageInfoCompat.getLongVersionCode(pkg)
        } catch (_: Exception) {
            1L
        }
    }

    /**
     * Checks if a new release of APK Manager is available on GitHub.
     */
    suspend fun checkSelfUpdate(forceRefresh: Boolean = false): SelfUpdateInfo = withContext(Dispatchers.IO) {
        val currentVerName = getCurrentVersionName()
        val currentVerCode = getCurrentVersionCode()

        val result = gitHubClient.getLatestRelease(SELF_REPO, forceRefresh)

        result.fold(
            onSuccess = { release ->
                val bestAsset = gitHubClient.findBestAssetForDevice(release.assets)
                if (bestAsset == null) {
                    SelfUpdateInfo(
                        currentVersionName = currentVerName,
                        currentVersionCode = currentVerCode,
                        latestRelease = release,
                        status = UpdateStatus.Error("No compatible APK asset found in release ${release.tagName}")
                    )
                } else if (com.apkmanager.app.util.VersionComparator.isNewerVersion(currentVerName, release.cleanVersion)) {
                    SelfUpdateInfo(
                        currentVersionName = currentVerName,
                        currentVersionCode = currentVerCode,
                        latestRelease = release,
                        latestAsset = bestAsset,
                        status = UpdateStatus.UpdateAvailable(release, bestAsset)
                    )
                } else {
                    SelfUpdateInfo(
                        currentVersionName = currentVerName,
                        currentVersionCode = currentVerCode,
                        latestRelease = release,
                        latestAsset = bestAsset,
                        status = UpdateStatus.UpToDate
                    )
                }
            },
            onFailure = { error ->
                SelfUpdateInfo(
                    currentVersionName = currentVerName,
                    currentVersionCode = currentVerCode,
                    status = UpdateStatus.Error(error.message ?: "Failed to check for self update")
                )
            }
        )
    }

    /** Android replaces this process after installation commits. */
    suspend fun installSelfUpdate(
        asset: GitHubAsset,
        onProgress: (UpdateStatus) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        val cacheDir = File(context.cacheDir, "self_update").apply { mkdirs() }
        var temporary: File? = null
        try {
            val apkFile = File.createTempFile("download-", ".apk", cacheDir).also { temporary = it }
            onProgress(UpdateStatus.Downloading(0f, 0L, asset.size))

            val downloadResult = gitHubClient.downloadAsset(asset, apkFile) { progress, downloaded, total ->
                onProgress(UpdateStatus.Downloading(progress, downloaded, total))
            }

            if (downloadResult.isFailure) {
                val errorMsg = downloadResult.exceptionOrNull()?.message ?: "Download failed"
                onProgress(UpdateStatus.Error(errorMsg))
                return@withContext false
            }

            onProgress(UpdateStatus.Installing("Verifying update…"))
            DownloadPolicy.check(context, apkFile, listOf(context.packageName), true)
            onProgress(UpdateStatus.Installing("Installing update…"))
            when (val result = adbRepository.install(listOf(Uri.fromFile(apkFile)))) {
                is AdbInstaller.InstallResult.Success -> {
                    onProgress(UpdateStatus.Success("Updated"))
                    true
                }
                is AdbInstaller.InstallResult.Failure -> {
                    onProgress(UpdateStatus.Error(result.error))
                    false
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Self update error", e)
            onProgress(UpdateStatus.Error(e.message ?: "Self update error"))
            false
        } finally {
            temporary?.delete()
        }
    }
}
