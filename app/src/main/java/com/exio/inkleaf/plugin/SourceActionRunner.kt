package com.exio.inkleaf.plugin

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Runs plugin-declared source actions for every surface that offers them. After an action the
 * runner records its effect on the [SourceSessionHint] and drops the source's derived data, so no
 * caller can skip either step.
 */
internal class SourceActionRunner(
    private val invoke: suspend (pluginId: String, PluginActionRequest) -> JsonElement,
    private val fetchOptions:
        suspend (pluginId: String, PluginActionRequest) -> PluginActionOptions,
    private val sessionHint: SourceSessionHint,
    private val invalidateDerivedData: suspend (pluginId: String) -> Unit,
) {
    // A login, logout and favorite write on the same site must never race one another.
    private val actionLocks = ConcurrentHashMap<String, Mutex>()

    private fun actionLock(pluginId: String) = actionLocks.computeIfAbsent(pluginId) { Mutex() }

    suspend fun <T> commitForAccount(
        pluginId: String,
        session: PluginSessionState,
        commit: () -> T,
    ): T =
        actionLock(pluginId).withLock {
            check(session.signedIn) { "请先登录网站" }
            sessionHint.commitIfCurrent(pluginId, session, commit)
        }

    suspend fun <T> withAccount(
        pluginId: String,
        session: PluginSessionState,
        read: suspend () -> T,
    ): T =
        actionLock(pluginId).withLock {
            sessionHint.requireCurrent(pluginId, session)
            val result = read()
            sessionHint.requireCurrent(pluginId, session)
            result
        }

    /**
     * Runs [action], against the comic [sourceId] when it is comic-scoped, with the chosen
     * [optionId] when it asks for one. Returns the message to show the user.
     */
    suspend fun run(
        pluginId: String,
        action: PluginActionDescriptor,
        sourceId: String? = null,
        optionId: String? = null,
        expectedSession: PluginSessionState? = null,
        isCurrent: suspend () -> Boolean = { true },
    ): String =
        actionLock(pluginId).withLock {
            check(action.enabled) { "此操作暂时不可用" }
            if (action.kind == PluginActionKind.FAVORITE)
                check(expectedSession?.signedIn == true) { "请先登录网站" }
            // Check queued work under the source lock. Expiry or reconciliation can still
            // change the session while an automatic favorite verifies shelf membership.
            val revision = expectedSession?.let { sessionHint.revision(pluginId) }
            expectedSession?.let { sessionHint.requireCurrent(pluginId, it) }
            if (!isCurrent()) throw CancellationException("Source action superseded")
            if (revision != null) {
                currentCoroutineContext().ensureActive()
                check(revision == sessionHint.revision(pluginId)) { "网站账号已变更，请重新打开收藏" }
            }
            val result = invoke(pluginId, request(action, sourceId, optionId))
            sessionHint.applyOutcome(pluginId, action, result)
            invalidateDerivedData(pluginId)
            if (action.kind == PluginActionKind.FAVORITE)
                sessionHint.requireCurrent(pluginId, checkNotNull(expectedSession))
            // Only a top-level message has a defined UI representation.
            ((result as? JsonObject)?.get("message") as? JsonPrimitive)?.contentOrNull
                ?: "${action.title}：操作完成"
        }

    /** The runtime choices [action] offers for [sourceId], such as an account's folders. */
    suspend fun options(
        pluginId: String,
        action: PluginActionDescriptor,
        sourceId: String? = null,
        expectedSession: PluginSessionState,
    ): PluginActionOptions =
        withAccount(pluginId, expectedSession) {
            fetchOptions(pluginId, request(action, sourceId, optionId = null))
        }

    private fun request(action: PluginActionDescriptor, sourceId: String?, optionId: String?) =
        PluginActionRequest(
            actionId = action.id,
            input =
                buildJsonObject {
                    sourceId?.let { put("sourceId", it) }
                    optionId?.let { put(PluginActionDescriptor.OPTION_INPUT_ID, it) }
                },
        )
}
