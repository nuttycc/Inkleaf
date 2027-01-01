package com.exio.inkleaf.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier

/** 一次性消息 → Snackbar：展示完立即消费，防止旋转屏幕后重复弹出。 各屏的"ViewModel 消息 + 展示后清空"契约收在这一处。 */
@Composable
internal fun SnackbarMessageEffect(
    message: String?,
    hostState: SnackbarHostState,
    onConsumed: () -> Unit,
) {
    LaunchedEffect(message) {
        message?.let {
            hostState.showSnackbar(it)
            onConsumed()
        }
    }
}

/** 让长书名、目录名和操作后果在按钮上方独立滚动。 */
@Composable
internal fun DialogBodyText(text: String) {
    Text(text, modifier = Modifier.verticalScroll(rememberScrollState()))
}

@Composable
internal fun ConfirmDialog(
    title: String,
    text: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String = "取消",
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { DialogBodyText(text) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(dismissLabel) }
        },
    )
}
