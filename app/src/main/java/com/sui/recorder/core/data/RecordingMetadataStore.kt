package com.sui.recorder.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.first

private const val STORE_NAME = "sui_recording_metadata"

/** Single DataStore instance for the pre-Room notes. */
val Context.suiRecordingMetadataStore: DataStore<Preferences> by preferencesDataStore(name = STORE_NAME)

/** Bookmarks and DSP tags read out of the old store, per recording path. */
data class LegacyNotes(
    val path: String,
    val bookmarks: List<Long>,
    val tags: List<String>,
)

/** One-way import of old bookmarks and tags into Room. */
class LegacyMetadataStore(private val dataStore: DataStore<Preferences>) {

    /// Returns old notes, or an empty list if already migrated.
    suspend fun drain(): List<LegacyNotes> {
        val snapshot = try {
            dataStore.data.first()
        } catch (_: IOException) {
            return emptyList()
        }
        if (snapshot[MIGRATED] == true) return emptyList()

        val bookmarks = mutableMapOf<String, MutableList<Long>>()
        val tags = mutableMapOf<String, MutableList<String>>()
        val stale = mutableListOf<String>()

        snapshot.asMap().forEach { (key, value) ->
            val name = key.name
            val encoded = value as? String ?: return@forEach
            when {
                name.startsWith(BOOKMARK_PREFIX) -> {
                    stale += name
                    bookmarks.getOrPut(name.removePrefix(BOOKMARK_PREFIX)) { mutableListOf() }
                        .addAll(encoded.split(SEPARATOR).mapNotNull { it.toLongOrNull() })
                }
                name.startsWith(TAG_PREFIX) -> {
                    stale += name
                    tags.getOrPut(name.removePrefix(TAG_PREFIX)) { mutableListOf() }
                        .addAll(encoded.split(SEPARATOR).filter { it.isNotBlank() })
                }
            }
        }

        dataStore.edit { preferences ->
            stale.forEach { preferences.remove(stringPreferencesKey(it)) }
            preferences[MIGRATED] = true
        }

        return (bookmarks.keys + tags.keys).map { path ->
            LegacyNotes(
                path = path,
                bookmarks = bookmarks[path]?.sorted().orEmpty(),
                tags = tags[path].orEmpty(),
            )
        }
    }

    private companion object {
        const val BOOKMARK_PREFIX = "bookmarks:"
        const val TAG_PREFIX = "tags:"
        const val SEPARATOR = ","
        val MIGRATED = booleanPreferencesKey("legacy_notes_migrated")
    }
}
