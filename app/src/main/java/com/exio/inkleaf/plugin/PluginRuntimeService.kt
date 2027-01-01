package com.exio.inkleaf.plugin

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import io.github.yuroyami.kitejs.api.JsEngineError
import io.github.yuroyami.kitejs.api.JsException
import io.github.yuroyami.kitejs.api.JsFunction
import io.github.yuroyami.kitejs.api.KiteJs
import io.github.yuroyami.kitejs.api.function
import io.github.yuroyami.kitejs.quickjs.QuickJs
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** A single-use binding. No app permissions, plugin storage, or Host implementation live here. */
class PluginRuntimeService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val stopping = AtomicBoolean()
    private val exited = AtomicBoolean()
    @Volatile private var pipes: PluginPipes? = null
    @Volatile private var deadline = Long.MAX_VALUE

    // Backstop for native work that doesn't reach QuickJS's interrupt callback. Never signal a PID
    // obtained from a peer, and never kill a non-isolated process.
    private fun killIfRunning() {
        if (Process.isIsolated() && !exited.get()) Process.killProcess(Process.myPid())
    }

    private val watchdog = Runnable { if (expired()) killIfRunning() }

    private val binder = object : IPluginRuntime.Stub() {
        override fun connect(input: ParcelFileDescriptor, output: ParcelFileDescriptor) {
            val connection = PluginPipes(input, output)
            synchronized(this@PluginRuntimeService) {
                if (stopping.get() || pipes != null) {
                    connection.close()
                    return
                }
                pipes = connection
            }
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    connection.writeLoop()
                } catch (_: Exception) {
                    // The host closed its end or died.
                } finally {
                    stopRuntime()
                }
            }
            thread(name = "Inkleaf-KiteJS") { runEngine(connection) }
        }

        override fun stop() = stopRuntime()
    }

    override fun onBind(intent: Intent): IBinder {
        check(Process.isIsolated())
        return binder
    }

    override fun onDestroy() {
        stopRuntime()
        super.onDestroy()
    }

    @Synchronized
    private fun stopRuntime() {
        if (!stopping.compareAndSet(false, true)) return
        handler.postDelayed({ killIfRunning() }, PluginRuntimePolicy.CANCEL_GRACE_MS)
        pipes?.close()
    }

    private fun expired() = SystemClock.elapsedRealtime() >= deadline

    private fun startTurn(until: Long) {
        check(deadline == Long.MAX_VALUE && until > 0)
        val now = SystemClock.elapsedRealtime()
        deadline = minOf(until, now + PluginRuntimePolicy.HARD_DEADLINE_MS)
        check(!expired()) { "Plugin invocation expired before dispatch" }
        handler.postDelayed(watchdog, deadline - now + PluginRuntimePolicy.CANCEL_GRACE_MS)
    }

    private fun runEngine(connection: PluginPipes) {
        try {
            val bootstrap = connection.read()
            startTurn(bootstrap.tag)
            val script = connection.read(PluginRuntimePolicy.MAX_MAIN_SCRIPT_BYTES)
            if (!QuickJs.isLoaded) throw PluginRuntimeUnavailableException("QuickJS could not be loaded")
            KiteJs(QuickJs) {
                memoryLimit = PluginRuntimePolicy.JS_HEAP_BYTES
                interruptWhen = { stopping.get() || expired() }
            }.use { engine ->
                // Bind on a private object so only the bootstrap closure gets the native function.
                val post = engine.newObject().function("post", 1) { args ->
                    connection.send(args.single().asString())
                    null
                }
                val install = engine.evaluate(bootstrap.text(), "bootstrap.js").asFunction()
                val finishRegistration = install(post).asFunction()
                engine.evaluate(script.text(), PluginContract.ENTRY_PATH)
                val receive = finishRegistration().asFunction()
                dispatch(connection, receive)
            }
        } catch (error: Throwable) {
            if (!stopping.get()) {
                val code = when {
                    expired() -> PluginErrorCode.TIMEOUT
                    error is PluginRuntimeUnavailableException || error is LinkageError -> PluginErrorCode.HOST_UNAVAILABLE
                    error is JsEngineError -> PluginErrorCode.RUNTIME_TERMINATED
                    error is JsException -> PluginErrorCode.PLUGIN_ERROR
                    error is PluginRpcException -> error.error.code
                    else -> PluginErrorCode.RUNTIME_TERMINATED
                }
                val message = error.message?.take(4096) ?: "Plugin runtime terminated"
                try {
                    connection.fail(PluginRpcError(code, message))
                } catch (_: Exception) {
                    // A full or closed pipe cannot carry the terminal error. The host will see EOF.
                }
            }
        } finally {
            exited.set(true)
            handler.removeCallbacks(watchdog)
            connection.finishWriting()
        }
    }

    private fun dispatch(connection: PluginPipes, receive: JsFunction) {
        while (!stopping.get()) {
            // Every JsFunction call drains its own microtasks. Never block on a JS Promise: a
            // suspended plugin needs the next Host response to run on this very same thread.
            val completed = receive()
            if (!completed.isNull) {
                check(!expired())
                connection.complete(completed.asString())
                deadline = Long.MAX_VALUE
                handler.removeCallbacks(watchdog)
            }
            var frame = connection.read()
            // A late cancel or a response for an already aborted Host request is harmless.
            while (frame.tag == 0L && deadline == Long.MAX_VALUE) frame = connection.read()
            if (frame.tag != 0L) startTurn(frame.tag)
            check(!expired() && !stopping.get())
            receive(frame.text())
        }
    }
}
