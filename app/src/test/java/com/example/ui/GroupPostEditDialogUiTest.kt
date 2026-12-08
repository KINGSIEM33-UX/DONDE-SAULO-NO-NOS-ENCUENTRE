package com.example.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.example.data.GroupPostEditState
import com.example.ui.theme.MyApplicationTheme
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class GroupPostEditDialogUiTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun editDialogShowsCharacterCountAndCallsSaveWithUpdatedDraft() {
        val state = mutableStateOf(
            GroupPostEditState(
                postId = "post_1",
                groupId = "group_1",
                groupGenerationId = "a".repeat(32),
                originalText = "Texto original",
                draft = "Texto original"
            )
        )
        val saveCalls = AtomicInteger(0)
        val cancelCalls = AtomicInteger(0)

        composeTestRule.setContent {
            MyApplicationTheme {
                GroupPostEditDialog(
                    state = state.value,
                    onDraftChange = { state.value = state.value.copy(draft = it) },
                    onSave = { saveCalls.incrementAndGet() },
                    onCancel = { cancelCalls.incrementAndGet() }
                )
            }
        }

        composeTestRule.onNodeWithText("Editar publicación del grupo").assertIsDisplayed()
        composeTestRule.onNodeWithTag("group_post_edit_text").performTextReplacement("Editado")
        composeTestRule.onNodeWithText("7/2000").assertIsDisplayed()
        composeTestRule.onNodeWithTag("save_group_post_edit").performClick()
        composeTestRule.runOnIdle {
            assertThat(state.value.draft).isEqualTo("Editado")
            assertThat(saveCalls.get()).isEqualTo(1)
            assertThat(cancelCalls.get()).isEqualTo(0)
        }
    }

    @Test
    fun editDialogDisablesSaveAndCancelWhileSaving() {
        composeTestRule.setContent {
            MyApplicationTheme {
                GroupPostEditDialog(
                    state = GroupPostEditState(
                        postId = "post_1",
                        groupId = "group_1",
                        groupGenerationId = "a".repeat(32),
                        originalText = "Texto original",
                        draft = "Texto nuevo",
                        isSaving = true
                    ),
                    onDraftChange = {},
                    onSave = {},
                    onCancel = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("save_group_post_edit").assertIsNotEnabled()
        composeTestRule.onNodeWithText("Cancelar").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("group_post_edit_text").assertIsNotEnabled()
    }
}
