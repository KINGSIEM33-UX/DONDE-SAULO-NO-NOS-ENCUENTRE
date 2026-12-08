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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicSocialActivityBulkReadUiTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun markLoadedActivityButtonShowsCountAndInvokesItsCallback() {
        val calls = AtomicInteger(0)
        composeTestRule.setContent {
            MyApplicationTheme {
                Column(Modifier.fillMaxSize()) {
                    PublicSocialActivityList(
                        state = PublicSocialActivityState(
                            status = PublicSocialActivityStatus.READY,
                            items = listOf(unreadCommentActivity())
                        ),
                        onRetry = {},
                        onLoadMore = {},
                        onMarkLoadedRead = { calls.incrementAndGet() },
                        onOpen = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Marcar actividad cargada como leída (1)")
            .assertIsDisplayed()
            .performClick()
        composeTestRule.runOnIdle { assertThat(calls.get()).isEqualTo(1) }
    }

    @Test
    fun markLoadedActivityButtonShowsProgressAndDisablesDuringTheOperation() {
        val activity = unreadCommentActivity()
        composeTestRule.setContent {
            MyApplicationTheme {
                Column(Modifier.fillMaxSize()) {
                    PublicSocialActivityList(
                        state = PublicSocialActivityState(
                            status = PublicSocialActivityStatus.READY,
                            items = listOf(activity),
                            isMarkingLoadedRead = true,
                            busyIds = setOf(activity.id)
                        ),
                        onRetry = {},
                        onLoadMore = {},
                        onMarkLoadedRead = {},
                        onOpen = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Marcando actividad cargada…").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_activity_mark_loaded_read")
            .assertIsDisplayed()
            .assertIsNotEnabled()
    }

    private fun unreadCommentActivity(): PublicSocialActivity {
        val commentId = "public_comment_${"b".repeat(32)}"
        return PublicSocialActivity(
            id = PublicSocialActivity.activityId(PublicSocialActivityType.COMMENT, commentId),
            schemaVersion = PublicSocialActivity.SCHEMA_VERSION,
            targetId = "alice_123",
            actorId = "bob_456",
            actorName = "Bob",
            type = PublicSocialActivityType.COMMENT,
            postAuthorId = "alice_123",
            postId = "public_post_${"a".repeat(32)}",
            commentId = commentId,
            parentCommentId = "",
            createdAt = Timestamp(100, 0),
            readAt = null
        )
    }
}
