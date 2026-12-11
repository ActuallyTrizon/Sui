package com.sui.recorder.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private const val STORE_NAME = "sui_recording_metadata"

/** Single DataStore instance for per-recording notes. */
val Context.suiRecordingMetadataStore: DataStore<Preferences> by preferencesDataStore(name = STORE_NAME)

/**
 * Bookmarks and DSP tags for a recording, keyed by absolute path.
 *
 * The container formats Sui writes have nowhere portable to put either: Ogg
 * `OpusTags` would carry them for Opus only, and WAV has no equivalent (a
 * `LIST` chunk would have to be patched into a file the writer is streaming).
 * Keeping them in preferences means a take's notes survive app restarts and
 * work for both formats; moving a file outside the library drops them, which is
 * the honest trade for 0.1.0 and is noted in PROGRESS.
 */
class RecordingMetadataStore(private val dataStore: DataStore<Preferences>) {

    fun bookmarks(path: String): Flow<List<Long>> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { preferences -> decodePositions(preferences[bookmarkKey(path)]) }

    fun tags(path: String): Flow<List<String>> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { preferences -> decodeTags(preferences[tagKey(path)]) }

    suspend fun addBookmark(path: String, positionMs: Long) {
        if (positionMs < 0) return
        dataStore.edit { preferences ->
            val current = decodePositions(preferences[bookmarkKey(path)])
            // Two taps 200 ms apart are one bookmark intention, not two markers.
            if (current.none { kotlin.math.abs(it - positionMs) < BOOKMARK_MERGE_MS }) {
                preferences[bookmarkKey(path)] = encodePositions((current + positionMs).sorted())
            }
        }
    }

    suspend fun removeBookmark(path: String, positionMs: Long) {
        dataStore.edit { preferences ->
            val remaining = decodePositions(preferences[bookmarkKey(path)]).filterNot { it == positionMs }
            if (remaining.isEmpty()) {
                preferences.remove(bookmarkKey(path))
            } else {
                preferences[bookmarkKey(path)] = encodePositions(remaining)
            }
        }
    }

    suspend fun saveTags(path: String, tags: List<String>) {
        dataStore.edit { preferences ->
            if (tags.isEmpty()) {
                preferences.remove(tagKey(path))
            } else {
                preferences[tagKey(path)] = tags.joinToString(SEPARATOR)
            }
        }
    }

    /** Drops everything stored for a path (used when a recording is deleted). */
    suspend fun clear(path: String) {
        dataStore.edit { preferences ->
            preferences.remove(bookmarkKey(path))
            preferences.remove(tagKey(path))
        }
    }

    private fun bookmarkKey(path: String) = longPreferencesKey("bookmarks:$path")

    private fun tagKey(path: String) = stringPreferencesKey("tags:$path")

    private fun decodePositions(encoded: String?): List<Long> =
        encoded?.split(SEPARATOR)?.mapNotNull { it.toLongOrNull() } ?: emptyList()

    private fun decodeTags(encoded: String?): List<String> =
        encoded?.split(SEPARATOR)?.filter { it.isNotBlank() } ?: emptyList()

    private fun encodePositions(positions: List<Long>): String =
        positions.joinToString(SEPARATOR) { it.toString() }

    private companion object {
        const val SEPARATOR = ","
        const val BOOKMARK_MERGE_MS = 250L
    }
}
