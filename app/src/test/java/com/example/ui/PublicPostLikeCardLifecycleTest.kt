package com.example.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.PublicPost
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
}
