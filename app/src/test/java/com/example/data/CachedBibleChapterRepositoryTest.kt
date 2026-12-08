package com.example.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class CachedBibleChapterRepositoryTest {
    private lateinit var database: AppDatabase
    private lateinit var repository: Repository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = Repository(
            bibleSectionDao = database.bibleSectionDao(),
            verseNoteDao = database.verseNoteDao(),
            favoriteVerseDao = database.favoriteVerseDao(),
            recentChapterDao = database.recentChapterDao(),
            studyEventDao = database.studyEventDao(),
            context = context,
            cachedBibleChapterDao = database.cachedBibleChapterDao()
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun cachesAndRestoresVersesWithoutLosingUnicodeOrPunctuation() = runBlocking {
        val source = chapter(
            bibleId = "RV1960",
            chapterId = "JHN.3",
            text = "Jesús dijo: «Venid» — él respondió.\nY añadió: \"Amén\"."
        )

        repository.cacheBibleChapter(source)
        val restored = repository.getCachedBibleChapter("RV1960", "JHN.3")

        assertThat(restored).isEqualTo(source)
    }

    @Test
    fun cacheIdentityIsIsolatedByCanonicalTranslation() = runBlocking {
        repository.cacheBibleChapter(chapter("RVR1960", "JHN.3", "Texto Reina-Valera"))

        val throughCanonicalAlias = repository.getCachedBibleChapter("RV1960", "JHN.3")
        val otherTranslation = repository.getCachedBibleChapter("NVI", "JHN.3")

        assertThat(throughCanonicalAlias?.bibleId).isEqualTo("RV1960")
        assertThat(throughCanonicalAlias?.verses?.first()?.text).isEqualTo("Texto Reina-Valera")
        assertThat(otherTranslation).isNull()

        repository.cacheBibleChapter(chapter("NVI", "JHN.3", "Texto NVI"))
        assertThat(repository.getCachedBibleChapter("NVI", "JHN.3")?.verses?.first()?.text)
            .isEqualTo("Texto NVI")
    }

    @Test
    fun freshOnlineChapterReplacesTheSavedCopy() = runBlocking {
        repository.cacheBibleChapter(chapter("RV1960", "JHN.3", "Texto antiguo"))
        repository.cacheBibleChapter(chapter("RV1960", "JHN.3", "Texto actualizado"))

        assertThat(repository.getCachedBibleChapter("RV1960", "JHN.3")?.verses?.first()?.text)
            .isEqualTo("Texto actualizado")
    }

    @Test
    fun keepsOnlyTheMostRecentFiftyChapters() = runBlocking {
        repeat(REMOTE_CHAPTER_CACHE_LIMIT + 5) { index ->
            val chapterNumber = index + 1
            repository.cacheBibleChapter(
                chapter("RV1960", "JHN.$chapterNumber", "Versículo $chapterNumber")
            )
        }

        assertThat(database.cachedBibleChapterDao().countCachedChapters())
            .isEqualTo(REMOTE_CHAPTER_CACHE_LIMIT)
        assertThat(repository.getCachedBibleChapter("RV1960", "JHN.1")).isNull()
        assertThat(repository.getCachedBibleChapter("RV1960", "JHN.55")).isNotNull()
    }

    @Test
    fun doesNotPersistAnEmptyChapter() = runBlocking {
        var rejected = false
        try {
            repository.cacheBibleChapter(chapter("RV1960", "JHN.3", "texto").copy(verses = emptyList()))
        } catch (_: IllegalArgumentException) {
            rejected = true
        }

        assertThat(rejected).isTrue()
        assertThat(database.cachedBibleChapterDao().countCachedChapters()).isEqualTo(0)
    }

    @Test
    fun removesCorruptCachedPayloadAndReturnsNoChapter() = runBlocking {
        database.cachedBibleChapterDao().upsert(
            CachedBibleChapterEntity(
                bibleId = "RV1960",
                bookId = "JHN",
                chapterId = "JHN.3",
                chapterNumber = 3,
                totalChapters = 21,
                reference = "Juan 3",
                versesJson = "not-json",
                cachedAt = 1L
            )
        )

        assertThat(repository.getCachedBibleChapter("RV1960", "JHN.3")).isNull()
        assertThat(database.cachedBibleChapterDao().countCachedChapters()).isEqualTo(0)
    }

    private fun chapter(bibleId: String, chapterId: String, text: String): ResolvedChapter {
        val chapterNumber = chapterId.substringAfter('.').toInt()
        return ResolvedChapter(
            bibleId = bibleId,
            bookId = chapterId.substringBefore('.'),
            chapterId = chapterId,
            chapterNumber = chapterNumber,
            totalChapters = maxOf(21, chapterNumber),
            reference = "Juan $chapterNumber",
            verses = listOf(
                ParsedVerse(number = 1, text = text),
                ParsedVerse(number = 2, text = "Una segunda línea")
            )
        )
    }
}
