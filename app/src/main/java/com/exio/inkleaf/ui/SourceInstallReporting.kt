package com.exio.inkleaf.ui

import com.exio.inkleaf.plugin.PluginDownloadException
import com.exio.inkleaf.plugin.PluginErrorCode
import com.exio.inkleaf.plugin.PluginInstallErrorCode
import com.exio.inkleaf.plugin.PluginInstallException
import com.exio.inkleaf.plugin.PluginInstallResult
import com.exio.inkleaf.plugin.PluginInstallStatus
import com.exio.inkleaf.plugin.PluginIssueCode
import com.exio.inkleaf.plugin.PluginRpcException
import com.exio.inkleaf.plugin.PluginRpcProtocolException
import com.exio.inkleaf.plugin.PluginRuntimeUnavailableException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Wording follows the requested operation, independent of which list started it. */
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
    val reason = outcome.failureReason()
    val rejected = outcome.status == PluginInstallStatus.REJECTED
    val text = when {
        reason == null -> "${verb.pastText} $name"
        rejected -> "$name ${verb.failureText}：$reason"
        verb == SourceInstallVerb.Update -> "$name 新版未激活：$reason"
        else -> "$name 已安装但未激活：$reason"
    }
    return SourceInstallMessage(text, isError = reason != null, openPluginId = if (rejected) null else outcome.pluginId)
}

internal fun PluginInstallResult.failureReason(): String? = when {
    errorCode == PluginInstallErrorCode.VALIDATION_FAILED -> when (validation?.errors?.firstOrNull()?.code) {
        PluginIssueCode.INVALID_ARCHIVE -> "无法打开压缩包，请重新下载安装包"
        PluginIssueCode.MISSING_MANIFEST, PluginIssueCode.MISSING_ENTRY -> "安装包缺少必要文件，请换用完整的安装包"
        PluginIssueCode.UNSUPPORTED_MANIFEST_VERSION -> "不支持此安装包格式，请换用兼容版本"
        PluginIssueCode.MISSING_REQUIRED_CAPABILITY -> "缺少必要的漫画源功能，请换用其他版本"
        PluginIssueCode.INVALID_VERSION, PluginIssueCode.INVALID_API_VERSION -> "版本信息无效，请换用其他版本"
        else -> errorCode.installReason()
    }
    status == PluginInstallStatus.REJECTED -> errorCode.installReason()
    !activatable -> PluginInstallErrorCode.INCOMPATIBLE_VERSION.installReason()
    else -> null
}

private fun PluginInstallErrorCode?.installReason(): String = when (this) {
    PluginInstallErrorCode.NOT_A_FILE -> "找不到安装包，请重新选择文件"
    PluginInstallErrorCode.PACKAGE_TOO_LARGE -> "安装包超出大小限制"
    PluginInstallErrorCode.VALIDATION_FAILED -> "安装包未通过验证，请换用有效的安装包"
    PluginInstallErrorCode.CATALOG_MISMATCH -> "安装包中的漫画源或版本与目录不符，请刷新仓库"
    PluginInstallErrorCode.VERSION_CONFLICT -> "与已安装的同版本包冲突，请换用新版"
    PluginInstallErrorCode.DOWNGRADE_NOT_ALLOWED -> "安装包比当前版本旧，无法降级"
    PluginInstallErrorCode.INCOMPATIBLE_VERSION -> "与当前 Inkleaf 不兼容，请换用兼容版本"
    PluginInstallErrorCode.STORAGE_FAILURE -> "无法写入安装包，请检查剩余存储空间"
    null -> "安装被拒绝，请检查安装包"
}

/** Only user-facing reasons can be saved in the update report. Never persist raw exceptions. */
internal fun Throwable.sourceFailureReason(): String = when (this) {
    is PluginRuntimeUnavailableException -> "运行环境无法启动，请重启 Inkleaf 后重试"
    is PluginRpcException -> when (error.code) {
        PluginErrorCode.TIMEOUT -> "漫画源启动超时，请重试"
        PluginErrorCode.QUOTA_EXCEEDED -> "漫画源超出运行限制，请换用其他版本"
        PluginErrorCode.PLUGIN_PROTOCOL -> "漫画源响应格式错误，请换用兼容版本"
        else -> "漫画源启动失败，请重试或换用其他版本"
    }
    is PluginRpcProtocolException -> "无法读取漫画源响应，请换用兼容版本"
    is PluginInstallException -> code.installReason()
    is PluginDownloadException -> message ?: "下载失败"
    is SocketTimeoutException -> "连接超时，请稍后重试"
    is UnknownHostException -> "无法连接下载站点，请检查网络或下载地址"
    is IOException -> "无法读取或保存安装包，请检查网络和存储空间"
    else -> "未能完成安装或激活，请检查漫画源状态后重试"
}
