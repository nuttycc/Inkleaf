package com.exio.inkleaf.plugin

import android.content.Context
import com.exio.inkleaf.diagnostics.LocalDiagnostics
import com.exio.inkleaf.diagnostics.runBestEffort
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

interface PluginRuntime : AutoCloseable {
    val pluginId: String
    val version: String
    val failure: PluginRpcException?

    suspend fun start()

    suspend fun invoke(
        method: String,
        params: JsonElement = JsonObject(emptyMap()),
        timeoutMs: Long = PluginRuntimePolicy.NORMAL_DEADLINE_MS,
    ): JsonElement
}

class PluginRuntimeUnavailableException(message: String) : Exception(message)

/** Reservations and eviction share one lock. Binding, bootstrapping and RPCs never hold it. */
class PluginRuntimeManager(
    private val context: Context,
    private val store: PluginPackageStore = PluginPackageStore(File(context.filesDir, "plugins")),
    private val settingsRepository: PluginSettingsRepository? = null,
    private val describeCache: PluginDescribeCache? = null,
) : AutoCloseable {
    private class Slot(val runtime: PluginRuntime, var busy: Boolean = true)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val slots = LinkedHashMap<String, Slot>(4, 0.75f, true)
    private val releases = MutableStateFlow(0L)
    private val pluginSemaphores = ConcurrentHashMap<String, Semaphore>()
    private val globalHttpSemaphore = Semaphore(PluginRuntimePolicy.MAX_GLOBAL_HTTP_CONCURRENCY)
    private var closed = false

    private fun permit(pluginId: String) = pluginSemaphores.computeIfAbsent(pluginId) {
        Semaphore(PluginRuntimePolicy.MAX_PLUGIN_CONCURRENCY)
    }

    suspend fun invoke(
        pluginId: String,
        method: String,
        params: JsonElement = JsonObject(emptyMap()),
        timeoutMs: Long = PluginRuntimePolicy.NORMAL_DEADLINE_MS,
    ): JsonElement = withContext(Dispatchers.IO) {
        val plugin = activePlugin(pluginId)
        LocalDiagnostics.trail.add("Plugin $pluginId@${plugin.state.activeVersion} $method")
        permit(pluginId).withPermit {
            withRuntime(plugin, timeoutMs) { it.invoke(method, params, timeoutMs) }
        }
    }

    suspend fun describe(pluginId: String): JsonElement =
        invoke(pluginId, "describe", timeoutMs = PluginRuntimePolicy.LIGHT_DEADLINE_MS)

    suspend fun checkSession(pluginId: String): JsonElement =
        invoke(pluginId, "checkSession", timeoutMs = PluginRuntimePolicy.NORMAL_DEADLINE_MS)

    suspend fun install(
        packageFile: File,
        activate: Boolean = false,
        expected: PluginRepoEntry? = null,
    ): PluginInstallResult =
        withContext(Dispatchers.IO) {
            val result = store.install(packageFile, activate = false, expected = expected)
            if (activate && result.status != PluginInstallStatus.REJECTED && result.activatable) {
                val id = requireNotNull(result.pluginId)
                val version = requireNotNull(result.version)
                permit(id).withPermit {
                    if (store.get(id)?.state?.isActiveAndReady(version) != true) activate(id, version)
                }
            }
            result
        }

    private suspend fun activate(pluginId: String, version: String) {
        val previousVersion = store.get(pluginId)?.state?.activeVersion
        val activated = store.activate(pluginId, version)
        try {
            lock.withLock { removeLocked(pluginId) }
            describeCache?.clear(pluginId)
            withRuntime(activated, PluginRuntimePolicy.NORMAL_DEADLINE_MS) { Unit }
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                lock.withLock {
                    removeLocked(pluginId)
                    if (store.get(pluginId)?.state?.activeVersion == version) {
                        if (previousVersion != null) store.activate(pluginId, previousVersion)
                        else store.deactivate(pluginId, expectedVersion = version)
                    }
                }
            }
            throw error
        }
    }

    suspend fun recover(pluginId: String): InstalledPlugin? = withContext(Dispatchers.IO) {
        lock.withLock {
            removeLocked(pluginId)
            store.clearHealth(pluginId)
        }
    }

    suspend fun uninstall(pluginId: String): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            removeLocked(pluginId)
            describeCache?.clear(pluginId)
            store.uninstall(pluginId)
        }
    }

    /** Let the current call finish with its old settings; the next one must start a new isolate. */
    internal suspend fun commitSettings(pluginId: String, persist: suspend () -> Unit) {
        permit(pluginId).withPermit {
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                persist()
                reload(pluginId)
            }
        }
    }

    suspend fun reload(pluginId: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            removeLocked(pluginId)
            settingsRepository?.forgetDescriptors(pluginId)
            describeCache?.clear(pluginId)
        }
        Unit
    }

    fun installedPlugins(): List<InstalledPlugin> = store.list()

    override fun close() {
        runBlocking(Dispatchers.IO) {
            lock.withLock {
                closed = true
                slots.values.forEach { it.runtime.close() }
                slots.clear()
                releases.value++
            }
        }
        scope.cancel()
    }

    private fun activePlugin(pluginId: String): InstalledPlugin {
        val plugin = store.get(pluginId) ?: throw PluginRpcException(
            PluginRpcError(PluginErrorCode.NOT_FOUND, "Plugin is not installed")
        )
        if (plugin.state.health == PluginHealth.RUNTIME_UNHEALTHY) {
            throw PluginRpcException(
                PluginRpcError(PluginErrorCode.RUNTIME_UNHEALTHY, "Plugin requires explicit recovery")
            )
        }
        if (plugin.state.activeVersion == null || plugin.activeDirectory == null) {
            throw PluginRpcException(PluginRpcError(PluginErrorCode.NOT_FOUND, "Plugin has no active version"))
        }
        return plugin
    }

    /** Caller holds the per-plugin permit through startup, prewarm, cancellation and removal. */
    private suspend fun <T> withRuntime(
        plugin: InstalledPlugin,
        timeoutMs: Long,
        block: suspend (PluginRuntime) -> T,
    ): T {
        val id = plugin.state.pluginId
        val (slot, created) = acquire(plugin, timeoutMs)
        val runtime = slot.runtime
        var started = !created
        try {
            if (created) {
                runtime.start()
                prewarmSettingDescriptors(runtime)
                runtime.failure?.let { throw it }
                started = true
            }
            return block(runtime)
        } finally {
            withContext(NonCancellable) {
                lock.withLock {
                    if (slots[id] === slot) {
                        if (runtime.failure != null) retireLocked(runtime)
                        else if (!started) removeLocked(id)
                        else {
                            slot.busy = false
                            releases.value++
                        }
                    }
                }
            }
        }
    }

    private suspend fun acquire(plugin: InstalledPlugin, timeoutMs: Long): Pair<Slot, Boolean> {
        val id = plugin.state.pluginId
        val limit = timeoutMs.coerceIn(1L, PluginRuntimePolicy.HARD_DEADLINE_MS)
        val deadline = System.nanoTime() + limit * 1_000_000L
        while (true) {
            val observed = lock.withLock {
                check(!closed) { "Plugin runtime manager is closed" }
                slots[id]?.runtime?.takeIf { it.failure != null }?.let(::retireLocked)
                val current = activePlugin(id)
                if (current.state.activeVersion != plugin.state.activeVersion) {
                    throw PluginRpcException(
                        PluginRpcError(PluginErrorCode.RUNTIME_TERMINATED, "Plugin version changed while waiting", true)
                    )
                }
                slots[id]?.let { slot ->
                    if (slot.runtime.version == current.state.activeVersion) {
                        check(!slot.busy)
                        slot.busy = true
                        return slot to false
                    }
                    removeLocked(id)
                }
                if (slots.size >= PluginRuntimePolicy.MAX_ACTIVE_ISOLATES) {
                    val idle = slots.entries.firstOrNull { !it.value.busy } ?: return@withLock releases.value
                    removeLocked(idle.key)
                }
                val slot = Slot(createRuntime(current))
                slots[id] = slot
                return slot to true
            }
            val remainingMs = (deadline - System.nanoTime()) / 1_000_000L
            if (withTimeoutOrNull(remainingMs) { releases.first { it != observed } } == null) {
                throw PluginRpcException(
                    PluginRpcError(PluginErrorCode.QUOTA_EXCEEDED, "All plugin runtime slots are busy", true)
                )
            }
        }
    }

    private fun createRuntime(plugin: InstalledPlugin): PluginRuntime {
        val host = PluginHostSession(
            plugin.state.pluginId,
            plugin.directory,
            globalHttpSemaphore = globalHttpSemaphore,
            networkContext = context,
            settingsReader = { id, setting -> settingsRepository?.resolve(id, setting) },
        )
        return KiteJsPluginRuntime(context, plugin, host) { failed ->
            scope.launch { lock.withLock { retireLocked(failed) } }
        }
    }

    /** Best effort for ordinary describe errors. A dead runtime must never serve a follow-up RPC. */
    private suspend fun prewarmSettingDescriptors(runtime: PluginRuntime) {
        if (settingsRepository == null && describeCache == null) return
        try {
            val result = runtime.invoke("describe", timeoutMs = PluginRuntimePolicy.LIGHT_DEADLINE_MS)
            val parsed = PluginContentCodec.describe(result)
            lock.withLock {
                if (slots[runtime.pluginId]?.runtime !== runtime) return
                settingsRepository?.cacheDescriptors(runtime.pluginId, parsed.settings)
                describeCache?.put(runtime.pluginId, runtime.version, parsed)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            settingsRepository?.forgetDescriptors(runtime.pluginId)
        }
    }

    private fun retireLocked(runtime: PluginRuntime) {
        val id = runtime.pluginId
        if (slots[id]?.runtime !== runtime) return
        removeLocked(id)
        val code = runtime.failure?.error?.code
        if (code != PluginErrorCode.CANCELLED && code != PluginErrorCode.HOST_UNAVAILABLE) {
            runBestEffort("Recording fatal plugin failure") {
                store.recordFatalFailure(id, expectedVersion = runtime.version)
            }
        }
    }

    private fun removeLocked(pluginId: String) {
        val slot = slots.remove(pluginId) ?: return
        slot.runtime.close()
        releases.value++
    }
}
