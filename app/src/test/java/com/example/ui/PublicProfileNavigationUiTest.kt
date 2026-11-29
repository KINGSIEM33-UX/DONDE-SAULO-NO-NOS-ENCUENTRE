package com.example.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.example.data.PublicPost
import com.example.data.PublicProfile
import com.example.ui.theme.MyApplicationTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicProfileNavigationUiTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun discoveryAndPostAuthorOpenTheSameProfile() {
        val openedUserId = AtomicReference<String?>(null)
        val profile = PublicProfile(
            id = "author_123",
            userId = "author_123",
            username = "alex",
            usernameLower = "alex",
            bio = "Bio pública",
            discoverable = true
        )
        val post = PublicPost(
            id = "public_post_${"a".repeat(32)}",
            authorId = profile.userId,
            authorName = profile.username,
            text = "Una publicación pública"
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                Column(Modifier.fillMaxSize()) {
                    PublicProfileCard(
                        profile = profile,
                        isFollowing = false,
                        isBusy = false,
                        onFollowChanged = {},
                        onOpenProfile = { openedUserId.set(profile.userId) }
                    )
                    PublicPostCard(
                        post = post,
                        isOwnPost = false,
                        isDeleting = false,
                        likeState = PublicPostLikeState(PublicPostLikeStatus.READY),
                        accountKey = "viewer_123",
                        onLoadLike = {},
                        onToggleLike = {},
                        onDelete = {},
                        onOpenProfile = { openedUserId.set(it) }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("public_profile_open_${profile.userId}").performClick()
        assertThat(openedUserId.get()).isEqualTo(profile.userId)

        composeTestRule.onNodeWithTag("public_post_author_${post.id}").performClick()
        assertThat(openedUserId.get()).isEqualTo(profile.userId)
    }
}
