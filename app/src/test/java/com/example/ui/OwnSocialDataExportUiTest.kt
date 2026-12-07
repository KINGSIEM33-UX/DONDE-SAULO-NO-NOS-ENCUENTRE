package com.example.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.example.data.AppDatabase
import com.example.data.Repository
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.ThemeMode
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class OwnSocialDataExportUiTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun guestCanReadScopeButCannotStartAnExport() = withTestViewModel { viewModel ->
        composeTestRule.setContent {
            MyApplicationTheme {
                SettingsScreen(
                    viewModel = viewModel,
                    themeMode = ThemeMode.SOCIAL_CLARO,
                    textSize = 16f,
                    textPadding = 16f,
                    userLoggedIn = false,
                    userEmail = ""
                )
            }
        }

        composeTestRule.onNodeWithTag("settings_panel")
            .performScrollToNode(hasText("Exportación parcial de datos sociales"))
        composeTestRule.onNodeWithText("Exportación parcial de datos sociales").assertIsDisplayed()
        composeTestRule.onNodeWithText("Inicia sesión para exportar tus datos sociales.").assertIsDisplayed()
        composeTestRule.onNodeWithTag("own_social_data_export_button").assertDoesNotExist()
    }

    @Test
    fun signedInUserMustConfirmThePartialScopeBeforeChoosingAFile() = withTestViewModel { viewModel ->
        viewModel.currentUserId.value = "ui-test-user"
        composeTestRule.setContent {
            MyApplicationTheme {
                SettingsScreen(
                    viewModel = viewModel,
                    themeMode = ThemeMode.SOCIAL_CLARO,
                    textSize = 16f,
                    textPadding = 16f,
                    userLoggedIn = true,
                    userEmail = "test@example.invalid"
                )
            }
        }

        composeTestRule.onNodeWithTag("settings_panel")
            .performScrollToNode(hasTestTag("own_social_data_export_button"))
        composeTestRule.onNodeWithTag("own_social_data_export_button")
            .assertIsDisplayed()
            .performClick()
        composeTestRule.onNodeWithText("Revisar la exportación").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Se creará un JSON parcial con tu perfil social y hasta 60 publicaciones públicas propias."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Elegir ubicación").assertIsDisplayed()
        composeTestRule.onNodeWithText("Cancelar").performClick()
        composeTestRule.onNodeWithText("Revisar la exportación").assertDoesNotExist()
        assert(!viewModel.ownSocialDataExportState.value.isExporting)
    }

    @Test
    fun returningFromTheFilePickerAfterAnAccountChangeIsRejected() = withTestViewModel { viewModel ->
        viewModel.currentUserId.value = "new-account"
        val context = ApplicationProvider.getApplicationContext<Context>()

        viewModel.exportOwnSocialDataToUri(
            uri = Uri.parse("content://unused.authority/export.json"),
            expectedUserId = "previous-account",
            contentResolver = context.contentResolver
        )

        val state = viewModel.ownSocialDataExportState.value
        assertThat(state.isExporting).isFalse()
        assertThat(state.succeeded).isFalse()
        assertThat(state.message).contains("La sesión cambió")
    }

    private fun withTestViewModel(block: (MainViewModel) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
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
        val viewModel = MainViewModel(repository, socialRepository = null)
        val store = ViewModelStore().apply { put("own-social-export-test", viewModel) }
        try {
            block(viewModel)
        } finally {
            store.clear()
            database.close()
        }
    }
}
