package com.example.data.schedule.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackedCalendarAnimeDao {
    @Query("SELECT * FROM release_calendar_tracked ORDER BY addedAtUtcMillis DESC")
    fun observeAll(): Flow<List<TrackedCalendarAnimeEntity>>

    @Query("SELECT * FROM release_calendar_tracked ORDER BY addedAtUtcMillis DESC")
    suspend fun getAllOnce(): List<TrackedCalendarAnimeEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM release_calendar_tracked WHERE animeId = :animeId)")
    fun observeIsTracked(animeId: String): Flow<Boolean>

    @Query("SELECT * FROM release_calendar_tracked WHERE animeId = :animeId LIMIT 1")
    suspend fun getById(animeId: String): TrackedCalendarAnimeEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entity: TrackedCalendarAnimeEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<TrackedCalendarAnimeEntity>)

    @Update
    suspend fun update(entity: TrackedCalendarAnimeEntity)

    @Query("DELETE FROM release_calendar_tracked WHERE animeId = :animeId")
    suspend fun deleteById(animeId: String): Int

    @Query("DELETE FROM release_calendar_tracked")
    suspend fun deleteAll(): Int
}
