package com.exio.inkleaf.ui

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal interface SourceSettingsStore {
    /** Returns after the previous runtime and its derived content have been invalidated. */
    suspend fun setValues(pluginId: String, values: Map<String, String>, settingIds: Set<String>)

    suspend fun clear(pluginId: String)
}

/**
 * Owns the values shown by the source detail screen and the rule that an edit becomes durable
 * before an action runs. Only the revision that finished saving can be marked persisted.
 */
internal class SourceSettingsDraft(private val store: SourceSettingsStore) {
    private val _values = MutableStateFlow<Map<String, String>>(emptyMap())
    val values: StateFlow<Map<String, String>> = _values.asStateFlow()

    private var authoritativeSettingIds: Set<String>? = null
    private val settingsRevision = AtomicLong(0L)
    private val persistedSettingsRevision = AtomicLong(0L)
    private val saveMutex = Mutex()

    /** Replaces the displayed values with a stored snapshot and starts a clean revision. */
    fun load(values: Map<String, String>, settingIds: Set<String>? = null) {
        _values.value = values
        authoritativeSettingIds = settingIds
        markClean()
    }

    /** Adopts the descriptor ids a save may persist. */
    fun adoptDescriptorIds(settingIds: Set<String>) {
        authoritativeSettingIds = settingIds
    }

    fun setValue(settingId: String, value: String) {
        if (_values.value[settingId] == value) return
        // Update optimistically so controls do not bounce while DataStore catches up.
        _values.value = _values.value + (settingId to value)
        settingsRevision.incrementAndGet()
    }

    fun hasPending(): Boolean = settingsRevision.get() != persistedSettingsRevision.get()

    /** Drain edits that arrive during a save before navigating away or running an action. */
    suspend fun flush(pluginId: String) {
        saveMutex.withLock {
            while (hasPending()) {
                val revision = settingsRevision.get()
                val values = _values.value
                val settingIds =
                    checkNotNull(authoritativeSettingIds) {
                        "Plugin setting descriptors are unavailable"
                    }
                store.setValues(pluginId, values, settingIds)
                persistedSettingsRevision.set(revision)
            }
        }
    }

    /** Clears stored and displayed values; descriptor ids stay valid for later edits. */
    suspend fun clear(pluginId: String) {
        saveMutex.withLock {
            store.clear(pluginId)
            _values.value = emptyMap()
            val revision = settingsRevision.incrementAndGet()
            persistedSettingsRevision.set(revision)
        }
    }

    /** Marks the current snapshot persisted without writing, after uninstall cleared it. */
    fun markClean() {
        persistedSettingsRevision.set(settingsRevision.get())
    }
}
