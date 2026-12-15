package com.sui.recorder.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter

/**
 * One saved take, as the library index sees it.
 *
 * Everything the list needs is stored here, including the waveform [peaks] that
 * the DSP thread builds while recording. The library therefore never has to
 * decode a file to draw a card: the only disk read on open is the Room query.
 *
 * The path is the primary key because the file on disk is what actually exists;
 * a row without its file is stale and is removed by the sync.
 */
@Entity(tableName = "recordings")
data class RecordingEntity(
    @PrimaryKey val path: String,
    val name: String,
    /** `OutputFormat` name, stored as text so reordering the enum cannot corrupt rows. */
    val format: String,
    val sampleRate: Int,
    val channels: Int,
    val bitrateKbps: Int,
    val durationMs: Long,
    val sizeBytes: Long,
    /** File modification time; the library sorts on this. */
    val recordedAtMillis: Long,
    val peaks: List<Float>,
    /** `DspTag` tokens that were enabled when the take was captured. */
    val tags: List<String>,
)

/**
 * A marker inside a recording.
 *
 * Bookmarks taken during a take land here before the recording row exists, so
 * there is deliberately no foreign key: a marker is just a path and a position,
 * and losing that pairing would silently drop the user's markers.
 */
@Entity(tableName = "bookmarks", indices = [Index("recordingPath")])
data class BookmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val recordingPath: String,
    @ColumnInfo(name = "positionMs") val positionMs: Long,
    val label: String? = null,
    val createdAtMillis: Long,
)

/** Room has no list columns; both lists are short, so text is enough. */
class RecordingConverters {

    @TypeConverter
    fun floatsToString(values: List<Float>): String =
        values.joinToString(SEPARATOR) { it.toString() }

    @TypeConverter
    fun stringToFloats(encoded: String): List<Float> =
        if (encoded.isEmpty()) emptyList() else encoded.split(SEPARATOR).mapNotNull { it.toFloatOrNull() }

    @TypeConverter
    fun stringsToString(values: List<String>): String = values.joinToString(SEPARATOR)

    @TypeConverter
    fun stringToStrings(encoded: String): List<String> =
        if (encoded.isEmpty()) emptyList() else encoded.split(SEPARATOR)

    private companion object {
        // Unit separator: it cannot appear in a tag token or in a float literal.
        const val SEPARATOR = "\u001F"
    }
}
