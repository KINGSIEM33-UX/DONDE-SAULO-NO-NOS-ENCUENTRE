package com.example.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.data.PublicPost
import com.example.data.SavedPostItem
import com.example.data.SavedPostsState
import com.example.data.SavedPostsStatus
import com.example.ui.theme.MyApplicationTheme
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicPostSaveUiTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun cardLoadsSaveStateAndOffersRetryAndToggle() {
        val loads = AtomicInteger(0)
        val toggles = AtomicInteger(0)
        val state = mutableStateOf<PublicPostSaveState?>(null)
        val post = PublicPost(
            id = "public_post_${"a".repeat(32)}",
            authorId = "author_123",
            authorName = "Autora",
            text = "Publicación para guardar"
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                PublicPostCard(
                    post = post,
                    isOwnPost = false,
                    isDeleting = false,
                    likeState = PublicPostLikeState(PublicPostLikeStatus.READY),
                    saveState = state.value,
                    onLoadSave = { loads.incrementAndGet() },
                    onToggleSave = { toggles.incrementAndGet() },
                    accountKey = "account_123",
                    onLoadLike = {},
                    onToggleLike = {},
                    onDelete = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        assertThat(loads.get()).isEqualTo(1)

        composeTestRule.runOnIdle {
            state.value = PublicPostSaveState(
                status = PublicPostSaveStatus.ERROR,
                message = "No se pudo comprobar el guardado."
            )
        }
        composeTestRule.onNodeWithText("No se pudo comprobar el guardado.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Reintentar").performClick()
        assertThat(loads.get()).isEqualTo(2)

        composeTestRule.runOnIdle {
            state.value = PublicPostSaveState(PublicPostSaveStatus.READY)
        }
        composeTestRule.onNodeWithTag("public_post_save_${post.id}").performClick()
        assertThat(toggles.get()).isEqualTo(1)

        composeTestRule.runOnIdle { state.value = null }
        composeTestRule.waitForIdle()
        assertThat(loads.get()).isEqualTo(3)
    }

    @Test
    fun savedForeignPostReportsAndOmitsUnavailableComments() {
        val reportedPostId = AtomicReference<String?>(null)
        val post = PublicPost(
            id = "public_post_${"b".repeat(32)}",
            authorId = "author_123",
            authorName = "Autora",
            text = "Publicación pública guardada"
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                Column(Modifier.fillMaxSize()) {
                    SavedPostsList(
                        state = SavedPostsState(
                            status = SavedPostsStatus.READY,
                            items = listOf(SavedPostItem(post.id, post))
                        ),
                        postLikeStates = emptyMap(),
                        postSaveStates = emptyMap(),
                        currentUid = "owner_123",
                        deletingPostIds = emptySet(),
                        postActionMessage = null,
                        onLoadLike = {},
                        onToggleLike = {},
                        onRetry = {},
                        onLoadMore = {},
                        onRemove = {},
                        onLoadSave = {},
                        onToggleSave = {},
                        onDelete = {},
                        onReportPost = { reportedPostId.set(it) }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("report_public_post_${post.id}").performClick()
        composeTestRule.runOnIdle { assertThat(reportedPostId.get()).isEqualTo(post.id) }
        composeTestRule.onAllNodesWithTag("public_post_comments_toggle_${post.id}").assertCountEquals(0)
    }

    @Test
    fun savedOwnPostDeleteButtonCallsProvidedAction() {
        val deletedPostId = AtomicReference<String?>(null)
        val post = PublicPost(
            id = "public_post_${"b".repeat(32)}",
            authorId = "owner_123",
            authorName = "Propietario",
            text = "Publicación propia guardada"
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                Column(Modifier.fillMaxSize()) {
                    SavedPostsList(
                        state = SavedPostsState(
                            status = SavedPostsStatus.READY,
                            items = listOf(SavedPostItem(post.id, post))
                        ),
                        postLikeStates = emptyMap(),
                        postSaveStates = emptyMap(),
                        currentUid = "owner_123",
                        deletingPostIds = emptySet(),
                        postActionMessage = null,
                        onLoadLike = {},
                        onToggleLike = {},
                        onRetry = {},
                        onLoadMore = {},
                        onRemove = {},
                        onLoadSave = {},
                        onToggleSave = {},
                        onDelete = { deletedPostId.set(it) },
                        onReportPost = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithContentDescription("Borrar publicación pública").performClick()
        assertThat(deletedPostId.get()).isEqualTo(post.id)
    }
}
