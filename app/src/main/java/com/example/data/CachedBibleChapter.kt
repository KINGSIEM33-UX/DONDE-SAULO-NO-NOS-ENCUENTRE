package com.example.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import org.json.JSONArray
import org.json.JSONObject

const val REMOTE_CHAPTER_CACHE_LIMIT = 50

@Entity(
    tableName = "cached_bible_chapters",
    primaryKeys = ["bibleId", "chapterId"],
    indices = [Index(value = ["cachedAt"])]
)
data class CachedBibleChapterEntity(
    val bibleId: String,
    val bookId: String,
    val chapterId: String,
    val chapterNumber: Int,
    val totalChapters: Int,
    val reference: String,
    val versesJson: String,
    val cachedAt: Long
)

@Dao
interface CachedBibleChapterDao {
    @Query(
        "SELECT * FROM cached_bible_chapters " +
            "WHERE bibleId = :bibleId AND chapterId = :chapterId LIMIT 1"
    )
    suspend fun getChapter(bibleId: String, chapterId: String): CachedBibleChapterEntity?

    @Query("DELETE FROM cached_bible_chapters WHERE bibleId = :bibleId AND chapterId = :chapterId")
    suspend fun deleteChapter(bibleId: String, chapterId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(chapter: CachedBibleChapterEntity)

    @Query(
        "DELETE FROM cached_bible_chapters WHERE rowid NOT IN (" +
            "SELECT rowid FROM cached_bible_chapters " +
            "ORDER BY cachedAt DESC, rowid DESC LIMIT :maxEntries)"
    )
    suspend fun trimToMostRecent(maxEntries: Int)

    @Transaction
    suspend fun upsertAndTrim(chapter: CachedBibleChapterEntity, maxEntries: Int) {
        upsert(chapter)
        trimToMostRecent(maxEntries)
    }

    @Query("SELECT COUNT(*) FROM cached_bible_chapters")
    suspend fun countCachedChapters(): Int
}

internal fun ResolvedChapter.toCachedBibleChapterEntity(
    canonicalBibleId: String,
    cachedAt: Long = System.currentTimeMillis()
): CachedBibleChapterEntity {
    require(canonicalBibleId.isNotBlank()) { "La traducción no puede estar vacía" }
    require(bookId.isNotBlank()) { "El identificador del libro no puede estar vacío" }
    require(chapterId.isNotBlank()) { "El identificador del capítulo no puede estar vacío" }
    require(chapterNumber > 0) { "El número del capítulo debe ser positivo" }
    require(totalChapters >= chapterNumber) { "El total de capítulos debe incluir este capítulo" }
    require(reference.isNotBlank()) { "La referencia no puede estar vacía" }
    return CachedBibleChapterEntity(
        bibleId = canonicalBibleId,
        bookId = bookId,
        chapterId = chapterId,
        chapterNumber = chapterNumber,
        totalChapters = totalChapters,
        reference = reference,
        versesJson = CachedBibleChapterCodec.encode(verses),
        cachedAt = cachedAt
    )
}

internal fun CachedBibleChapterEntity.toResolvedChapter(): ResolvedChapter = ResolvedChapter(
    bibleId = bibleId,
    bookId = bookId,
    chapterId = chapterId,
    chapterNumber = chapterNumber,
    totalChapters = totalChapters,
    reference = reference,
    verses = CachedBibleChapterCodec.decode(versesJson)
)

internal object CachedBibleChapterCodec {
    fun encode(verses: List<ParsedVerse>): String {
        require(verses.isNotEmpty()) { "No se puede guardar un capítulo sin versículos" }
        val array = JSONArray()
        verses.forEach { verse ->
            require(verse.number > 0) { "El número del versículo debe ser positivo" }
            require(verse.text.isNotBlank()) { "El texto del versículo no puede estar vacío" }
            array.put(
                JSONObject()
                    .put("number", verse.number)
                    .put("text", verse.text)
            )
        }
        return array.toString()
    }

    fun decode(json: String): List<ParsedVerse> {
        val array = JSONArray(json)
        require(array.length() > 0) { "La copia local no contiene versículos" }
        return (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            val number = item.getInt("number")
            val text = item.getString("text")
            require(number > 0) { "La copia local contiene un número de versículo inválido" }
            require(text.isNotBlank()) { "La copia local contiene un versículo vacío" }
            ParsedVerse(number = number, text = text)
        }
    }
}
