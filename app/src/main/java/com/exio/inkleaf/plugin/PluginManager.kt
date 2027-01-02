package com.exio.inkleaf.plugin

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** Application-facing facade for package sources and runtime lifecycle. */
class PluginManager(
    private val context: Context,
    private val store: PluginPackageStore,
    private val runtimeManager: PluginRuntimeManager,
    private val onlineContentRepository: OnlineContentRepository? = null,
    private val browseRepository: PluginBrowseRepository? = null,
    private val settingsRepository: PluginSettingsRepository? = null,
    private val downloader: PluginPackageDownloader =
        PluginPackageDownloader(
            OkHttpClient(),
            File(context.cacheDir, "plugin-downloads"),
            networkContext = context,
        ),
) {
    private val installUrlLocks = Array(INSTALL_URL_LOCK_COUNT) { Mutex() }

    suspend fun installFile(
        packageFile: File,
        activate: Boolean = false,
        expected: PluginRepoEntry? = null,
    ): PluginInstallResult =
        runtimeManager.install(packageFile, activate, expected).also { result ->
            if (activate && result.status != PluginInstallStatus.REJECTED && result.activatable) {
                result.pluginId?.let { pluginId ->
                    markAvailable(pluginId)
                    // A new active version can parse detail payloads differently, so snapshots this
                    // source already produced must refresh on the next detail visit.
                    invalidateMetadata(pluginId)
                }
            }
        }

    suspend fun installUri(uri: Uri, activate: Boolean = false): PluginInstallResult {
        val staged = copyUriToCache(uri)
        return try {
            installFile(staged, activate)
        } finally {
            deleteStagedPackage(staged)
        }
    }

    suspend fun installUrl(
        source: PluginDownloadSource,
        activate: Boolean = false,
        onProgress: (PluginDownloadProgress) -> Unit = {},
    ): PluginInstallResult {
        val lockIndex = (source.url.trim().hashCode() and Int.MAX_VALUE) % installUrlLocks.size
        return installUrlLocks[lockIndex].withLock {
            val downloaded = downloader.download(source, onProgress)
            try {
                installFile(downloaded, activate, source.entry)
            } finally {
                deleteStagedPackage(downloaded)
            }
        }
    }

    suspend fun recover(pluginId: String): InstalledPlugin? =
        runtimeManager.recover(pluginId).also { result ->
            if (result != null) markAvailable(pluginId)
        }

    /** A draft revision is applied only after both the settings write and invalidation succeed. */
    internal suspend fun saveSettings(
        pluginId: String,
        values: Map<String, String>,
        descriptorIds: Set<String>,
    ) {
        runtimeManager.commitSettings(pluginId) {
            checkNotNull(settingsRepository).setValues(pluginId, values, descriptorIds)
        }
        // A browse refresh can hold its cache lock while waiting for the plugin permit.
        // Release the permit first, then finish invalidation even if the screen goes away.
        withContext(NonCancellable) { invalidateContent(pluginId) }
        currentCoroutineContext().ensureActive()
    }

    /** Drops the runtime and cached content after an action or settings reset. */
    suspend fun invalidateDerivedData(pluginId: String) {
        runtimeManager.reload(pluginId)
        invalidateContent(pluginId)
    }

    private suspend fun invalidateContent(pluginId: String) {
        browseRepository?.clear(pluginId)
        invalidateMetadata(pluginId)
    }

    suspend fun uninstall(pluginId: String): Boolean {
        val removed = runtimeManager.uninstall(pluginId)
        if (removed) {
            // The uninstall contract includes user-selected source settings.
            settingsRepository?.clear(pluginId)
            browseRepository?.clear(pluginId)
            withContext(Dispatchers.IO) {
                onlineContentRepository?.setPluginAvailability(
                    pluginId,
                    OnlineAvailability.PLUGIN_UNINSTALLED,
                )
            }
        }
        return removed
    }

    fun installed(): List<InstalledPlugin> = store.list()

    private suspend fun markAvailable(pluginId: String) {
        withContext(Dispatchers.IO) {
            onlineContentRepository?.setPluginAvailability(pluginId, OnlineAvailability.AVAILABLE)
        }
    }

    private suspend fun invalidateMetadata(pluginId: String) {
        withContext(Dispatchers.IO) {
            onlineContentRepository?.invalidateMetadata(pluginId)
        }
    }

    private suspend fun deleteStagedPackage(file: File) {
        withContext(NonCancellable + Dispatchers.IO) { file.delete() }
    }

    private suspend fun copyUriToCache(uri: Uri): File =
        withContext(Dispatchers.IO) {
            val cache = File(context.cacheDir, "plugin-imports")
            if (!cache.mkdirs() && !cache.isDirectory)
                throw IOException("Unable to create plugin import cache")
            val target = File(cache, "${System.nanoTime()}.zip")
            try {
                val resolver = context.contentResolver
                val sourceLength = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
                if (sourceLength != null && sourceLength > PluginStorageLimits.MAX_PACKAGE_BYTES) {
                    throw IOException("Plugin package exceeds the size limit")
                }
                resolver.openInputStream(uri)?.use { input ->
                    target.outputStream().buffered().use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > PluginStorageLimits.MAX_PACKAGE_BYTES) {
                                throw IOException("Plugin package exceeds the size limit")
                            }
                            output.write(buffer, 0, count)
                        }
                    }
                } ?: throw IOException("Unable to open plugin package URI")
                target
            } catch (error: Throwable) {
                target.delete()
                throw error
            }
        }

    private companion object {
        const val INSTALL_URL_LOCK_COUNT = 32
    }
}
