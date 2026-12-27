package com.apkmanager.app.repository

import com.apkmanager.app.data.PackageInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Repository for managing the list of installed packages.
 * Provides caching and search/filter capabilities.
 */
class PackageRepository(
    private val adbRepository: AdbRepository,
    private val context: android.content.Context? = null
) {

    private val _packages = MutableStateFlow<List<PackageInfo>>(emptyList())
    val packages: StateFlow<List<PackageInfo>> = _packages.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    @Volatile private var cachedPackages: List<PackageInfo> = emptyList()

    /**
     * One PackageManager snapshot of the current profile, including updated system apps.
     */
    suspend fun refresh(includeSystemApps: Boolean = false) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        _isLoading.value = true
        try {
            val pm = context?.packageManager
            val packages = if (pm != null) {
                val localList = try {
                    pm.getInstalledPackages(0)
                } catch (e: Exception) {
                    emptyList()
                }
                localList.mapNotNull { pInfo ->
                    val appInfo = pInfo.applicationInfo
                    val isSystem = (appInfo?.flags?.let { it and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0 }) == true
                    if (!includeSystemApps && isSystem) return@mapNotNull null
                    PackageInfo(
                        packageName = pInfo.packageName,
                        versionName = pInfo.versionName ?: "",
                        versionCode = androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(pInfo).toString(),
                        apkPath = appInfo?.sourceDir ?: "",
                        firstInstallTime = pInfo.firstInstallTime.toString(),
                        lastUpdateTime = pInfo.lastUpdateTime.toString(),
                        targetSdk = appInfo?.targetSdkVersion?.toString() ?: "",
                        isSystemApp = isSystem
                    )
                }
            } else {
                emptyList()
            }

            cachedPackages = packages.distinctBy { it.packageName }.sortedBy { it.packageName }
            _packages.value = cachedPackages
        } finally {
            _isLoading.value = false
        }
    }

    /**
     * Searches packages by name.
     */
    fun search(query: String) {
        if (query.isBlank()) {
            _packages.value = cachedPackages
        } else {
            _packages.value = cachedPackages.filter {
                it.packageName.contains(query, ignoreCase = true) ||
                it.displayName.contains(query, ignoreCase = true)
            }
        }
    }
}
