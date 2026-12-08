package com.example.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.ParsedVerse
import com.example.data.Repository
import com.example.data.ResolvedChapter
import com.example.ui.theme.MyApplicationTheme
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class BibleReaderOfflineCacheUiTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun showsSavedChapterAndOfflineNoticeWhenRemoteFetchFails(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (database, repository) = createInMemoryRepository(context)
        val savedChapter = chapter("Texto guardado para leer sin conexión")
        repository.cacheBibleChapter(savedChapter)
        val viewModel = MainViewModel(repository, socialRepository = null)
        val viewModelStore = ViewModelStore().apply { put("bible-offline-cache-test", viewModel) }
        val remoteCalls = AtomicInteger()

        try {
            composeTestRule.setContent {
                MyApplicationTheme {
                    BibleReaderScreen(
                        bibleId = "RV1960",
                        chapterId = "JHN.3",
                        viewModel = viewModel,
                        onBack = {},
                        fetchChapter = { _, _ ->
                            remoteCalls.incrementAndGet()
                            throw IOException("sin conexión")
                        }
                    )
                }
            }

            composeTestRule.waitUntil(timeoutMillis = 5_000L) { remoteCalls.get() == 1 }
            composeTestRule.onNodeWithText("Texto guardado para leer sin conexión")
                .assertIsDisplayed()
            composeTestRule.onNodeWithText("No se pudo actualizar. Mostrando la copia guardada.")
                .assertIsDisplayed()
            composeTestRule.onNodeWithText("Reintentar").performClick()
            composeTestRule.waitUntil(timeoutMillis = 5_000L) { remoteCalls.get() == 2 }
        } finally {
            viewModelStore.clear()
            database.close()
        }
    }

    @Test
    fun keepsTheExistingErrorAndRetryWhenNoOfflineCopyExists(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (database, repository) = createInMemoryRepository(context)
        val viewModel = MainViewModel(repository, socialRepository = null)
        val viewModelStore = ViewModelStore().apply { put("bible-no-cache-test", viewModel) }
        val remoteCalls = AtomicInteger()

        try {
            composeTestRule.setContent {
                MyApplicationTheme {
                    BibleReaderScreen(
                        bibleId = "RV1960",
                        chapterId = "JHN.3",
                        viewModel = viewModel,
                        onBack = {},
                        fetchChapter = { _, _ ->
                            remoteCalls.incrementAndGet()
                            throw IOException("sin conexión")
                        }
                    )
                }
            }

            composeTestRule.waitUntil(timeoutMillis = 5_000L) {
                remoteCalls.get() == 1 &&
                    composeTestRule.onAllNodesWithText(
                        "No se pudo cargar el capítulo (sin conexión)."
                    ).fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithText("No se pudo cargar el capítulo (sin conexión).")
                .assertIsDisplayed()
            composeTestRule.onNodeWithText("Reintentar").assertIsDisplayed()
        } finally {
            viewModelStore.clear()
            database.close()
        }
    }

    @Test
    fun successfulRefreshReplacesTheCachedChapter(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (database, repository) = createInMemoryRepository(context)
        repository.cacheBibleChapter(chapter("Texto guardado anterior"))
        val viewModel = MainViewModel(repository, socialRepository = null)
        val viewModelStore = ViewModelStore().apply { put("bible-cache-refresh-test", viewModel) }
        val refreshedChapter = chapter("Texto actualizado desde la red")

        try {
            composeTestRule.setContent {
                MyApplicationTheme {
                    BibleReaderScreen(
                        bibleId = "RV1960",
                        chapterId = "JHN.3",
                        viewModel = viewModel,
                        onBack = {},
                        fetchChapter = { _, _ -> refreshedChapter }
                    )
                }
            }

            composeTestRule.onNodeWithText("Texto actualizado desde la red")
                .assertIsDisplayed()
            assertEquals(
                "Texto actualizado desde la red",
                repository.getCachedBibleChapter("RV1960", "JHN.3")?.verses?.first()?.text
            )
        } finally {
            viewModelStore.clear()
            database.close()
        }
    }

    private fun createInMemoryRepository(context: Context): Pair<AppDatabase, Repository> {
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repository = Repository(
            bibleSectionDao = database.bibleSectionDao(),
            verseNoteDao = database.verseNoteDao(),
            favoriteVerseDao = database.favoriteVerseDao(),
            recentChapterDao = database.recentChapterDao(),
            studyEventDao = database.studyEventDao(),
            context = context,
            cachedBibleChapterDao = database.cachedBibleChapterDao()
        )
        return database to repository
    }

    private fun chapter(text: String): ResolvedChapter = ResolvedChapter(
        bibleId = "RV1960",
        bookId = "JHN",
        chapterId = "JHN.3",
        chapterNumber = 3,
        totalChapters = 21,
        reference = "Juan 3",
        verses = listOf(
            ParsedVerse(number = 1, text = text),
            ParsedVerse(number = 2, text = "La segunda frase del capítulo")
        )
    )
}
