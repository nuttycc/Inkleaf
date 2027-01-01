package com.exio.inkleaf

import android.app.Application
import android.os.Process
import androidx.room.useReaderConnection
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.exio.inkleaf.data.AlbumExporter
import com.exio.inkleaf.data.AlbumRepository
import com.exio.inkleaf.data.OnlinePageCache
import com.exio.inkleaf.data.ReaderCache
import com.exio.inkleaf.data.db.AppDatabase
import com.exio.inkleaf.diagnostics.LocalDiagnostics
import com.exio.inkleaf.plugin.OnlineContentRepository
import com.exio.inkleaf.plugin.PluginBrowseRepository
import com.exio.inkleaf.plugin.PluginCatalog
import com.exio.inkleaf.plugin.PluginDescribeCache
import com.exio.inkleaf.plugin.PluginManager
import com.exio.inkleaf.plugin.PluginNetworkPolicy
import com.exio.inkleaf.plugin.PluginPackageStore
import com.exio.inkleaf.plugin.PluginRepoRepository
import com.exio.inkleaf.plugin.PluginRuntimeManager
import com.exio.inkleaf.plugin.PluginSessionStateRepository
import com.exio.inkleaf.plugin.PluginSettingsRepository
import com.exio.inkleaf.plugin.SourceActionRunner
import com.exio.inkleaf.plugin.SourceSessionHint
import com.exio.inkleaf.plugin.WebsiteFavorites
import com.exio.inkleaf.plugin.asSessionStore
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import timber.log.Timber
import kotlin.system.exitProcess

class InkleafApplication : Application(), ImageLoaderFactory {
    private val coroutineErrorHandler =
        CoroutineExceptionHandler { context, error ->
            if (error is CancellationException) return@CoroutineExceptionHandler
            Timber.e(error, "Uncaught application coroutine: %s", context)
        }
    internal val applicationScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.IO + coroutineErrorHandler)
    }
    private val pluginPackageStore: PluginPackageStore by lazy {
        PluginPackageStore(File(filesDir, "plugins"))
    }
    val pluginSettingsRepository: PluginSettingsRepository by lazy {
        PluginSettingsRepository(this)
    }
    val pluginSessionStateRepository: PluginSessionStateRepository by lazy {
        PluginSessionStateRepository(this)
    }
    internal val sourceSessionHint: SourceSessionHint by lazy {
        SourceSessionHint(pluginSessionStateRepository.asSessionStore(), pluginCatalog::checkSession)
    }
    internal val sourceActionRunner: SourceActionRunner by lazy {
        SourceActionRunner(
            invoke = pluginCatalog::invokeAction,
            fetchOptions = pluginCatalog::actionOptions,
            sessionHint = sourceSessionHint,
            invalidateDerivedData = pluginManager::invalidateDerivedData,
        )
    }
    val pluginDescribeCache: PluginDescribeCache by lazy {
        PluginDescribeCache(File(cacheDir, "plugin-describe"))
    }
    val pluginRuntimeManager: PluginRuntimeManager by lazy {
        PluginRuntimeManager(
            this,
            pluginPackageStore,
            settingsRepository = pluginSettingsRepository,
            describeCache = pluginDescribeCache,
        )
    }
    val pluginCatalog: PluginCatalog by lazy {
        PluginCatalog(
            pluginRuntimeManager,
            pluginDescribeCache,
            sessionRevision = { sourceSessionHint.revision(it) },
            onAuthRequired = { id, revision -> sourceSessionHint.authRequired(id, revision) },
        )
    }
    val pluginBrowseRepository: PluginBrowseRepository by lazy {
        PluginBrowseRepository(File(cacheDir, "plugin-browse"), pluginCatalog::browse)
    }
    val pluginManager: PluginManager by lazy {
        PluginManager(
            this,
            pluginPackageStore,
            pluginRuntimeManager,
            onlineContentRepository,
            pluginBrowseRepository,
            pluginSettingsRepository,
        )
    }
    val pluginRepoRepository: PluginRepoRepository by lazy {
        val client =
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
        PluginRepoRepository(
            PluginNetworkPolicy.createCallFactory(this, client, followSslRedirects = true),
            cacheFile = File(cacheDir, "plugin-repo/index-cache.json"),
            addressFile = File(noBackupFilesDir, "plugin-repo/address"),
        )
    }
    val onlineContentRepository: OnlineContentRepository by lazy {
        OnlineContentRepository(File(filesDir, "online-content/state.json"))
    }
    internal val websiteFavorites by lazy {
        WebsiteFavorites(this, pluginSessionStateRepository, pluginCatalog, sourceActionRunner, onlineContentRepository)
    }
    internal val onlinePageCache: OnlinePageCache by lazy {
        ReaderCache.onlinePageCache(this)
    }
    internal val onlineImageCallFactory: Call.Factory by lazy {
        val client =
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
        PluginNetworkPolicy.createCallFactory(
            this,
            client,
            followSslRedirects = true,
        )
    }

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this).callFactory { onlineImageCallFactory }.build()

    override fun onCreate() {
        super.onCreate()
        if (Process.isIsolated()) return
        LocalDiagnostics.install(this, applicationScope)
        installUncaughtExceptionHandler()

        // Process-owned startup work must survive the short-lived Activity used to synchronize
        // a stored night mode on cold start.
        applicationScope.launch {
            cleanupRetiredEnhancementStorage()
            ReaderCache.cleanupOnColdStart(this@InkleafApplication)
            AlbumRepository(this@InkleafApplication).cleanupOnColdStart()
            AlbumExporter.cleanupOnColdStart(this@InkleafApplication)
        }
        applicationScope.launch {
            try {
                // Opening the connection warms Room; the shelf flow owns the first list query.
                AppDatabase.getInstance(this@InkleafApplication).useReaderConnection {}
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.w(error, "Could not pre-open the shelf database")
            }
        }
    }

    private fun installUncaughtExceptionHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                LocalDiagnostics.recordCrash(error)
                Timber.e(error, "Uncaught exception on thread %s", thread.name)
            } finally {
                if (previous != null) {
                    previous.uncaughtException(thread, error)
                } else {
                    Process.killProcess(Process.myPid())
                    exitProcess(10)
                }
            }
        }
    }

    /** Remove generated storage owned exclusively by the retired enhancement feature. */
    private fun cleanupRetiredEnhancementStorage() {
        listOf(
                File(filesDir, "image_enhancement_models"),
                File(filesDir, "ai_enhanced_images"),
                File(cacheDir, "ai_enhanced_images"),
            )
            .forEach { directory ->
                if (!directory.exists()) return@forEach
                runCatching { directory.deleteRecursively() }
                    .onSuccess { deleted ->
                        if (!deleted) {
                            Timber.w("Unable to remove retired storage: %s", directory.name)
                        }
                    }
                    .onFailure { error ->
                        Timber.w(error, "Retired storage cleanup failed: %s", directory.name)
                    }
            }
    }

}
