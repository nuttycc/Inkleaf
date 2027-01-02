package com.exio.inkleaf.ui

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.update.ApkDownloadProgress
import com.exio.inkleaf.update.AppUpdate
import com.exio.inkleaf.update.AppUpdateApkDownloader
import com.exio.inkleaf.update.AppUpdateCheckResult
import com.exio.inkleaf.update.AppUpdateChecker
import com.exio.inkleaf.update.AppUpdateEntry
import com.exio.inkleaf.update.AppUpdateInstaller
import com.exio.inkleaf.update.AppUpdatePlatform
import com.exio.inkleaf.update.AppUpdateState
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class AppUpdateViewModel(app: Application) : AndroidViewModel(app) {
    private val application = app as InkleafApplication
    private val resumed = MutableStateFlow(false)

    private val platform =
        object : AppUpdatePlatform {
            override suspend fun check(): AppUpdateCheckResult =
                AppUpdateChecker(app, application.onlineImageCallFactory).check()

            override suspend fun download(
                entry: AppUpdateEntry,
                onProgress: (ApkDownloadProgress) -> Unit,
            ): File =
                AppUpdateApkDownloader(app, application.onlineImageCallFactory)
                    .download(entry, onProgress)

            override fun hasInstallPermission(): Boolean =
                AppUpdateInstaller.hasInstallPermission(app)

            override suspend fun install(
                ready: AppUpdateState.ReadyToInstall,
                onConfirmation: (Intent) -> Unit,
            ) = AppUpdateInstaller.install(app, ready, resumed, onConfirmation)
        }

    private val update = AppUpdate(scope = viewModelScope, platform = platform)

    val uiState: StateFlow<AppUpdateState> = update.state

    fun checkForUpdate() {
        update.check()
    }

    fun download(offer: AppUpdateEntry) {
        update.download(offer)
    }

    fun install(ready: AppUpdateState.ReadyToInstall, requestPermission: () -> Unit) {
        update.install(ready, requestPermission)
    }

    fun setResumed(value: Boolean) {
        resumed.value = value
    }

    fun confirm(state: AppUpdateState.NeedsConfirmation, launch: (Intent) -> Unit) {
        update.confirm(state, launch)
    }

    fun onInstallPermissionResult() {
        update.onInstallPermissionResult()
    }

    fun retryInstall() {
        update.retryInstall()
    }

    fun dismissState() {
        update.dismissState()
    }

    fun consumeUpToDate() {
        update.consumeUpToDate()
    }

    suspend fun checkOnSettingsEntry(): AppUpdateCheckResult? = update.checkSilently()
}
