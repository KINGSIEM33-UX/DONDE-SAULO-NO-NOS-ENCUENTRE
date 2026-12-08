package com.example.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.data.PublicSocialActivity
import com.example.data.PublicSocialActivityState
import com.example.data.PublicSocialActivityStatus
import com.example.data.PublicSocialActivityType
import com.example.ui.theme.MyApplicationTheme
import com.google.common.truth.Truth.assertThat
import com.google.firebase.Timestamp
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicSocialActivityUiTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun activityItemShowsUnreadStateAndOpensItsPublicPost() {
        val commentId = "public_comment_${"b".repeat(32)}"
        val postId = "public_post_${"a".repeat(32)}"
        val activity = PublicSocialActivity(
            id = PublicSocialActivity.activityId(PublicSocialActivityType.COMMENT, commentId),
            schemaVersion = PublicSocialActivity.SCHEMA_VERSION,
            targetId = "alice_123",
            actorId = "bob_456",
            actorName = "Bob",
            type = PublicSocialActivityType.COMMENT,
            postAuthorId = "alice_123",
            postId = postId,
            commentId = commentId,
            parentCommentId = "",
            createdAt = Timestamp(100, 0),
            readAt = null
        )
        val openedActivity = AtomicReference<PublicSocialActivity?>(null)

        composeTestRule.setContent {
            MyApplicationTheme {
                Column(Modifier.fillMaxSize()) {
                    PublicSocialActivityList(
                        state = PublicSocialActivityState(
                            status = PublicSocialActivityStatus.READY,
                            items = listOf(activity)
                        ),
                        onRetry = {},
                        onLoadMore = {},
                        onOpen = openedActivity::set
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("@Bob comentó tu publicación").assertIsDisplayed()
        composeTestRule.onNodeWithText("Nuevo").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_activity_item_${activity.id}")
            .assertIsDisplayed()
            .performClick()

        composeTestRule.runOnIdle {
            assertThat(openedActivity.get()).isEqualTo(activity)
        }
    }

    @Test
    fun followAndLikeItemsUsePrivateAwareCopyAndDistinctNavigationHints() {
        val postId = "public_post_${"a".repeat(32)}"
        val nonce = "d".repeat(32)
        val follow = PublicSocialActivity(
            id = PublicSocialActivity.interactionActivityId(PublicSocialActivityType.FOLLOW, nonce),
            schemaVersion = PublicSocialActivity.SCHEMA_VERSION,
            targetId = "alice_123",
            actorId = "bob_456",
            actorName = "Bob",
            type = PublicSocialActivityType.FOLLOW,
            postAuthorId = "alice_123",
            postId = "",
            commentId = "",
            parentCommentId = "",
            createdAt = Timestamp(100, 0),
            readAt = null
        )
        val privateFollow = follow.copy(
            id = PublicSocialActivity.interactionActivityId(PublicSocialActivityType.FOLLOW, "e".repeat(32)),
            actorId = "carol_789",
            actorName = PublicSocialActivity.PRIVATE_ACTOR_NAME
        )
        val like = follow.copy(
            id = PublicSocialActivity.interactionActivityId(PublicSocialActivityType.LIKE, "f".repeat(32)),
            actorName = "Eve",
            type = PublicSocialActivityType.LIKE,
            postId = postId
        )
        val openedActivity = AtomicReference<PublicSocialActivity?>(null)

        composeTestRule.setContent {
            MyApplicationTheme {
                Column(Modifier.fillMaxSize()) {
                    PublicSocialActivityList(
                        state = PublicSocialActivityState(
                            status = PublicSocialActivityStatus.READY,
                            items = listOf(follow, privateFollow, like)
                        ),
                        onRetry = {},
                        onLoadMore = {},
                        onOpen = openedActivity::set
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("@Bob ha empezado a seguirte").assertIsDisplayed()
        composeTestRule.onNodeWithText("Alguien ha empezado a seguirte").assertIsDisplayed()
        composeTestRule.onNodeWithText("@Eve ha indicado que le gusta tu publicación").assertIsDisplayed()
        composeTestRule.onNodeWithText("Toca para ver el perfil").assertIsDisplayed()
        composeTestRule.onNodeWithText("Identidad privada").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_activity_item_${like.id}").performClick()

        composeTestRule.runOnIdle {
            assertThat(openedActivity.get()).isEqualTo(like)
        }
    }

    @Test
    fun onlyCommentAndReplyActivitiesRequestAutomaticCommentsOpening() {
        val postId = "public_post_${"a".repeat(32)}"
        val rootCommentId = "public_comment_${"b".repeat(32)}"
        val replyId = "public_comment_${"c".repeat(32)}"
        val comment = PublicSocialActivity(
            id = PublicSocialActivity.activityId(PublicSocialActivityType.COMMENT, rootCommentId),
            schemaVersion = PublicSocialActivity.SCHEMA_VERSION,
            targetId = "alice_123",
            actorId = "bob_456",
            actorName = "Bob",
            type = PublicSocialActivityType.COMMENT,
            postAuthorId = "alice_123",
            postId = postId,
            commentId = rootCommentId,
            parentCommentId = "",
            createdAt = Timestamp(100, 0),
            readAt = null
        )
        val reply = comment.copy(
            id = PublicSocialActivity.activityId(PublicSocialActivityType.REPLY, replyId, rootCommentId),
            type = PublicSocialActivityType.REPLY,
            commentId = replyId,
            parentCommentId = rootCommentId
        )
        val like = comment.copy(
            id = PublicSocialActivity.interactionActivityId(PublicSocialActivityType.LIKE, "d".repeat(32)),
            type = PublicSocialActivityType.LIKE,
            commentId = "",
            parentCommentId = ""
        )
        val follow = comment.copy(
            id = PublicSocialActivity.interactionActivityId(PublicSocialActivityType.FOLLOW, "e".repeat(32)),
            type = PublicSocialActivityType.FOLLOW,
            postId = "",
            commentId = "",
            parentCommentId = ""
        )

        assertThat(shouldAutoOpenPublicPostComments(comment)).isTrue()
        assertThat(shouldAutoOpenPublicPostComments(reply)).isTrue()
        assertThat(shouldAutoOpenPublicPostComments(like)).isFalse()
        assertThat(shouldAutoOpenPublicPostComments(follow)).isFalse()
    }

    @Test
    fun activityLoadMoreButtonShowsDisabledProgressState() {
        composeTestRule.setContent {
            MyApplicationTheme {
                Column(Modifier.fillMaxSize()) {
                    PublicSocialActivityList(
                        state = PublicSocialActivityState(
                            status = PublicSocialActivityStatus.READY,
                            hasMore = true,
                            isLoadingMore = true
                        ),
                        onRetry = {},
                        onLoadMore = {},
                        onOpen = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Cargando actividad…").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_activity_load_more")
            .assertIsDisplayed()
            .assertIsNotEnabled()
    }

    @Test
    fun activityLoadMoreButtonInvokesItsCallback() {
        val calls = AtomicInteger(0)
        composeTestRule.setContent {
            MyApplicationTheme {
                Column(Modifier.fillMaxSize()) {
                    PublicSocialActivityList(
                        state = PublicSocialActivityState(
                            status = PublicSocialActivityStatus.READY,
                            hasMore = true
                        ),
                        onRetry = {},
                        onLoadMore = { calls.incrementAndGet() },
                        onOpen = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("public_activity_load_more").performClick()
        composeTestRule.runOnIdle { assertThat(calls.get()).isEqualTo(1) }
    }
}
