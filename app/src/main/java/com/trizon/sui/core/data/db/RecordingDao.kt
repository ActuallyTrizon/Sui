package com.trizon.sui.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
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
abstract class RecordingDao {

    @Query("SELECT * FROM recordings ORDER BY recordedAtMillis DESC")
    abstract fun observeRecordings(): Flow<List<RecordingEntity>>

    @Query("SELECT * FROM recordings")
    abstract suspend fun recordings(): List<RecordingEntity>

    @Upsert
    abstract suspend fun upsert(recording: RecordingEntity)

    @Query("DELETE FROM recordings WHERE path = :path")
    abstract suspend fun delete(path: String)

    @Query("UPDATE recordings SET path = :newPath, name = :newName WHERE path = :oldPath")
    abstract suspend fun rename(oldPath: String, newPath: String, newName: String)

    @Query("UPDATE bookmarks SET recordingPath = :newPath WHERE recordingPath = :oldPath")
    abstract suspend fun renameBookmarks(oldPath: String, newPath: String)

    @Transaction
    open suspend fun renameWithBookmarks(oldPath: String, newPath: String, newName: String) {
        rename(oldPath, newPath, newName)
        renameBookmarks(oldPath, newPath)
    }

    @Query("SELECT positionMs FROM bookmarks WHERE recordingPath = :path ORDER BY positionMs")
    abstract fun observeBookmarks(path: String): Flow<List<Long>>

    @Query("SELECT positionMs FROM bookmarks WHERE recordingPath = :path ORDER BY positionMs")
    abstract suspend fun bookmarks(path: String): List<Long>

    @Insert
    abstract suspend fun insertBookmark(bookmark: BookmarkEntity): Long

    @Query("DELETE FROM bookmarks WHERE recordingPath = :path AND positionMs = :positionMs")
    abstract suspend fun deleteBookmark(path: String, positionMs: Long)

    @Query("DELETE FROM bookmarks WHERE recordingPath = :path")
    abstract suspend fun deleteBookmarks(path: String)

    @Transaction
    open suspend fun deleteWithBookmarks(path: String) {
        delete(path)
        deleteBookmarks(path)
    }
}
