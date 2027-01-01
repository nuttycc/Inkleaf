package com.exio.inkleaf.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal enum class ReaderPanel {
    Chapters,
    Bookmarks,
    Tools,
    Settings,
}

internal fun ReaderPanel.title(): String =
    when (this) {
        ReaderPanel.Chapters -> "章节列表"
        ReaderPanel.Bookmarks -> "本书书签"
        ReaderPanel.Tools -> "当前页工具"
        ReaderPanel.Settings -> "阅读设置"
    }

@Composable
internal fun ReaderAttachedPanel(
    panel: ReaderPanel?,
    content: @Composable ColumnScope.(ReaderPanel) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (panel == null) return
    ReaderSheetTheme {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier =
                modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).semantics {
                    paneTitle = panel.title()
                },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content(panel)
            }
        }
    }
}

@Composable
internal fun ReaderAttachedPanelHeader(
    title: String,
    modifier: Modifier = Modifier,
    action: @Composable (() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 4.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (action != null) {
            action()
        }
    }
}

@Composable
internal fun ReaderAttachedPanelDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
    )
}
