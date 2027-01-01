package com.exio.inkleaf.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

private val Context.readerSettingsDataStore by preferencesDataStore(name = "reader_settings")

enum class ReaderPageDirection {
    LEFT_TO_RIGHT,
    RIGHT_TO_LEFT,
}

enum class ReaderStageBackground {
    BLACK,
    DARK_GRAY,
    BEIGE,
}

enum class ReaderPageStatusPosition {
    START,
    CENTER,
    END,
}

enum class ReaderPageStatusColor {
    AUTO,
    WHITE,
    BLACK,
}

data class ReaderSettings(
    val pageDirection: ReaderPageDirection = ReaderPageDirection.LEFT_TO_RIGHT,
    val stageBackground: ReaderStageBackground = ReaderStageBackground.BLACK,
    val pageStatusPosition: ReaderPageStatusPosition = ReaderPageStatusPosition.CENTER,
    val pageStatusColor: ReaderPageStatusColor = ReaderPageStatusColor.AUTO,
    val images: ReaderImageSettings = ReaderImageSettings(),
    /** Null for temporary previews that have no library identity. */
    val bookImageOverride: Boolean? = null,
)

/** Converts stored enum names to a complete settings value, including safe defaults. */
internal fun readerSettingsFromStoredValues(
    pageDirection: String?,
    stageBackground: String?,
    pageStatusPosition: String?,
    pageStatusColor: String?,
): ReaderSettings =
    ReaderSettings(
        pageDirection = pageDirection.toEnum(ReaderPageDirection.LEFT_TO_RIGHT),
        stageBackground = stageBackground.toEnum(ReaderStageBackground.BLACK),
        pageStatusPosition = pageStatusPosition.toEnum(ReaderPageStatusPosition.CENTER),
        pageStatusColor = pageStatusColor.toEnum(ReaderPageStatusColor.AUTO),
    )

class ReaderSettingsRepository(context: Context) {
    private val dataStore = context.applicationContext.readerSettingsDataStore

    fun settingsFor(book: String?): Flow<ReaderSettings> =
        dataStore.data.map { prefs ->
            readerSettingsFromStoredValues(
                pageDirection = prefs[KEY_PAGE_DIRECTION],
                stageBackground = prefs[KEY_STAGE_BACKGROUND],
                pageStatusPosition = prefs[KEY_PAGE_STATUS_POSITION],
                pageStatusColor = prefs[KEY_PAGE_STATUS_COLOR],
            ).copy(
                images = prefs.imagesFor(book),
                bookImageOverride = book?.let { prefs[imageKey(it)] != null },
            )
        }

    private fun imageKey(book: String?) =
        stringPreferencesKey(if (book == null) "images" else "images.book.$book")

    private fun Preferences.imagesFor(book: String?): ReaderImageSettings {
        val stored = this[imageKey(book)] ?: this[imageKey(null)] ?: return ReaderImageSettings()
        return try {
            imageJson.decodeFromString<ReaderImageSettings>(stored)
        } catch (_: IllegalArgumentException) {
            ReaderImageSettings()
        }
    }

    suspend fun setBookImageOverride(book: String, enabled: Boolean) {
        dataStore.edit { prefs ->
            val key = imageKey(book)
            if (enabled) {
                if (prefs[key] == null) prefs[key] = imageJson.encodeToString(prefs.imagesFor(null))
            } else {
                prefs.remove(key)
            }
        }
    }

    suspend fun updateImages(book: String?, change: (ReaderImageSettings) -> ReaderImageSettings) {
        dataStore.edit { prefs ->
            val key = imageKey(book).takeIf { prefs[it] != null } ?: imageKey(null)
            prefs[key] = imageJson.encodeToString(change(prefs.imagesFor(book)))
        }
    }

    suspend fun setPageDirection(value: ReaderPageDirection) {
        dataStore.edit { it[KEY_PAGE_DIRECTION] = value.name }
    }

    suspend fun setStageBackground(value: ReaderStageBackground) {
        dataStore.edit { it[KEY_STAGE_BACKGROUND] = value.name }
    }

    suspend fun setPageStatusPosition(value: ReaderPageStatusPosition) {
        dataStore.edit { it[KEY_PAGE_STATUS_POSITION] = value.name }
    }

    suspend fun setPageStatusColor(value: ReaderPageStatusColor) {
        dataStore.edit { it[KEY_PAGE_STATUS_COLOR] = value.name }
    }

    private companion object {
        val imageJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val KEY_PAGE_DIRECTION = stringPreferencesKey("page_direction")
        val KEY_STAGE_BACKGROUND = stringPreferencesKey("stage_background")
        val KEY_PAGE_STATUS_POSITION = stringPreferencesKey("page_status_position")
        val KEY_PAGE_STATUS_COLOR = stringPreferencesKey("page_status_color")
    }
}
