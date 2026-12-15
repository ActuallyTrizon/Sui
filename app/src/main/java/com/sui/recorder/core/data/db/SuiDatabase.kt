package com.sui.recorder.core.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

/**
 * The library index.
 *
 * One database, two tables: the takes themselves and their bookmarks. There is
 * no destructive migration path to maintain yet (version 1), and the folder on
 * disk stays authoritative — a wiped database refills itself from the folder on
 * the next sync.
 */
@Database(
    entities = [RecordingEntity::class, BookmarkEntity::class],
    version = 1,
    exportSchema = false,
)
@TypeConverters(RecordingConverters::class)
abstract class SuiDatabase : RoomDatabase() {

    abstract fun recordings(): RecordingDao

    companion object {
        private const val NAME = "sui_library.db"

        fun build(context: Context): SuiDatabase =
            Room.databaseBuilder(context, SuiDatabase::class.java, NAME).build()
    }
}
