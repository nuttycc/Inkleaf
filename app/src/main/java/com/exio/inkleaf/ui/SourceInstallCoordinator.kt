package com.exio.inkleaf.ui

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.plugin.InstalledPlugin
import com.exio.inkleaf.plugin.PluginDownloadSource
import com.exio.inkleaf.plugin.PluginInstallResult
import com.exio.inkleaf.plugin.PluginRepoEntry
import com.exio.inkleaf.plugin.PluginRuntimeUnavailableException
import com.exio.inkleaf.plugin.PluginUpdateCandidate
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class SourceInstallProgress(
    val id: String,
    val name: String,
    val verb: SourceInstallVerb,
    val position: Int? = null,
    val total: Int? = null,
) {
    val text: String get() = buildString {
        if (position != null) append("$position / $total · ")
        append("${verb.working}：$name")
    }
}

/** Both list destinations share this gate, including the read back after a rollback. */
@Stable
internal class SourceInstallCoordinator(
    application: InkleafApplication,
    private val scope: CoroutineScope,
    private val onSourcesChanged: () -> Unit = {},
) {
    private val manager = application.pluginManager
    private val store = SourceUpdateReportStore(File(application.noBackupFilesDir, "plugin-repo/update-report.json"))
    var plugins by mutableStateOf<List<InstalledPlugin>?>(null)
        private set
    var loadFailed by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var progress by mutableStateOf<SourceInstallProgress?>(null)
        private set
    var notice by mutableStateOf<SourceInstallMessage?>(null)
        private set
    var report by mutableStateOf<SourceUpdateReport?>(null)
        private set

    fun refresh() = runGuarded { readInstalled() }

    private suspend fun readInstalled() {
        try {
            val installed = withContext(Dispatchers.IO) { manager.installed() }
            if (report == null) report = store.read()
            plugins = installed
            loadFailed = false
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            plugins = null
            loadFailed = true
        }
    }

    private fun runGuarded(operation: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                operation()
            } finally {
                if (progress != null) onSourcesChanged()
                progress = null
                busy = false
            }
        }
    }

    fun consumeNotice(message: SourceInstallMessage) {
        if (notice === message) notice = null
    }

    fun install(entry: PluginRepoEntry, name: String) = runGuarded {
        notice = null
        progress = SourceInstallProgress(entry.id, name, SourceInstallVerb.Install)
        val message = try {
            val outcome = manager.installUrl(entry.downloadSource(), activate = true)
            sourceInstallMessage(outcome, SourceInstallVerb.Install, name)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            SourceInstallMessage("$name 安装失败：${error.sourceFailureReason()}", isError = true)
        }
        readInstalled()
        notice = message
    }

    fun update(url: String, entry: PluginRepoEntry, name: String, active: String) =
        updateEntries(url, listOf(PluginUpdateCandidate(entry, active, entry.version)), singleName = name)

    fun updateAll(url: String, candidates: List<PluginUpdateCandidate>) = updateEntries(url, candidates)

    /** A single retry replaces only its own failure. Successful entries are never queued for retry. */
    private fun updateEntries(url: String, candidates: List<PluginUpdateCandidate>, singleName: String? = null) =
        runGuarded {
            notice = null
            val previous = report?.takeIf { it.repository == url }?.problems.orEmpty()
            val problems = previous.toMutableMap()
            var failed = 0
            var skipped = 0
            var stopped: String? = null
            var singleResult: SourceInstallMessage? = null
            for ((index, candidate) in candidates.withIndex()) {
                val entry = candidate.entry
                val skip = stopped != null
                val reason = if (skip) {
                    skipped++
                    stopped
                } else {
                    val name = singleName ?: entry.name
                    progress = SourceInstallProgress(
                        id = entry.id,
                        name = name,
                        verb = SourceInstallVerb.Update,
                        position = if (singleName == null) index + 1 else null,
                        total = candidates.size,
                    )
                    try {
                        val outcome = manager.installUrl(entry.downloadSource(), activate = true)
                        if (singleName != null) singleResult = sourceInstallMessage(outcome, SourceInstallVerb.Update, name)
                        outcome.failureReason()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        val reason = error.sourceFailureReason()
                        if (error is PluginRuntimeUnavailableException) stopped = reason
                        if (singleName != null) singleResult = SourceInstallMessage("$name 更新失败：$reason", true)
                        reason
                    }
                }
                if (reason == null) {
                    problems.remove(entry.id)
                } else {
                    if (!skip) failed++
                    problems[entry.id] = SourceUpdateProblem(
                        candidate.installedVersion, entry.version, entry.sha256, reason, skip,
                    )
                }
            }
            val next = SourceUpdateReport(url, problems)
            report = next
            val saved = problems == previous || store.save(next)
            readInstalled()
            val result = singleResult ?: SourceInstallMessage(
                text = buildString {
                    append("已更新 ${candidates.size - failed - skipped} 个漫画源")
                    if (failed > 0) append("，$failed 个失败")
                    if (skipped > 0) append("，$skipped 个未尝试")
                },
                isError = failed > 0,
            )
            notice = if (saved) result else result.copy(text = "${result.text}。更新记录未保存", isError = true)
        }

    fun installUrl(source: PluginDownloadSource, onOutcome: (PluginInstallResult?, String?) -> Unit) {
        place(onOutcome) { manager.installUrl(source, activate = true) }
    }

    fun installFile(uri: Uri, onOutcome: (PluginInstallResult?, String?) -> Unit) {
        place(onOutcome) { manager.installUri(uri, activate = true) }
    }

    private fun place(
        onOutcome: (PluginInstallResult?, String?) -> Unit,
        call: suspend () -> PluginInstallResult,
    ) = runGuarded {
        try {
            onOutcome(call(), null)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            onOutcome(null, error.sourceFailureReason())
        }
    }
}

/** File and URL import own their form results and cancellation lifetime. */
@Composable
internal fun rememberSourceInstallCoordinator(): SourceInstallCoordinator {
    val application = LocalContext.current.applicationContext as InkleafApplication
    val scope = rememberCoroutineScope()
    return remember(application, scope) { SourceInstallCoordinator(application, scope) }
}
