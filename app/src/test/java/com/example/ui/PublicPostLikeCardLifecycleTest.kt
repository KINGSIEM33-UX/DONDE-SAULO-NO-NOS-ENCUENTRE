package com.example.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.PublicPost
import com.example.data.PublicStoryShare
import com.example.data.PublicStorySharesState
import com.example.data.PublicStorySharesStatus
import com.example.ui.theme.MyApplicationTheme
import com.google.common.truth.Truth.assertThat
import com.google.firebase.Timestamp
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicPostLikeCardLifecycleTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun retainedCardReloadsLikeStateOnlyWhenStateBecomesMissing() {
        val loads = AtomicInteger(0)
        val likeState = mutableStateOf<PublicPostLikeState?>(null)
        val post = PublicPost(
            id = "public_post_${"a".repeat(32)}",
            authorId = "author_123",
            authorName = "Autora",
            text = "Publicación de prueba"
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                PublicPostCard(
                    post = post,
                    isOwnPost = false,
                    isDeleting = false,
                    likeState = likeState.value,
                    accountKey = "account_123",
                    onLoadLike = { loads.incrementAndGet() },
                    onToggleLike = {},
                    onDelete = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        assertThat(loads.get()).isEqualTo(1)

        composeTestRule.runOnIdle {
            likeState.value = PublicPostLikeState(status = PublicPostLikeStatus.LOADING)
        }
        composeTestRule.waitForIdle()
        composeTestRule.runOnIdle { likeState.value = PublicPostLikeState(status = PublicPostLikeStatus.READY) }
        composeTestRule.waitForIdle()
        assertThat(loads.get()).isEqualTo(1)

        composeTestRule.runOnIdle { likeState.value = null }
        composeTestRule.waitForIdle()
        assertThat(loads.get()).isEqualTo(2)
    }

    @Test
    fun storyActionIsOnlyShownForOwnPosts() {
        val ownPost = PublicPost(
            id = "public_post_${"b".repeat(32)}",
            authorId = "viewer_123",
            authorName = "Viewer",
            text = "Mi publicación"
        )
        val otherPost = PublicPost(
            id = "public_post_${"c".repeat(32)}",
            authorId = "author_123",
            authorName = "Autora",
            text = "Publicación ajena"
        )
        val clicks = AtomicInteger(0)

        composeTestRule.setContent {
            MyApplicationTheme {
                Column {
                    PublicPostCard(
                        post = ownPost,
                        isOwnPost = true,
                        isDeleting = false,
                        likeState = PublicPostLikeState(status = PublicPostLikeStatus.READY),
                        accountKey = "viewer_123",
                        onLoadLike = {},
                        onToggleLike = {},
                        onDelete = {},
                        onShareAsStory = { clicks.incrementAndGet() }
                    )
                    PublicPostCard(
                        post = otherPost,
                        isOwnPost = false,
                        isDeleting = false,
                        likeState = PublicPostLikeState(status = PublicPostLikeStatus.READY),
                        accountKey = "viewer_123",
                        onLoadLike = {},
                        onToggleLike = {},
                        onDelete = {},
                        onShareAsStory = { clicks.incrementAndGet() }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("share_public_story_${ownPost.id}").assertIsDisplayed().performClick()
        assertThat(composeTestRule.onAllNodesWithTag("share_public_story_${otherPost.id}").fetchSemanticsNodes())
            .isEmpty()
        assertThat(clicks.get()).isEqualTo(1)
    }

    @Test
    fun storyRailOpensTheLinkedPostAndOnlyOffersRemovalForOwnStory() {
        val now = System.currentTimeMillis()
        val ownStory = story("viewer_123", "viewer", "public_post_${"d".repeat(32)}", now)
        val followedStory = story("author_123", "author", "public_post_${"e".repeat(32)}", now)
        val openedPostIds = mutableListOf<String>()
        val removals = AtomicInteger(0)

        composeTestRule.setContent {
            MyApplicationTheme {
                PublicStoryRail(
                    state = PublicStorySharesState(
                        status = PublicStorySharesStatus.READY,
                        shares = listOf(ownStory, followedStory)
                    ),
                    currentUid = "viewer_123",
                    currentUserName = "Viewer",
                    currentAvatarUrl = "",
                    onOpenStory = { openedPostIds += it.postId },
                    onRemoveOwnStory = { removals.incrementAndGet() },
                    onRetry = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("public_story_author_123").assertIsDisplayed().performClick()
        assertThat(openedPostIds).containsExactly(followedStory.postId)
        composeTestRule.onNodeWithTag("remove_public_story").assertIsDisplayed().performClick()
        assertThat(removals.get()).isEqualTo(1)
    }

    private fun story(authorId: String, name: String, postId: String, now: Long): PublicStoryShare {
        val createdAt = Timestamp(java.util.Date(now - 60_000L))
        return PublicStoryShare(
            id = authorId,
            authorId = authorId,
            authorName = name,
            postId = postId,
            createdAt = createdAt
        )
    }
}
