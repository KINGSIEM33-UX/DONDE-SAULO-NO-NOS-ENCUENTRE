package com.example.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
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
}
