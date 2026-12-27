package com.apkmanager.app.ui.screens.installer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.apkmanager.app.adb.AdbInstaller
import com.apkmanager.app.data.ApkFileInfo
import com.apkmanager.app.repository.AdbRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import java.io.File

/**
 * State of an install run.
 */
sealed class InstallProgress {
    data object Idle : InstallProgress()
    data object Preparing : InstallProgress()
    data class Installing(val message: String) : InstallProgress()
    data class Success(val message: String) : InstallProgress()
    data class Failure(val message: String) : InstallProgress()
}

/**
 * ViewModel for the Installer screen: silent over ADB, Android's installer without it.
 */
class InstallerViewModel(
    private val adbRepository: AdbRepository
) : ViewModel() {

    private val _selectedApks = MutableStateFlow<List<ApkFileInfo>>(emptyList())
    val selectedApks: StateFlow<List<ApkFileInfo>> = _selectedApks.asStateFlow()

    private val _installProgress = MutableStateFlow<InstallProgress>(InstallProgress.Idle)
    val installProgress: StateFlow<InstallProgress> = _installProgress.asStateFlow()

    private var reading: Job? = null
    private var staged: List<File> = emptyList()
    private var installing = false
    private var closed = false

    /** Resolve providers on IO. Preview and install always refer to the same private snapshot. */
    fun onApksSelected(context: Context, uris: List<Uri>) {
        if (installing || uris.isEmpty()) return
        reset()
        val app = context.applicationContext
        _installProgress.value = InstallProgress.Preparing
        reading = viewModelScope.launch {
            val copies = mutableListOf<File>()
            try {
                val items = withContext(Dispatchers.IO) {
                    val dir = File(app.cacheDir, "apk_temp").apply { mkdirs() }
                    uris.map { uri ->
                        ensureActive()
                        val name = runCatching {
                            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "app.apk"
                        val file = File.createTempFile("selected-", ".apk", dir).also { copies += it }
                        checkNotNull(app.contentResolver.openInputStream(uri)) { "Cannot read $name" }.use { input ->
                            file.outputStream().buffered().use { out ->
                                val buffer = ByteArray(65536)
                                while (true) {
                                    ensureActive()
                                    val size = input.read(buffer)
                                    if (size < 0) break
                                    out.write(buffer, 0, size)
                                }
                            }
                        }
                        require(file.length() > 0) { "Empty APK" }
                        val info = app.packageManager.getPackageArchiveInfo(file.path, 0)
                        ApkFileInfo(Uri.fromFile(file), name, file.length(), info?.packageName.orEmpty(),
                            info?.versionName.orEmpty(), info?.longVersionCode ?: 0)
                    }
                }
                staged = copies.toList()
                copies.clear()
                _selectedApks.value = items
                _installProgress.value = InstallProgress.Idle
            } catch (e: Exception) {
                ensureActive()
                _installProgress.value = InstallProgress.Failure(e.message ?: "Cannot read APK")
            } finally {
                copies.forEach { it.delete() }
            }
        }
    }

    /**
     * Installs the selected APK(s) silently over ADB.
     */
    fun install() {
        val apks = _selectedApks.value
        if (apks.isEmpty() || _installProgress.value is InstallProgress.Installing) return

        viewModelScope.launch {
            _installProgress.value = InstallProgress.Installing(
                if (apks.size == 1) "Installing ${apks[0].fileName}" else "Installing ${apks.size} parts"
            )
            installing = true
            val result = try {
                adbRepository.install(apks.map { it.uri })
            } finally {
                installing = false
                if (closed) discard()
            }
            _installProgress.value = when (result) {
                is AdbInstaller.InstallResult.Success -> InstallProgress.Success("Installed")
                is AdbInstaller.InstallResult.Failure -> InstallProgress.Failure(result.error)
            }
        }
    }

    /**
     * Resets the installer state.
     */
    private fun discard() {
        staged.forEach { it.delete() }
        staged = emptyList()
    }

    override fun onCleared() {
        closed = true
        if (!installing) discard()
    }

    fun reset() {
        if (installing) return
        reading?.cancel()
        discard()
        _selectedApks.value = emptyList()
        _installProgress.value = InstallProgress.Idle
    }

    class Factory(private val adbRepository: AdbRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return InstallerViewModel(adbRepository) as T
        }
    }
}
