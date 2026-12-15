package com.sui.recorder.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * All reads and writes for the library index.
 *
 * The observable queries are what makes the library reactive: a take that is
 * inserted when the writer closes the container reaches the screen as a new
 * flow emission, with no manual refresh and no app restart.
 */
@Dao
interface RecordingDao {

    @Query("SELECT * FROM recordings ORDER BY recordedAtMillis DESC")
    fun observeRecordings(): Flow<List<RecordingEntity>>

    @Query("SELECT * FROM recordings")
    suspend fun recordings(): List<RecordingEntity>

    @Query("SELECT path FROM recordings")
    suspend fun paths(): List<String>

    @Upsert
    suspend fun upsert(recording: RecordingEntity)

    @Query("DELETE FROM recordings WHERE path = :path")
    suspend fun delete(path: String)

    @Query("UPDATE recordings SET path = :newPath, name = :newName WHERE path = :oldPath")
    suspend fun rename(oldPath: String, newPath: String, newName: String)

    @Query("UPDATE bookmarks SET recordingPath = :newPath WHERE recordingPath = :oldPath")
    suspend fun renameBookmarks(oldPath: String, newPath: String)

    @Query("SELECT positionMs FROM bookmarks WHERE recordingPath = :path ORDER BY positionMs")
    fun observeBookmarks(path: String): Flow<List<Long>>

    @Query("SELECT positionMs FROM bookmarks WHERE recordingPath = :path ORDER BY positionMs")
    suspend fun bookmarks(path: String): List<Long>

    @Insert
    suspend fun insertBookmark(bookmark: BookmarkEntity): Long

    @Query("DELETE FROM bookmarks WHERE recordingPath = :path AND positionMs = :positionMs")
    suspend fun deleteBookmark(path: String, positionMs: Long)

    @Query("DELETE FROM bookmarks WHERE recordingPath = :path")
    suspend fun deleteBookmarks(path: String)
}
