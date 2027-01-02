package com.exio.inkleaf.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstaller.SessionParams
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import com.exio.inkleaf.BuildConfig
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class AppInstallException(message: String) : Exception(message)

object AppUpdateInstaller {
    private const val RESULT_TIMEOUT_MS = 180_000L

    // The settings ViewModel and the explicit broadcast receiver both run on the main thread.
    private class Attempt {
        var sessionId = -1
        val results = Channel<Intent>(Channel.BUFFERED)
    }

    private var active: Attempt? = null

    internal fun deliver(sessionId: Int, result: Intent): Boolean {
        val attempt = active ?: return false
        return attempt.sessionId == sessionId && attempt.results.trySend(result).isSuccess
    }

    internal suspend fun install(
        context: Context,
        ready: AppUpdateState.ReadyToInstall,
        resumed: StateFlow<Boolean>,
        onConfirmation: (Intent) -> Unit,
    ) {
        if (active != null) throw AppInstallException("已有更新正在安装，请稍后重试")
        val attempt = Attempt()
        active = attempt
        try {
            withContext(Dispatchers.IO) { verifyTarget(context, ready) }
            // The debug package has a different application ID. Its feed still offers release APKs.
            if (BuildConfig.DEBUG || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                resumed.first { it }
                context.startActivity(createInstallIntent(context, ready.apk))
            } else {
                installSession(context, ready, attempt, resumed, onConfirmation)
            }
        } finally {
            active = null
            attempt.results.close()
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyTarget(context: Context, ready: AppUpdateState.ReadyToInstall) {
        val info = context.packageManager.getPackageArchiveInfo(ready.apk.path, 0)
        if (
            info == null ||
                info.packageName != context.packageName.removeSuffix(".debug") ||
                info.longVersionCode != ready.entry.versionCode ||
                info.longVersionCode <= installedVersionCode(context)
        ) {
            throw AppInstallException("安装包与目标版本不符，请重新检查更新")
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private suspend fun installSession(
        context: Context,
        ready: AppUpdateState.ReadyToInstall,
        attempt: Attempt,
        resumed: StateFlow<Boolean>,
        onConfirmation: (Intent) -> Unit,
    ) =
        withContext(Dispatchers.IO) {
            val installer = context.packageManager.packageInstaller
            // Only one attempt can be active. A process death may have left an old session behind.
            installer.mySessions
                .filter { it.appPackageName == context.packageName }
                .forEach { runCatching { installer.abandonSession(it.sessionId) } }
            val params =
                SessionParams(SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(context.packageName)
                    setRequireUserAction(SessionParams.USER_ACTION_NOT_REQUIRED)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
                    }
                }
            val id = installer.createSession(params)
            var success = false
            try {
                installer.openSession(id).use { session ->
                    session.openWrite("base.apk", 0, ready.apk.length()).use { output ->
                        if (!ready.apk.verifyApk(ready.entry, output)) {
                            throw AppInstallException("安装包校验失败，请重新检查更新")
                        }
                        session.fsync(output)
                    }
                    val result =
                        Intent(context, AppUpdateReceiver::class.java)
                            .setAction(AppUpdateReceiver.RESULT)
                            .putExtra(PackageInstaller.EXTRA_SESSION_ID, id)
                    val callback =
                        PendingIntent.getBroadcast(
                            context,
                            id,
                            result,
                            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_MUTABLE,
                        )
                    // Staging may outlive a rotation or a trip to the home screen.
                    resumed.first { it }
                    AppUpdateReceiver.record(context, id, ready.entry.versionCode)
                    withContext(Dispatchers.Main.immediate) {
                        resumed.first { it }
                        attempt.sessionId = id
                        session.commit(callback.intentSender)
                    }
                }
                success =
                    withContext(Dispatchers.Main.immediate) { awaitResult(attempt, onConfirmation) }
            } finally {
                if (!success) {
                    runCatching { installer.abandonSession(id) }
                    AppUpdateReceiver.discard(context, id)
                }
            }
        }

    private suspend fun awaitResult(attempt: Attempt, onConfirmation: (Intent) -> Unit): Boolean {
        while (true) {
            val result =
                withTimeoutOrNull(RESULT_TIMEOUT_MS) { attempt.results.receive() }
                    ?: throw AppInstallException("等待安装结果超时，请重新检查更新")
            when (
                result.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            ) {
                PackageInstaller.STATUS_SUCCESS -> return true
                PackageInstaller.STATUS_FAILURE_ABORTED -> return false
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val confirmation =
                        IntentCompat.getParcelableExtra(
                            result,
                            Intent.EXTRA_INTENT,
                            Intent::class.java,
                        ) ?: throw AppInstallException("无法打开系统安装确认，请重试")
                    onConfirmation(confirmation)
                }
                PackageInstaller.STATUS_FAILURE_STORAGE ->
                    throw AppInstallException("存储空间不足，请清理后重试")
                PackageInstaller.STATUS_FAILURE_BLOCKED ->
                    throw AppInstallException("系统阻止了安装，请检查安装权限后重试")
                PackageInstaller.STATUS_FAILURE_CONFLICT ->
                    throw AppInstallException("安装包与当前版本冲突，请检查应用签名")
                PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                    throw AppInstallException("新版与当前设备不兼容")
                else -> throw AppInstallException("系统未能安装更新，请稍后重试")
            }
        }
    }

    private fun createInstallIntent(context: Context, apkFile: File): Intent {
        val uri: Uri =
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
    }

    fun hasInstallPermission(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun createPermissionIntent(context: Context): Intent =
        Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
            data = Uri.parse("package:${context.packageName}")
        }
}
