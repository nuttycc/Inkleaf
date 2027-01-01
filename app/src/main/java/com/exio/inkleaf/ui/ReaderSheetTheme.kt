package com.exio.inkleaf.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import com.exio.inkleaf.ui.theme.LocalThemeSettings
import com.exio.inkleaf.ui.theme.rememberInkleafColorScheme

@Composable
internal fun ReaderSheetTheme(content: @Composable () -> Unit) {
    // Keep the whole foreground/background pair dark, even when the shelf uses a light theme.
    MaterialTheme(
        colorScheme = rememberInkleafColorScheme(LocalThemeSettings.current, isDark = true),
        content = content,
    )
}
