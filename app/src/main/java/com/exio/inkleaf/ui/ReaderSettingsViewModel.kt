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

internal class ReaderSettingsViewModel(app: Application, private val book: String?) : AndroidViewModel(app) {
    private val repository = ReaderSettingsRepository(app)

    // Do not start an automatic decode before reading a saved Original or book override.
    val settings: StateFlow<ReaderSettings?> =
        repository.settingsFor(book).stateIn(
            viewModelScope,
            SharingStarted.Lazily,
            null,
        )

    fun updateImages(change: (ReaderImageSettings) -> ReaderImageSettings) {
        viewModelScope.launch { repository.updateImages(book, change) }
    }

    fun setBookImageOverride(enabled: Boolean) {
        if (book != null) viewModelScope.launch { repository.setBookImageOverride(book, enabled) }
    }

    fun setPageDirection(value: ReaderPageDirection) {
        viewModelScope.launch { repository.setPageDirection(value) }
    }

    fun setStageBackground(value: ReaderStageBackground) {
        viewModelScope.launch { repository.setStageBackground(value) }
    }

    fun setPageStatusPosition(value: ReaderPageStatusPosition) {
        viewModelScope.launch { repository.setPageStatusPosition(value) }
    }

    fun setPageStatusColor(value: ReaderPageStatusColor) {
        viewModelScope.launch { repository.setPageStatusColor(value) }
    }
}
