package com.sui.recorder.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter

/** One saved take. Path is the primary key; stale rows are removed by sync. */
@Entity(tableName = "recordings")
data class RecordingEntity(
    @PrimaryKey val path: String,
    val name: String,
    val format: String,
    val sampleRate: Int,
    val channels: Int,
    val bitrateKbps: Int,
    val durationMs: Long,
    val sizeBytes: Long,
    val recordedAtMillis: Long,
    val peaks: List<Float>,
    val tags: List<String>,
)

/** A bookmark inside a recording. No foreign key: markers can precede the row. */
@Entity(tableName = "bookmarks", indices = [Index("recordingPath")])
data class BookmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val recordingPath: String,
    @ColumnInfo(name = "positionMs") val positionMs: Long,
    val label: String? = null,
    val createdAtMillis: Long,
)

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
        const val SEPARATOR = "\u001F"
    }
}
