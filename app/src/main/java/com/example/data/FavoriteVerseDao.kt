package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface FavoriteVerseDao {
    @Query("SELECT * FROM favorite_verses ORDER BY timestamp DESC")
    fun getAllFavoriteVerses(): Flow<List<FavoriteVerse>>

    @Query(
        "SELECT id FROM favorite_verses " +
            "WHERE sectionId = :sectionId AND verseReference = :verseReference " +
            "AND (bibleId = :bibleId OR (bibleId IS NULL AND :bibleId IS NULL)) " +
            "ORDER BY id LIMIT 1"
    )
    suspend fun findByIdentity(
        sectionId: String,
        bibleId: String?,
        verseReference: String
    ): Int?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertFavoriteVerse(favoriteVerse: FavoriteVerse): Long

    @Transaction
    suspend fun insertFavoriteVerseIfAbsent(favoriteVerse: FavoriteVerse): Long {
        val existingId = findByIdentity(
            sectionId = favoriteVerse.sectionId,
            bibleId = favoriteVerse.bibleId,
            verseReference = favoriteVerse.verseReference
        )
        return existingId?.toLong() ?: insertFavoriteVerse(favoriteVerse)
    }

    @Query("DELETE FROM favorite_verses WHERE id = :id")
    suspend fun deleteFavoriteVerse(id: Int)
}
