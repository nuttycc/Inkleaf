package com.exio.inkleaf.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember

internal data class SourceSnackbarVisuals(
    override val message: String,
    val isError: Boolean,
    override val actionLabel: String? = null,
    override val withDismissAction: Boolean = false,
    override val duration: SnackbarDuration = SnackbarDuration.Short,
) : SnackbarVisuals

/**
 * Transient feedback shared by the source screens. Results that need reading stay on the screen that
 * raised them; this carries the outcomes a user watches land in a list they are already looking at.
 */
@Composable
internal fun SourceSnackbarHost(coordinator: SourceInstallCoordinator, onOpenSource: (String) -> Unit) {
    val hostState = remember { SnackbarHostState() }
    val message = coordinator.notice
    LaunchedEffect(message) {
        if (message == null) return@LaunchedEffect
        val id = message.openPluginId
        try {
            val result = hostState.showSnackbar(
                SourceSnackbarVisuals(
                    message = message.text,
                    isError = message.isError,
                    actionLabel = id?.let { "查看详情" },
                    withDismissAction = id != null,
                    duration = if (message.isError || id != null) SnackbarDuration.Long else SnackbarDuration.Short,
                )
            )
            if (result == SnackbarResult.ActionPerformed && id != null && !coordinator.busy) onOpenSource(id)
        } finally {
            coordinator.consumeNotice(message)
        }
    }
    SnackbarHost(hostState) { data ->
        val isError = (data.visuals as? SourceSnackbarVisuals)?.isError == true
        if (isError) {
            Snackbar(
                snackbarData = data,
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                actionColor = MaterialTheme.colorScheme.error,
                dismissActionContentColor = MaterialTheme.colorScheme.onErrorContainer,
            )
        } else {
            Snackbar(
                snackbarData = data,
                containerColor = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                actionColor = MaterialTheme.colorScheme.inversePrimary,
            )
        }
    }
}
