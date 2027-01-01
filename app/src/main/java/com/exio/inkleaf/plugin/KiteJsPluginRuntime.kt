package com.exio.inkleaf.plugin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.exio.inkleaf.diagnostics.runBestEffort
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement

/** Main-process half of a single binding. Never reconnect or replay RPCs on a replacement Binder. */
internal class KiteJsPluginRuntime(
    private val context: Context,
    private val plugin: InstalledPlugin,
    private val host: PluginHostSession,
    private val onTerminated: (PluginRuntime) -> Unit,
) : PluginRuntime {
    override val pluginId = plugin.state.pluginId
    override val version = requireNotNull(plugin.state.activeVersion)
    @Volatile override var failure: PluginRpcException? = null
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connected = CompletableDeferred<IPluginRuntime>()
    private var bound = false
    private var closed = false
    private var service: IPluginRuntime? = null
    private var pipes: PluginPipes? = null
    @Volatile private var client: PluginRpcClient? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            connected.complete(IPluginRuntime.Stub.asInterface(binder))
        }

        override fun onServiceDisconnected(name: ComponentName) = fail(terminated())
        override fun onBindingDied(name: ComponentName) = fail(terminated())
        override fun onNullBinding(name: ComponentName) = fail(terminated())
    }

    override suspend fun start() {
        val manifest = plugin.manifest
        if (manifest == null || manifest.id != pluginId || manifest.version != version) {
            throw PluginRpcException(PluginRpcError(PluginErrorCode.PLUGIN_PROTOCOL, "Invalid active plugin manifest"))
        }
        val requiredMethods = buildSet {
            add("describe")
            addAll(manifest.capabilities.filter { it in PluginCapabilities.declaredMethods })
        }
        val bootstrap = PluginBootstrap.script(requiredMethods, host.hostMethods)
        val entry = requireNotNull(plugin.activeDirectory).resolve(PluginContract.ENTRY_PATH)
        if (entry.length() > PluginRuntimePolicy.MAX_MAIN_SCRIPT_BYTES) {
            throw PluginRpcException(PluginRpcError(PluginErrorCode.QUOTA_EXCEEDED, "Plugin script is too large"))
        }
        val script = entry.readBytes()
        val timeout = PluginRuntimePolicy.LIGHT_DEADLINE_MS
        withTimeoutOrNull(timeout) {
            bind()
            val remote = connected.await()
            val channel = attach(remote)
            val rpc = checkNotNull(client)
            launchPipeTask { channel.writeLoop() }
            launchPipeTask {
                while (true) {
                    val frame = channel.read()
                    when (frame.tag) {
                        0L -> rpc.onMessage(frame.text(), completed = false)
                        PluginPipes.COMPLETE -> rpc.onMessage(frame.text(), completed = true)
                        PluginPipes.FAILED -> {
                            val result = PluginRpcCodec().decode(frame.text()) as PluginRpcMessage.Response
                            throw PluginRpcException(requireNotNull(result.error))
                        }
                        else -> throw PluginRpcProtocolException("Unexpected plugin frame")
                    }
                }
            }
            channel.sendRequest(bootstrap, timeout)
            channel.sendScript(script)
            try {
                rpc.awaitReady()
            } catch (error: PluginRpcException) {
                if (error.error.code == PluginErrorCode.HOST_UNAVAILABLE) {
                    throw PluginRuntimeUnavailableException(error.error.message)
                }
                throw error
            }
        } ?: throw PluginRpcException(PluginRpcError(PluginErrorCode.TIMEOUT, "Plugin startup timed out", true))
    }

    @Synchronized
    private fun bind() {
        if (closed) throw terminated()
        // Android instance names must not contain hyphens. Allocate a fresh name even on reload.
        val instance = "plugin_" + UUID.randomUUID().toString().replace("-", "")
        bound = true
        if (!context.bindIsolatedService(
                Intent(context, PluginRuntimeService::class.java),
                Context.BIND_AUTO_CREATE,
                instance,
                context.mainExecutor,
                connection,
            )) {
            throw PluginRuntimeUnavailableException("Unable to bind the plugin runtime service")
        }
    }

    @Synchronized
    private fun attach(remote: IPluginRuntime): PluginPipes {
        if (closed) throw terminated()
        failure?.let { throw it }
        service = remote
        val channel = PluginPipes.connect(remote)
        pipes = channel
        client = PluginRpcClient(channel, host, onFailure = ::fail)
        return channel
    }

    private fun launchPipeTask(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                fail(error as? PluginRpcException ?: terminated(error))
            }
        }
    }

    override suspend fun invoke(method: String, params: JsonElement, timeoutMs: Long): JsonElement {
        failure?.let { throw it }
        val rpc = client ?: throw terminated()
        return host.withBodyCleanup { rpc.call(method, params, timeoutMs) }
    }

    private fun fail(error: PluginRpcException) {
        synchronized(this) {
            if (closed || failure != null) return
            failure = error
        }
        connected.completeExceptionally(error)
        client?.failAll(error)
        onTerminated(this)
    }

    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
        }
        connected.completeExceptionally(terminated())
        client?.close()
        scope.cancel()
        runBestEffort("Stopping plugin service") { service?.stop() }
        pipes?.close()
        if (bound) runBestEffort("Unbinding plugin service") { context.unbindService(connection) }
        host.close()
    }

    private fun terminated(cause: Throwable? = null) = PluginRpcException(
        PluginRpcError(PluginErrorCode.RUNTIME_TERMINATED, "Plugin runtime disconnected", true),
        cause,
    )
}
