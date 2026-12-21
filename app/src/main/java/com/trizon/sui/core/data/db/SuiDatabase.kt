package com.trizon.sui.core.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration

/**
 * The library index.
 *
 * One database, two tables: the takes themselves and their bookmarks. Schemas
 * are exported to `app/schemas` so every upgrade can be checked without a
 * device. Add a Migration to [MIGRATIONS] with each version change; never use
 * destructive fallback, because bookmarks and tags only live here. The folder
 * on disk stays authoritative for audio files.
 */
@Database(
    entities = [RecordingEntity::class, BookmarkEntity::class],
    version = 1,
    exportSchema = true,
)
@TypeConverters(RecordingConverters::class)
abstract class SuiDatabase : RoomDatabase() {

    abstract fun recordings(): RecordingDao

    companion object {
        private const val NAME = "sui_library.db"

        /// Migrations from older schema versions; version 1 is the baseline.
        private val MIGRATIONS: Array<Migration> = emptyArray()

        fun build(context: Context): SuiDatabase =
            Room.databaseBuilder(context, SuiDatabase::class.java, NAME)
                .addMigrations(*MIGRATIONS)
                .build()
    }
}
