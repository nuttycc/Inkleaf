package com.exio.inkleaf.ui

import com.exio.inkleaf.plugin.PluginDownloadException
import com.exio.inkleaf.plugin.PluginInstallErrorCode
import com.exio.inkleaf.plugin.PluginInstallException
import com.exio.inkleaf.plugin.PluginInstallResult
import com.exio.inkleaf.plugin.PluginInstallStatus
import com.exio.inkleaf.plugin.PluginRuntimeUnavailableException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * How one source install names itself. The device list only ever updates a source it already has,
 * while the repository can install one for the first time, so the same outcome reads differently
 * per screen.
 */
internal enum class SourceInstallVerb(val pastText: String, val failureText: String, val working: String) {
    Install("已安装", "安装失败", "安装中"),
    Update("已更新", "更新失败", "更新中"),
}

/** What one install outcome should say, how it should look, and what it can offer to open. */
internal data class SourceInstallMessage(
    val text: String,
    val isError: Boolean,
    val openPluginId: String? = null,
)

/** The snackbar wording for one install outcome, in the verb of the screen that raised it. */
internal fun sourceInstallMessage(
    outcome: PluginInstallResult,
    verb: SourceInstallVerb,
    sourceName: String? = null,
): SourceInstallMessage {
    val name = sourceName ?: outcome.validation?.packageContent?.manifest?.name ?: "漫画源"
    return when (outcome.status) {
        PluginInstallStatus.INSTALLED,
        PluginInstallStatus.ALREADY_INSTALLED ->
            if (outcome.activatable) {
                SourceInstallMessage(
                    text = "${verb.pastText} $name",
                    isError = false,
                    openPluginId = outcome.pluginId,
                )
            } else {
                SourceInstallMessage(
                    text = "$name 已安装但未激活：${outcome.failureReason()}",
                    isError = true,
                    openPluginId = outcome.pluginId,
                )
            }
        PluginInstallStatus.REJECTED ->
            SourceInstallMessage(
                text = "$name ${verb.failureText}：${outcome.failureReason()}",
                isError = true,
                openPluginId = null,
            )
    }
}

internal fun PluginInstallResult.failureReason(): String? = when {
    status == PluginInstallStatus.REJECTED -> errorCode.installReason()
    !activatable -> PluginInstallErrorCode.INCOMPATIBLE_VERSION.installReason()
    else -> null
}

private fun PluginInstallErrorCode?.installReason(): String = when (this) {
    PluginInstallErrorCode.NOT_A_FILE -> "找不到安装包，请重新选择文件"
    PluginInstallErrorCode.PACKAGE_TOO_LARGE -> "安装包超出大小限制"
    PluginInstallErrorCode.VALIDATION_FAILED -> "安装包未通过验证，请换用有效的安装包"
    PluginInstallErrorCode.VERSION_CONFLICT -> "与已安装的同版本包冲突，请换用新版"
    PluginInstallErrorCode.DOWNGRADE_NOT_ALLOWED -> "安装包比当前版本旧，无法降级"
    PluginInstallErrorCode.INCOMPATIBLE_VERSION -> "与当前 Inkleaf 不兼容，请换用兼容版本"
    PluginInstallErrorCode.STORAGE_FAILURE -> "无法写入安装包，请检查剩余存储空间"
    null -> "安装被拒绝，请检查安装包"
}

/** Only user-facing reasons can be saved in the update report. Never persist raw exceptions. */
internal fun Throwable.sourceFailureReason(): String = when (this) {
    is PluginRuntimeUnavailableException -> "运行环境无法启动，请重启 Inkleaf 后重试"
    is PluginInstallException -> code.installReason()
    is PluginDownloadException -> message ?: "下载失败"
    is SocketTimeoutException -> "连接超时，请稍后重试"
    is UnknownHostException -> "无法连接下载站点，请检查网络或下载地址"
    is IOException -> "无法读取或保存安装包，请检查网络和存储空间"
    else -> "未能完成安装或激活，请检查漫画源状态后重试"
}
