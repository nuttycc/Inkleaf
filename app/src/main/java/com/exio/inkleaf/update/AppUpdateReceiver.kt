package com.exio.inkleaf.update

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.PowerManager
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.MainActivity
import java.io.File
import kotlinx.coroutines.launch
import timber.log.Timber

/** Session callbacks can reach the old process; MY_PACKAGE_REPLACED starts the new one. */
class AppUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as InkleafApplication
        when (intent.action) {
            RESULT -> {
                val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
                if (id < 0 || AppUpdateInstaller.deliver(id, intent)) return
                val status =
                    intent.getIntExtra(
                        PackageInstaller.EXTRA_STATUS,
                        PackageInstaller.STATUS_FAILURE,
                    )
                if (status == PackageInstaller.STATUS_SUCCESS) return
                // Never show a confirmation without the originating settings screen.
                runAsync(app) {
                    discard(app, id)
                    if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                        runCatching { app.packageManager.packageInstaller.abandonSession(id) }
                    }
                }
            }
            Intent.ACTION_MY_PACKAGE_REPLACED ->
                runAsync(app) {
                    if (!consumeMatchingUpdate(app)) return@runAsync
                    if (
                        app.getSystemService(PowerManager::class.java)?.isInteractive != true ||
                            app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked !=
                                false
                    )
                        return@runAsync

                    // Android may decline this foreground launch. Leave normal launcher startup
                    // intact.
                    val launch =
                        Intent.makeMainActivity(ComponentName(app, MainActivity::class.java))
                            .addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                            )
                    runCatching { app.startActivity(launch) }
                        .onFailure { Timber.w(it, "Could not reopen Inkleaf after the update") }
                }
        }
    }

    private fun runAsync(app: InkleafApplication, block: () -> Unit) {
        val pending = goAsync()
        app.applicationScope.launch {
            try {
                block()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        internal const val RESULT = "com.exio.inkleaf.UPDATE_RESULT"
        private const val REOPEN_WINDOW_MS = 120_000L

        private fun marker(context: Context) = File(context.noBackupFilesDir, "pending-app-update")

        @Synchronized
        internal fun record(context: Context, id: Int, versionCode: Long) {
            marker(context).writeText("$id:$versionCode")
        }

        @Synchronized
        internal fun discard(context: Context, id: Int) {
            val file = marker(context)
            runCatching { if (file.isFile && file.readText().startsWith("$id:")) file.delete() }
                .onFailure { Timber.w(it, "Could not clear the pending app update") }
        }

        /** An external update, stale callback or restored backup must never launch the app. */
        @Synchronized
        private fun consumeMatchingUpdate(context: Context): Boolean {
            val file = marker(context)
            if (!file.isFile) return false
            val age = System.currentTimeMillis() - file.lastModified()
            val expected = file.readText().substringAfter(':', "").toLongOrNull()
            if (
                !file.delete() ||
                    age !in 0L..REOPEN_WINDOW_MS ||
                    expected != installedVersionCode(context)
            ) {
                return false
            }
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                context.packageManager
                    .getInstallSourceInfo(context.packageName)
                    .initiatingPackageName == context.packageName
        }
    }
}
