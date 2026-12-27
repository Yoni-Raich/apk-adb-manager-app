package com.apkmanager.app

import android.app.Application
import com.apkmanager.app.repository.AdbRepository
import com.apkmanager.app.repository.PackageRepository
import java.io.File

/**
 * Application class for the APK Manager app.
 * Initializes shared repositories for dependency injection.
 */
class ApkManagerApplication : Application() {

    lateinit var adbRepository: AdbRepository
        private set

    lateinit var packageRepository: PackageRepository
        private set

    lateinit var appUpdateRepository: com.apkmanager.app.repository.AppUpdateRepository
        private set

    lateinit var gitHubClient: com.apkmanager.app.data.updater.GitHubClient
        private set

    lateinit var storeRepository: com.apkmanager.app.repository.StoreRepository
        private set

    lateinit var selfUpdateRepository: com.apkmanager.app.repository.SelfUpdateRepository
        private set

    override fun onCreate() {
        super.onCreate()

        cleanStaleCache()

        gitHubClient = com.apkmanager.app.data.updater.GitHubClient()
        adbRepository = AdbRepository(this)
        packageRepository = PackageRepository(adbRepository, this)
        appUpdateRepository = com.apkmanager.app.repository.AppUpdateRepository(this, adbRepository.getPreferences(), adbRepository, gitHubClient)
        storeRepository = com.apkmanager.app.repository.StoreRepository(this, adbRepository, gitHubClient)
        selfUpdateRepository = com.apkmanager.app.repository.SelfUpdateRepository(this, adbRepository, gitHubClient)
    }

    private fun cleanStaleCache() {
        try {
            val subdirs = listOf("apk_temp", "store_downloads", "self_update", "updates")
            for (sub in subdirs) {
                File(cacheDir, sub).listFiles()?.forEach { it.delete() }
            }
        } catch (_: Exception) {}
    }
}
