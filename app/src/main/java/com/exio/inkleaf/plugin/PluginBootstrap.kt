package com.exio.inkleaf.plugin

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Factory evaluated before main.js. Only its closure sees the native message function. */
internal object PluginBootstrap {
    private val json = Json { explicitNulls = false }

    /** Keeps the generated host object flush with the rest of the bootstrap template. */
    private const val HOST_OBJECT_INDENT = "              "

    fun script(
        requiredMethods: Set<String>,
        hostMethods: List<PluginHostMethod>,
    ): String {
        val encodedRequiredMethods = json.encodeToString(requiredMethods.sorted())
        // Generated from the host's own capability catalogue rather than written out here, so the
        // JS surface and the Kotlin dispatch cannot drift apart.
        val hostObject = renderPluginHostObject(hostMethods, indent = HOST_OBJECT_INDENT)
        return """
            (function(post) {
              const pending = new Map();
              let invocation = null;
              let response = null;
              let nextId = 0;
              let registration = null;
              let registered = false;

              function send(message) {
                post(JSON.stringify(message));
              }

              function errorPayload(error) {
                const code = error && typeof error.code === "string" ? error.code : "PLUGIN_ERROR";
                const message = error && error.message ? String(error.message) : String(error);
                return {
                  code: code,
                  message: message.slice(0, 4096),
                  retryable: Boolean(error && error.retryable),
                  details: { stack: error && error.stack ? String(error.stack).slice(0, 8192) : "" }
                };
              }

              function createAbortController() {
                if (typeof AbortController === "function") return new AbortController();
                let aborted = false;
                const listeners = new Set();
                const signal = Object.freeze({
                  get aborted() { return aborted; },
                  addEventListener: function(type, listener) {
                    if (type === "abort" && typeof listener === "function") listeners.add(listener);
                  },
                  removeEventListener: function(type, listener) {
                    if (type === "abort") listeners.delete(listener);
                  }
                });
                return Object.freeze({
                  signal: signal,
                  abort: function() {
                    if (aborted) return;
                    aborted = true;
                    const event = Object.freeze({ type: "abort", target: signal });
                    const callbacks = Array.from(listeners);
                    listeners.clear();
                    for (const listener of callbacks) {
                      try { listener.call(signal, event); } catch (_) {}
                    }
                  }
                });
              }

              function hostCall(method, params, signal) {
                const requestId = "p-" + (++nextId);
                // A finally block may still need to release a body after its caller aborted.
                const cleanup = method === "http.close";
                if (cleanup) signal = null;
                return new Promise(function(resolve, reject) {
                  let abortListener = null;
                  const pendingCall = {
                    method: method,
                    abort: function() { abortListener(); },
                    resolve: resolve,
                    reject: reject,
                    cleanup: function() {
                      if (signal && abortListener) signal.removeEventListener("abort", abortListener);
                    }
                  };
                  abortListener = function() {
                    if (!pending.has(requestId)) return;
                    pending.delete(requestId);
                    pendingCall.cleanup();
                    send({ kind: "cancel", requestId: requestId });
                    const error = new Error("Host call cancelled");
                    error.code = "CANCELLED";
                    reject(error);
                  };
                  pending.set(requestId, pendingCall);
                  if (!cleanup && ((signal && signal.aborted) ||
                      (invocation && invocation.controller.signal.aborted))) {
                    abortListener();
                    return;
                  }
                  if (signal) {
                    signal.addEventListener("abort", abortListener, { once: true });
                  }
                  try {
                    send({ kind: "host_request", requestId: requestId, method: method, params: params || {} });
                  } catch (error) {
                    pending.delete(requestId);
                    pendingCall.cleanup();
                    reject(error);
                  }
                });
              }

              $hostObject

              const api = {
                host: host,
                register: function(value) {
                  if (registered) throw new Error("PLUGIN_ALREADY_REGISTERED");
                  if (!value || typeof value !== "object") throw new Error("PLUGIN_REGISTER_REQUIRES_OBJECT");
                  registered = true;
                  registration = Object.freeze(Object.assign({}, value));
                }
              };
              Object.defineProperty(globalThis, "inkleaf", {
                value: Object.freeze(api),
                writable: false,
                configurable: false,
                enumerable: false
              });

              function receive(encoded) {
                // Kotlin polls only after KiteJS has drained the outer call's microtasks.
                if (encoded === undefined) {
                  if (response === null || pending.size !== 0) return null;
                  const completed = response;
                  response = null;
                  invocation = null;
                  return completed;
                }
                const message = JSON.parse(encoded);
                if (message.kind === "host_response") {
                  const pendingCall = pending.get(message.requestId);
                  if (!pendingCall) return;
                  pending.delete(message.requestId);
                  pendingCall.cleanup();
                  if (message.error) pendingCall.reject(Object.assign(new Error(message.error.message), message.error));
                  else pendingCall.resolve(message.result);
                  return;
                }
                if (message.kind === "cancel") {
                  if (invocation && invocation.id === message.requestId) {
                    invocation.controller.abort();
                    for (const call of Array.from(pending.values())) {
                      if (call.method !== "http.close") call.abort();
                    }
                  }
                  return;
                }
                if (message.kind !== "request") return;
                const controller = createAbortController();
                invocation = { id: message.requestId, controller: controller };
                Promise.resolve().then(function() {
                  if (!registration || typeof registration[message.method] !== "function") {
                    const error = new Error("Plugin method is not registered: " + message.method);
                    error.code = "PLUGIN_PROTOCOL";
                    throw error;
                  }
                  return registration[message.method](message.params || {}, { signal: controller.signal });
                }).then(function(result) {
                  response = JSON.stringify({ kind: "response", requestId: message.requestId, result: result === undefined ? null : result });
                }).catch(function(error) {
                  response = JSON.stringify({ kind: "response", requestId: message.requestId, error: errorPayload(error) });
                });
              }

              return function finishRegistration() {
                if (!registered) throw new Error("PLUGIN_NOT_REGISTERED");
                for (const method of $encodedRequiredMethods) {
                  if (typeof registration[method] !== "function") {
                    throw new Error("PLUGIN_MISSING_METHOD:" + method);
                  }
                }
                response = JSON.stringify({ kind: "ready" });
                return receive;
              };
            })
        """
            .trimIndent()
    }
}
