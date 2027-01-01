package com.exio.inkleaf.ui

import com.exio.inkleaf.plugin.PluginRepoEntry
import com.exio.inkleaf.replaceFileAtomically
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Keep the reason through the restart required by a runtime failure, never a runnable retry queue. */
@Serializable
internal data class SourceUpdateProblem(
    val fromVersion: String,
    val targetVersion: String,
    val sha256: String?,
    val reason: String,
    val skipped: Boolean,
) {
    val text: String get() = (if (skipped) "未尝试" else "更新失败") + "：$reason"
}

@Serializable
internal data class SourceUpdateReport(
    val repository: String = "",
    val problems: Map<String, SourceUpdateProblem> = emptyMap(),
) {
    fun problemFor(url: String, id: String, active: String?, entry: PluginRepoEntry?): SourceUpdateProblem? {
        if (repository != url) return null
        val problem = problems[id] ?: return null
        if (problem.fromVersion != active) return null
        if (entry != null && (problem.targetVersion != entry.version || problem.sha256 != entry.sha256)) return null
        return problem
    }
}

/** The list coordinator serializes reads and writes. Disk errors must not undo completed installs. */
internal class SourceUpdateReportStore(private val file: File) {
    suspend fun read(): SourceUpdateReport = withContext(Dispatchers.IO) {
        try {
            Json.decodeFromString<SourceUpdateReport>(file.readText())
        } catch (_: IOException) {
            SourceUpdateReport()
        } catch (_: IllegalArgumentException) {
            SourceUpdateReport()
        }
    }

    suspend fun save(report: SourceUpdateReport): Boolean = withContext(Dispatchers.IO) {
        val temp = File(file.parentFile, file.name + ".tmp")
        try {
            file.parentFile?.mkdirs()
            temp.writeText(Json.encodeToString(if (report.problems.isEmpty()) SourceUpdateReport() else report))
            replaceFileAtomically(temp.toPath(), file.toPath())
            true
        } catch (_: IOException) {
            false
        } finally {
            temp.delete()
        }
    }
}
