package com.example.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.example.data.PublicPost
import com.example.data.PublicPostComment
import com.example.data.PublicPostCommentsState
import com.example.data.PublicPostCommentsStatus
import com.example.data.PublicPostEditState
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
    fun imageOnlyPublicPostRendersAnAccessibleImageSlot() {
        val postId = "public_post_${"c".repeat(32)}"
        val post = PublicPost(
            id = postId,
            authorId = "owner_123",
            authorName = "Propietario",
            text = "",
            imagePath = "public-posts/owner_123/$postId/image"
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                PublicPostCard(
                    post = post,
                    isOwnPost = false,
                    isDeleting = false,
                    likeState = PublicPostLikeState(PublicPostLikeStatus.READY),
                    accountKey = "viewer_123",
                    onLoadLike = {},
                    onToggleLike = {},
                    onDelete = {},
                    imageUrlLoader = { throw IllegalStateException("offline test") }
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("public_post_image_$postId").assertIsDisplayed()
        composeTestRule.onNodeWithText("No se pudo cargar la foto.").assertIsDisplayed()
        composeTestRule.onNodeWithText("").assertDoesNotExist()
    }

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
    fun savedForeignPostReportsAndOffersCommentsAndReports() {
        val reportedPostId = AtomicReference<String?>(null)
        val reportedCommentId = AtomicReference<String?>(null)
        val commentsState = mutableStateOf<PublicPostCommentsState?>(null)
        val post = PublicPost(
            id = "public_post_${"b".repeat(32)}",
            authorId = "author_123",
            authorName = "Autora",
            text = "Publicación pública guardada"
        )
        val comment = PublicPostComment(
            id = "public_comment_${"c".repeat(32)}",
            postId = post.id,
            authorId = "author_123",
            authorName = "Autora",
            text = "Comentario guardado"
        )
        val commentActions = PublicPostCommentActions(
            toggle = {
                commentsState.value = PublicPostCommentsState(
                    status = PublicPostCommentsStatus.READY,
                    comments = listOf(comment)
                )
            }, retry = {}, loadMore = {}, openThread = {}, returnToRoot = {},
            draftChanged = {}, publish = {}, beginEdit = {}, editDraftChanged = {},
            cancelEdit = {}, saveEdit = {}, softDelete = {},
            report = { reportedCommentId.set(it.id) }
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
                        onReportPost = { reportedPostId.set(it) },
                        postCommentStates = commentsState.value?.let { mapOf(post.id to it) } ?: emptyMap(),
                        canComment = true,
                        commentActionsForPost = { commentActions }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("report_public_post_${post.id}").performClick()
        composeTestRule.runOnIdle { assertThat(reportedPostId.get()).isEqualTo(post.id) }
        composeTestRule.onAllNodesWithTag("edit_public_post_${post.id}").assertCountEquals(0)
        composeTestRule.onNodeWithTag("public_post_comments_toggle_${post.id}").performScrollTo().assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("report_public_comment_${comment.id}").performScrollTo().assertIsDisplayed().performClick()
        composeTestRule.runOnIdle { assertThat(reportedCommentId.get()).isEqualTo(comment.id) }
    }

    @Test
    fun savedOwnPostDeleteButtonCallsProvidedAction() {
        val deletedPostId = AtomicReference<String?>(null)
        val editedPostId = AtomicReference<String?>(null)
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
                        onReportPost = {},
                        onEdit = { editedPostId.set(it.id) }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("edit_public_post_${post.id}").performClick()
        assertThat(editedPostId.get()).isEqualTo(post.id)
        composeTestRule.onNodeWithContentDescription("Borrar publicación pública").performClick()
        assertThat(deletedPostId.get()).isEqualTo(post.id)
    }

    @Test
    fun editDialogUpdatesDraftAndDisablesActionsWhileSaving() {
        val state = mutableStateOf(
            PublicPostEditState(postId = "public_post_${"d".repeat(32)}", originalText = "Original", draft = "Original")
        )
        val saves = AtomicInteger(0)
        val dismisses = AtomicInteger(0)

        composeTestRule.setContent {
            MyApplicationTheme {
                PublicPostEditDialog(
                    state = state.value,
                    onDraftChanged = { state.value = state.value.copy(draft = it, message = null) },
                    onDismiss = { dismisses.incrementAndGet() },
                    onSave = { saves.incrementAndGet() }
                )
            }
        }
        composeTestRule.onNodeWithTag("edit_public_post_field").performTextReplacement("Texto corregido")
        composeTestRule.runOnIdle { assertThat(state.value.draft).isEqualTo("Texto corregido") }
        composeTestRule.onNodeWithTag("save_public_post_edit").performClick()
        assertThat(saves.get()).isEqualTo(1)

        composeTestRule.runOnIdle { state.value = state.value.copy(isSaving = true) }
        composeTestRule.onNodeWithTag("save_public_post_edit").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("cancel_public_post_edit").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("cancel_public_post_edit").performClick()
        assertThat(dismisses.get()).isEqualTo(0)
    }
}
