package com.exio.inkleaf.update

import android.content.Intent
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The observable state of one app update attempt. */
sealed interface AppUpdateState {
    data object Idle : AppUpdateState

    data object Checking : AppUpdateState

    data class UpdateAvailable(val entry: AppUpdateEntry) : AppUpdateState

    data class Downloading(val progress: Float) : AppUpdateState

    /** Only the resumed settings screen may hand this download to the system. */
    class ReadyToInstall(internal val apk: File, internal val entry: AppUpdateEntry) :
        AppUpdateState

    class AwaitingInstallPermission(internal val ready: ReadyToInstall) : AppUpdateState

    data object Installing : AppUpdateState

    class NeedsConfirmation(internal val intent: Intent) : AppUpdateState

    data object UpToDate : AppUpdateState

    data class Error(val message: String) : AppUpdateState
}

/** The platform work behind [AppUpdate]: manifest, APK transfer and package installation. */
internal interface AppUpdatePlatform {
    suspend fun check(): AppUpdateCheckResult

    suspend fun download(entry: AppUpdateEntry, onProgress: (ApkDownloadProgress) -> Unit): File

    fun hasInstallPermission(): Boolean

    suspend fun install(ready: AppUpdateState.ReadyToInstall, onConfirmation: (Intent) -> Unit)
}

/**
 * Owns the app update flow: check against the remote manifest, download the APK, ask for install
 * permission when needed, and hand the APK to the system installer.
 *
 * Re-check the offered release before downloading. The APK belongs to this attempt's install
 * states; the permission launcher always belongs to the current settings screen.
 */
internal class AppUpdate(
    private val scope: CoroutineScope,
    private val platform: AppUpdatePlatform,
) {
    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state: StateFlow<AppUpdateState> = _state.asStateFlow()
    private var manualRevision = 0L
    private var installation: Job? = null

    /** An explicit check or download takes precedence over a pending settings-entry check. */
    suspend fun checkSilently(): AppUpdateCheckResult? {
        if (_state.value != AppUpdateState.Idle) return null
        val revision = manualRevision
        return checkManifest().takeIf { revision == manualRevision }
    }

    fun check(): Job? {
        when (_state.value) {
            AppUpdateState.Idle,
            AppUpdateState.UpToDate,
            is AppUpdateState.Error -> Unit
            else -> return null
        }
        manualRevision++
        _state.value = AppUpdateState.Checking
        return scope.launch {
            _state.value =
                when (val result = checkManifest()) {
                    AppUpdateCheckResult.UpToDate -> AppUpdateState.UpToDate
                    is AppUpdateCheckResult.UpdateAvailable ->
                        AppUpdateState.UpdateAvailable(result.entry)
                    is AppUpdateCheckResult.Error -> AppUpdateState.Error(result.message)
                }
        }
    }

    fun download(offer: AppUpdateEntry): Job? {
        when (val current = _state.value) {
            AppUpdateState.Idle -> Unit // Inline offer from the settings-entry check.
            is AppUpdateState.UpdateAvailable -> if (current.entry != offer) return null
            else -> return null
        }
        manualRevision++
        _state.value = AppUpdateState.Downloading(0f)
        return scope.launch {
            val result = checkManifest()
            if (result !is AppUpdateCheckResult.UpdateAvailable) {
                val message = (result as? AppUpdateCheckResult.Error)?.message ?: "更新信息已过期，请重新检查"
                _state.value = AppUpdateState.Error(message)
                return@launch
            }
            if (result.entry != offer) {
                _state.value = AppUpdateState.UpdateAvailable(result.entry)
                return@launch
            }

            try {
                val apk =
                    platform.download(result.entry) { progress ->
                        val fraction =
                            if (progress.totalBytes != null && progress.totalBytes > 0) {
                                (progress.downloadedBytes.toFloat() / progress.totalBytes).coerceIn(
                                    0f,
                                    1f,
                                )
                            } else {
                                0f
                            }
                        _state.value = AppUpdateState.Downloading(fraction)
                    }
                _state.value = AppUpdateState.ReadyToInstall(apk, result.entry)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value = AppUpdateState.Error("下载失败: ${error.message ?: "未知错误"}")
            }
        }
    }

    fun install(ready: AppUpdateState.ReadyToInstall, requestPermission: () -> Unit) {
        if (_state.value !== ready) return
        try {
            if (!platform.hasInstallPermission()) {
                _state.value = AppUpdateState.AwaitingInstallPermission(ready)
                requestPermission()
                return
            }
        } catch (_: Exception) {
            _state.value = AppUpdateState.Error("无法启动安装，请检查安装权限后重试")
            return
        }
        _state.value = AppUpdateState.Installing
        installation =
            scope.launch {
                try {
                    platform.install(ready) { _state.value = AppUpdateState.NeedsConfirmation(it) }
                    _state.value = AppUpdateState.Idle
                } catch (error: CancellationException) {
                    throw error
                } catch (error: AppInstallException) {
                    _state.value = AppUpdateState.Error(error.message ?: "无法安装更新")
                } catch (_: Exception) {
                    _state.value = AppUpdateState.Error("无法安装更新，请检查安装权限和剩余空间后重试")
                }
            }
    }

    fun confirm(state: AppUpdateState.NeedsConfirmation, launch: (Intent) -> Unit) {
        if (_state.value !== state) return
        _state.value = AppUpdateState.Installing
        try {
            launch(state.intent)
        } catch (_: Exception) {
            installation?.cancel()
            _state.value = AppUpdateState.Error("无法打开系统安装确认，请重试")
        }
    }

    fun onInstallPermissionResult() {
        if (_state.value !is AppUpdateState.AwaitingInstallPermission) return
        // Denial leaves the dialog open. Only an explicit retry may launch settings again.
        try {
            if (platform.hasInstallPermission()) retryInstall()
        } catch (_: Exception) {
            _state.value = AppUpdateState.Error("无法检查安装权限，请稍后重试")
        }
    }

    fun retryInstall() {
        val waiting = _state.value as? AppUpdateState.AwaitingInstallPermission ?: return
        _state.value = waiting.ready
    }

    fun dismissState() {
        when (_state.value) {
            is AppUpdateState.UpdateAvailable,
            is AppUpdateState.AwaitingInstallPermission,
            is AppUpdateState.Error -> _state.value = AppUpdateState.Idle
            else -> Unit
        }
    }

    fun consumeUpToDate() {
        if (_state.value is AppUpdateState.UpToDate) {
            _state.value = AppUpdateState.Idle
        }
    }

    private suspend fun checkManifest(): AppUpdateCheckResult =
        try {
            platform.check()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            AppUpdateCheckResult.Error("无法检查更新，请稍后重试")
        }
}
