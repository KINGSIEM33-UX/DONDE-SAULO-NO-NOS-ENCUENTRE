package com.example.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.data.PublicPost
import com.example.data.PublicPostComment
import com.example.data.PublicPostCommentsState
import com.example.data.PublicPostCommentsStatus
import com.example.ui.theme.MyApplicationTheme
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.atomic.AtomicReference
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicPostCommentsUiTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val post = PublicPost(
        id = "public_post_${"a".repeat(32)}",
        authorId = "alice_123",
        authorName = "Alice",
        text = "Publicación de prueba"
    )

    private fun comment(authorId: String = "alice_123") = PublicPostComment(
        id = "public_comment_${"b".repeat(32)}",
        postId = post.id,
        authorId = authorId,
        authorName = if (authorId == "alice_123") "Alice" else "Bob",
        text = "Comentario visible"
    )

    @Test
    fun collapsedPanelOpensAndShowsCommentComposerWithLimit() {
        val state = mutableStateOf<PublicPostCommentsState?>(null)
        val actions = PublicPostCommentActions(
            toggle = {
                state.value = PublicPostCommentsState(
                    status = PublicPostCommentsStatus.READY,
                    comments = listOf(comment())
                )
            },
            retry = {},
            loadMore = {},
            openThread = {},
            returnToRoot = {},
            draftChanged = {},
            publish = {},
            beginEdit = {},
            editDraftChanged = {},
            cancelEdit = {},
            saveEdit = {},
            softDelete = {}
        )
        composeTestRule.setContent {
            MyApplicationTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    PublicPostCard(
                        post = post,
                        isOwnPost = false,
                        isDeleting = false,
                        likeState = PublicPostLikeState(PublicPostLikeStatus.READY),
                        accountKey = "alice_123",
                        onLoadLike = {},
                        onToggleLike = {},
                        onDelete = {},
                        commentsState = state.value,
                        currentUid = "alice_123",
                        canComment = true,
                        commentActions = actions
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("public_post_comments_toggle_${post.id}").performClick()
        composeTestRule.onNodeWithText("Comentario visible").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_post_comment_composer_${post.id}").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("0/1000").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_post_comment_publish_${post.id}").assertIsNotEnabled()
    }

    @Test
    fun removingOwnCommentRequiresConfirmationAndCallsActionOnlyAfterConfirm() {
        val removedId = AtomicReference<String?>(null)
        val comment = comment()
        val state = PublicPostCommentsState(
            status = PublicPostCommentsStatus.READY,
            comments = listOf(comment)
        )
        val actions = PublicPostCommentActions(
            toggle = {},
            retry = {},
            loadMore = {},
            openThread = {},
            returnToRoot = {},
            draftChanged = {},
            publish = {},
            beginEdit = {},
            editDraftChanged = {},
            cancelEdit = {},
            saveEdit = {},
            softDelete = { removedId.set(it) }
        )
        composeTestRule.setContent {
            MyApplicationTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    PublicPostCard(
                        post = post,
                        isOwnPost = false,
                        isDeleting = false,
                        likeState = PublicPostLikeState(PublicPostLikeStatus.READY),
                        accountKey = "alice_123",
                        onLoadLike = {},
                        onToggleLike = {},
                        onDelete = {},
                        commentsState = state,
                        currentUid = "alice_123",
                        canComment = true,
                        commentActions = actions
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Retirar").performScrollTo().performClick()
        composeTestRule.onNodeWithText("¿Retirar comentario?").assertIsDisplayed()
        composeTestRule.runOnIdle { assertThat(removedId.get()).isNull() }
        composeTestRule.onNodeWithText("Cancelar").performClick()
        composeTestRule.runOnIdle { assertThat(removedId.get()).isNull() }

        composeTestRule.onNodeWithText("Retirar").performScrollTo().performClick()
        composeTestRule.onNodeWithText("¿Retirar comentario?").assertIsDisplayed()
        composeTestRule.onNodeWithTag("confirm_public_post_comment_delete").performClick()
        composeTestRule.runOnIdle { assertThat(removedId.get()).isEqualTo(comment.id) }
    }

    @Test
    fun emptyCommentsExplainHowToEnablePublicProfileBeforePosting() {
        val state = PublicPostCommentsState(status = PublicPostCommentsStatus.READY)
        val actions = PublicPostCommentActions(
            toggle = {},
            retry = {},
            loadMore = {},
            openThread = {},
            returnToRoot = {},
            draftChanged = {},
            publish = {},
            beginEdit = {},
            editDraftChanged = {},
            cancelEdit = {},
            saveEdit = {},
            softDelete = {}
        )
        composeTestRule.setContent {
            MyApplicationTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    PublicPostCard(
                        post = post,
                        isOwnPost = false,
                        isDeleting = false,
                        likeState = PublicPostLikeState(PublicPostLikeStatus.READY),
                        accountKey = "viewer_123",
                        onLoadLike = {},
                        onToggleLike = {},
                        onDelete = {},
                        commentsState = state,
                        currentUid = "viewer_123",
                        canComment = false,
                        commentActions = actions
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Todavía no hay comentarios.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Activa tu perfil público desde Inicio para publicar comentarios.")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun postAuthorCanConfirmRemovalOfForeignCommentButDoesNotEditIt() {
        val removedByPostAuthor = AtomicReference<String?>(null)
        val foreignComment = comment(authorId = "bob_456")
        val isPostOwner = mutableStateOf(true)
        val viewerAccountKey = mutableStateOf("alice_123")
        val viewerUid = mutableStateOf("alice_123")
        val actions = PublicPostCommentActions(
            toggle = {},
            retry = {},
            loadMore = {},
            openThread = {},
            returnToRoot = {},
            draftChanged = {},
            publish = {},
            beginEdit = {},
            editDraftChanged = {},
            cancelEdit = {},
            saveEdit = {},
            softDelete = {},
            removeAsPostAuthor = { removedByPostAuthor.set(it) }
        )
        composeTestRule.setContent {
            MyApplicationTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    PublicPostCard(
                        post = post,
                        isOwnPost = isPostOwner.value,
                        isDeleting = false,
                        likeState = PublicPostLikeState(PublicPostLikeStatus.READY),
                        accountKey = viewerAccountKey.value,
                        onLoadLike = {},
                        onToggleLike = {},
                        onDelete = {},
                        commentsState = PublicPostCommentsState(
                            status = PublicPostCommentsStatus.READY,
                            comments = listOf(foreignComment)
                        ),
                        currentUid = viewerUid.value,
                        canComment = true,
                        commentActions = actions
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("moderate_public_post_comment_${foreignComment.id}")
            .performScrollTo().assertIsDisplayed().performClick()
        composeTestRule.onNodeWithText("¿Retirar comentario de tu publicación?").assertIsDisplayed()
        composeTestRule.runOnIdle { assertThat(removedByPostAuthor.get()).isNull() }
        composeTestRule.onNodeWithText("Cancelar").performClick()
        composeTestRule.runOnIdle { assertThat(removedByPostAuthor.get()).isNull() }

        composeTestRule.onNodeWithTag("moderate_public_post_comment_${foreignComment.id}")
            .performScrollTo().performClick()
        composeTestRule.onNodeWithTag("confirm_public_post_comment_delete").performClick()
        composeTestRule.runOnIdle { assertThat(removedByPostAuthor.get()).isEqualTo(foreignComment.id) }
        composeTestRule.onAllNodesWithText("Editar").assertCountEquals(0)
        composeTestRule.runOnIdle {
            isPostOwner.value = false
            viewerAccountKey.value = "viewer_123"
            viewerUid.value = "viewer_123"
        }
        composeTestRule.onAllNodesWithTag("moderate_public_post_comment_${foreignComment.id}")
            .assertCountEquals(0)
    }

    @Test
    fun removedCommentShowsPostAuthorAttributionWithoutRestoringItsText() {
        val removed = comment(authorId = "bob_456").copy(
            text = "",
            isDeleted = true,
            removedBy = post.authorId
        )
        val actions = PublicPostCommentActions(
            toggle = {},
            retry = {},
            loadMore = {},
            openThread = {},
            returnToRoot = {},
            draftChanged = {},
            publish = {},
            beginEdit = {},
            editDraftChanged = {},
            cancelEdit = {},
            saveEdit = {},
            softDelete = {}
        )
        composeTestRule.setContent {
            MyApplicationTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    PublicPostCard(
                        post = post,
                        isOwnPost = false,
                        isDeleting = false,
                        likeState = PublicPostLikeState(PublicPostLikeStatus.READY),
                        accountKey = "viewer_123",
                        onLoadLike = {},
                        onToggleLike = {},
                        onDelete = {},
                        commentsState = PublicPostCommentsState(
                            status = PublicPostCommentsStatus.READY,
                            comments = listOf(removed)
                        ),
                        currentUid = "viewer_123",
                        canComment = true,
                        commentActions = actions
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Comentario retirado por quien publicó").performScrollTo().assertIsDisplayed()
    }
}
