package com.exio.inkleaf.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.exio.inkleaf.data.ReaderImageSettings
import com.exio.inkleaf.data.ReaderPageDirection
import com.exio.inkleaf.data.ReaderPageStatusColor
import com.exio.inkleaf.data.ReaderPageStatusPosition
import com.exio.inkleaf.data.ReaderSettings
import com.exio.inkleaf.data.ReaderSettingsRepository
import com.exio.inkleaf.data.ReaderStageBackground
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal class ReaderSettingsActions(
    val onPageDirectionChanged: (ReaderPageDirection) -> Unit,
    val onStageBackgroundChanged: (ReaderStageBackground) -> Unit,
    val onPageStatusPositionChanged: (ReaderPageStatusPosition) -> Unit,
    val onPageStatusColorChanged: (ReaderPageStatusColor) -> Unit,
    val onImagesChanged: ((ReaderImageSettings) -> ReaderImageSettings) -> Unit,
    val onBookImageOverrideChanged: (Boolean) -> Unit,
)

internal class ReaderSettingsViewModel(app: Application, private val book: String?) : AndroidViewModel(app) {
    private val repository = ReaderSettingsRepository(app)

    // Do not start an automatic decode before reading a saved Original or book override.
    val settings: StateFlow<ReaderSettings?> =
        repository.settingsFor(book).stateIn(
            viewModelScope,
            SharingStarted.Lazily,
            null,
        )

    val actions =
        ReaderSettingsActions(
            onPageDirectionChanged = { value ->
                viewModelScope.launch { repository.setPageDirection(value) }
            },
            onStageBackgroundChanged = { value ->
                viewModelScope.launch { repository.setStageBackground(value) }
            },
            onPageStatusPositionChanged = { value ->
                viewModelScope.launch { repository.setPageStatusPosition(value) }
            },
            onPageStatusColorChanged = { value ->
                viewModelScope.launch { repository.setPageStatusColor(value) }
            },
            onImagesChanged = { change ->
                viewModelScope.launch { repository.updateImages(book, change) }
            },
            onBookImageOverrideChanged = { enabled ->
                if (book != null) viewModelScope.launch { repository.setBookImageOverride(book, enabled) }
            },
        )
}
