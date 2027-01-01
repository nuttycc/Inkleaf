package com.exio.inkleaf.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.exio.inkleaf.R

@Composable
internal fun ReaderToolsPanelContent(
    isFavorite: Boolean,
    onToggleFavorite: (() -> Unit)?,
    onSetCover: (() -> Unit)?,
    onSaveToGallery: (() -> Unit)?,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(12.dp),
    ) {
        if (onToggleFavorite != null) {
            ReaderTool(
                label = if (isFavorite) "取消收藏" else "收藏图片",
                icon = if (isFavorite) R.drawable.ic_favorite else R.drawable.ic_favorite_border,
                onClick = onToggleFavorite,
                active = isFavorite,
            )
        }
        if (onSaveToGallery != null) {
            ReaderTool("保存到相册", R.drawable.ic_download, onSaveToGallery)
        }
        if (onSetCover != null) {
            ReaderTool("设为封面", R.drawable.ic_image, onSetCover)
        }
    }
}

@Composable
private fun RowScope.ReaderTool(
    label: String,
    @DrawableRes icon: Int,
    onClick: () -> Unit,
    active: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (active) colors.primaryContainer else colors.surfaceContainerHigh,
        contentColor = if (active) colors.onPrimaryContainer else colors.onSurface,
        modifier = Modifier.weight(1f),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 12.dp),
        ) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                tint = if (active) colors.onPrimaryContainer else colors.primary,
                modifier = Modifier.size(24.dp),
            )
            Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
        }
    }
}
