package com.example.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.FavoriteVerse
import com.example.data.Repository
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class FavoriteVerseSourceNavigationUiTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun favoriteOpensItsKnownSourceAndLegacyFavoriteDoesNotGuessTranslation() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val (database, repository) = createInMemoryRepository(context)
            val modernFavoriteId = repository.insertFavoriteVerse(
                FavoriteVerse(
                    sectionId = "JHN.3",
                    bibleId = "RV1960",
                    verseReference = "Juan 3:16",
                    verseText = "Porque de tal manera amó Dios al mundo"
                )
            ).toInt()
            val legacyFavoriteId = repository.insertFavoriteVerse(
                FavoriteVerse(
                    sectionId = "JHN.4",
                    bibleId = null,
                    verseReference = "Juan 4:1",
                    verseText = "Pasaje legacy sin traducción conocida"
                )
            ).toInt()
            val viewModel = MainViewModel(repository, socialRepository = null)
            val viewModelStore = ViewModelStore().apply {
                put("favorite-source-navigation-test", viewModel)
            }
            var openedChapter: Pair<String, String>? = null

            try {
                composeTestRule.setContent {
                    MyApplicationTheme {
                        FavoritesScreen(viewModel) { bibleId, chapterId ->
                            openedChapter = bibleId to chapterId
                        }
                    }
                }
                composeTestRule.waitUntil(timeoutMillis = TEST_TIMEOUT_MS) {
                    composeTestRule.onAllNodesWithTag("open_favorite_chapter_$modernFavoriteId")
                        .fetchSemanticsNodes().isNotEmpty() &&
                        composeTestRule.onAllNodesWithTag(
                            "favorite_chapter_unavailable_$legacyFavoriteId"
                        ).fetchSemanticsNodes().isNotEmpty()
                }

                composeTestRule.onNodeWithTag("open_favorite_chapter_$modernFavoriteId")
                    .performClick()
                assertEquals("RV1960" to "JHN.3", openedChapter)

                assertEquals(
                    0,
                    composeTestRule.onAllNodesWithTag(
                        "open_favorite_chapter_$legacyFavoriteId"
                    ).fetchSemanticsNodes().size
                )
                composeTestRule.onNodeWithTag(
                    "favorite_chapter_unavailable_$legacyFavoriteId"
                ).assertIsDisplayed()
                composeTestRule.onNodeWithText("Traducción no determinada (legacy)")
                    .assertIsDisplayed()
            } finally {
                viewModelStore.clear()
                database.close()
            }
        }
    }

    @Test
    fun readerBackReturnsToFavorites() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val (database, repository) = createInMemoryRepository(context)
            val favoriteId = repository.insertFavoriteVerse(
                FavoriteVerse(
                    sectionId = "JHN.5",
                    bibleId = "UNKNOWN",
                    verseReference = "Juan 5:1",
                    verseText = "Favorito de prueba para volver al origen"
                )
            ).toInt()
            repository.preferences.settingsFlow.first()
            repository.preferences.setWorld2ActiveTab("favorites")

            val viewModel = MainViewModel(repository, socialRepository = null).apply {
                switchToWorld2Bible()
            }
            val viewModelStore = ViewModelStore().apply {
                put("favorite-reader-return-test", viewModel)
            }

            try {
                composeTestRule.setContent {
                    MyApplicationTheme {
                        MainAppScreen(viewModel)
                    }
                }
                composeTestRule.waitUntil(timeoutMillis = NAVIGATION_TIMEOUT_MS) {
                    viewModel.world2ActiveTab.value == "favorites" &&
                        composeTestRule.onAllNodesWithTag(
                            "open_favorite_chapter_$favoriteId"
                        ).fetchSemanticsNodes().isNotEmpty()
                }

                composeTestRule.onNodeWithTag("open_favorite_chapter_$favoriteId")
                    .performClick()
                composeTestRule.waitUntil(timeoutMillis = NAVIGATION_TIMEOUT_MS) {
                    viewModel.world2ActiveTab.value == "bible_reader"
                }

                composeTestRule.onNodeWithContentDescription("Volver").performClick()
                composeTestRule.waitUntil(timeoutMillis = NAVIGATION_TIMEOUT_MS) {
                    viewModel.world2ActiveTab.value == "favorites" &&
                        composeTestRule.onAllNodesWithTag(
                            "open_favorite_chapter_$favoriteId"
                        ).fetchSemanticsNodes().isNotEmpty()
                }
            } finally {
                viewModelStore.clear()
                repository.preferences.setWorld2ActiveTab("library")
                database.close()
            }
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
            context = context
        )
        return database to repository
    }

    private companion object {
        const val TEST_TIMEOUT_MS = 5_000L
        const val NAVIGATION_TIMEOUT_MS = 10_000L
    }
}
