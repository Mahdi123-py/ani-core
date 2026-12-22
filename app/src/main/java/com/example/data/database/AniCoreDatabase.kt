package com.example.data.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.data.schedule.database.TrackedCalendarAnimeDao
import com.example.data.schedule.database.TrackedCalendarAnimeEntity

@Database(
    entities = [TrackedCalendarAnimeEntity::class],
    version = 1,
    exportSchema = false
)
abstract class AniCoreDatabase : RoomDatabase() {
    abstract fun trackedCalendarAnimeDao(): TrackedCalendarAnimeDao

    companion object {
        private const val DATABASE_NAME = "anicore_app.db"

        @Volatile
        private var INSTANCE: AniCoreDatabase? = null

        fun getInstance(context: Context): AniCoreDatabase {
            val appContext = context.applicationContext ?: context
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    appContext,
                    AniCoreDatabase::class.java,
                    DATABASE_NAME
                )
                    .fallbackToDestructiveMigration(false)
                    .build()
                    .also { INSTANCE = it }
            }
        }

        fun resetForTesting() {
            synchronized(this) {
                try {
                    if (INSTANCE?.isOpen == true) {
                        INSTANCE?.close()
                    }
                } catch (_: Exception) {
                }
                INSTANCE = null
            }
        }
    }
}
