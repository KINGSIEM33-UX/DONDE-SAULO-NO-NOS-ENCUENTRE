package com.example.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.data.PublicAccountReportState
import com.example.data.PublicAccountReportTarget
import com.example.data.PublicContentReportReason
import com.example.data.PublicContentReportState
import com.example.data.PublicContentReportTarget
import com.example.data.PublicPost
import com.example.data.PublicPostComment
import com.example.data.PublicPostCommentsState
import com.example.data.PublicPostCommentsStatus
import com.example.data.PublicProfile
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
class PublicContentReportUiTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val postId = "public_post_${"a".repeat(32)}"
    private val commentId = "public_comment_${"b".repeat(32)}"
    private val post = PublicPost(
        id = postId,
        authorId = "bob_123",
        authorName = "Bob",
        text = "Publicación visible"
    )

    private fun actions(report: (PublicPostComment) -> Unit = {}) = PublicPostCommentActions(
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
        report = report
    )

    @Test
    fun foreignPostShowsReportActionAndInvokesCallback() {
        val reportedPostId = AtomicReference<String?>(null)
        composeTestRule.setContent {
            MyApplicationTheme {
                PublicPostCard(
                    post = post,
                    isOwnPost = false,
                    isDeleting = false,
                    likeState = PublicPostLikeState(PublicPostLikeStatus.READY),
                    accountKey = "alice_123",
                    onLoadLike = {},
                    onToggleLike = {},
                    onDelete = {},
                    onReportPost = { reportedPostId.set(post.id) },
                    currentUid = "alice_123",
                    commentsState = PublicPostCommentsState(status = PublicPostCommentsStatus.READY),
                    commentActions = actions()
                )
            }
        }

        composeTestRule.onNodeWithTag("report_public_post_$postId").assertIsDisplayed().performClick()
        composeTestRule.runOnIdle { assertThat(reportedPostId.get()).isEqualTo(postId) }
    }

    @Test
    fun foreignLoadedProfileShowsAccountReportAction() {
        val profile = PublicProfile(
            id = "bob_123",
            userId = "bob_123",
            username = "Bob",
            usernameLower = "bob",
            discoverable = true
        )
        val reportedAccountId = AtomicReference<String?>(null)
        composeTestRule.setContent {
            MyApplicationTheme {
                PublicProfileDetailHeader(
                    profile = profile,
                    fallbackPost = null,
                    isOwnProfile = false,
                    isFollowing = false,
                    isBusy = false,
                    isMuted = false,
                    isMuteBusy = false,
                    isMuteEnabled = true,
                    notice = null,
                    actionMessage = null,
                    onFollowChanged = { _, _ -> },
                    onMuteChanged = { _, _, _ -> },
                    onReportAccount = { reportedAccountId.set(profile.userId) }
                )
            }
        }

        composeTestRule.onNodeWithTag("public_profile_detail_report_account").assertIsDisplayed().performClick()
        composeTestRule.runOnIdle { assertThat(reportedAccountId.get()).isEqualTo("bob_123") }
    }

    @Test
    fun ownProfileDoesNotShowAccountReportAction() {
        val profile = PublicProfile(
            id = "alice_123",
            userId = "alice_123",
            username = "Alice",
            usernameLower = "alice",
            discoverable = true
        )
        composeTestRule.setContent {
            MyApplicationTheme {
                PublicProfileDetailHeader(
                    profile = profile,
                    fallbackPost = null,
                    isOwnProfile = true,
                    isFollowing = false,
                    isBusy = false,
                    isMuted = false,
                    isMuteBusy = false,
                    isMuteEnabled = true,
                    notice = null,
                    actionMessage = null,
                    onFollowChanged = { _, _ -> },
                    onMuteChanged = { _, _, _ -> },
                    onReportAccount = {}
                )
            }
        }

        composeTestRule.onAllNodesWithTag("public_profile_detail_report_account").assertCountEquals(0)
    }

    @Test
    fun ownPostsAndRemovedCommentsDoNotShowReportActions() {
        val removedComment = PublicPostComment(
            id = commentId,
            postId = postId,
            authorId = "bob_123",
            authorName = "Bob",
            text = "",
            isDeleted = true
        )
        composeTestRule.setContent {
            MyApplicationTheme {
                PublicPostCard(
                    post = post.copy(authorId = "alice_123"),
                    isOwnPost = true,
                    isDeleting = false,
                    likeState = PublicPostLikeState(PublicPostLikeStatus.READY),
                    accountKey = "alice_123",
                    onLoadLike = {},
                    onToggleLike = {},
                    onDelete = {},
                    onReportPost = {},
                    currentUid = "alice_123",
                    commentsState = PublicPostCommentsState(
                        status = PublicPostCommentsStatus.READY,
                        comments = listOf(removedComment)
                    ),
                    commentActions = actions()
                )
            }
        }

        composeTestRule.onAllNodesWithTag("report_public_post_$postId").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("report_public_comment_$commentId").assertCountEquals(0)
    }

    @Test
    fun reasonIsRequiredAndDialogExplainsReportsAreNotReviewedAutomatically() {
        val dialogState = mutableStateOf(
            PublicContentReportState(target = PublicContentReportTarget.post(postId))
        )
        val submitted = AtomicReference(false)
        composeTestRule.setContent {
            MyApplicationTheme {
                PublicContentReportDialog(
                    state = dialogState.value,
                    onReasonSelected = { reason -> dialogState.value = dialogState.value.copy(reason = reason) },
                    onDismiss = {},
                    onSubmit = { submitted.set(true) }
                )
            }
        }

        composeTestRule.onAllNodesWithText("El reporte se guarda en tu cuenta, pero todavía no hay revisión automática.")
            .assertCountEquals(1)
        composeTestRule.onNodeWithTag("submit_public_content_report").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("public_content_report_reason_${PublicContentReportReason.SPAM.name}")
            .performClick()
        composeTestRule.onNodeWithTag("submit_public_content_report").performClick()
        composeTestRule.runOnIdle { assertThat(submitted.get()).isTrue() }
    }

    @Test
    fun accountReportRequiresReasonAndExplainsPrivateStorageWithoutAutomaticReview() {
        val dialogState = mutableStateOf(
            PublicAccountReportState(target = PublicAccountReportTarget("bob_123"))
        )
        val submitted = AtomicReference(false)
        composeTestRule.setContent {
            MyApplicationTheme {
                PublicAccountReportDialog(
                    state = dialogState.value,
                    onReasonSelected = { reason -> dialogState.value = dialogState.value.copy(reason = reason) },
                    onDismiss = {},
                    onSubmit = { submitted.set(true) }
                )
            }
        }

        composeTestRule.onAllNodesWithText("El reporte se guarda de forma privada, pero todavía no hay revisión automática.")
            .assertCountEquals(1)
        composeTestRule.onNodeWithTag("submit_public_account_report").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("public_account_report_reason_${PublicContentReportReason.HATE.name}")
            .performClick()
        composeTestRule.onNodeWithTag("submit_public_account_report").performClick()
        composeTestRule.runOnIdle { assertThat(submitted.get()).isTrue() }
    }
}
