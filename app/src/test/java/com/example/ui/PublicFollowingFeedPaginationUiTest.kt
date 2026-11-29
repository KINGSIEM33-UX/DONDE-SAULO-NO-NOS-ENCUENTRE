package com.example.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.example.ui.theme.MyApplicationTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicFollowingFeedPaginationUiTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun controlsInvokeActionsAndHideWhenNoPageOrNewSnapshotExists() {
        val hasMore = mutableStateOf(true)
        val hasNewer = mutableStateOf(true)
        val loadMoreCalls = AtomicInteger()
        val refreshCalls = AtomicInteger()

        composeTestRule.setContent {
            MyApplicationTheme {
                Column {
                    NewerPublicFollowingPostsButton(hasNewer.value) { refreshCalls.incrementAndGet() }
                    LoadMorePublicFollowingPostsButton(hasMore.value) { loadMoreCalls.incrementAndGet() }
                }
            }
        }

        composeTestRule.onNodeWithTag("public_following_refresh_newer").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("public_following_load_more").assertIsDisplayed().performClick()
        assertThat(refreshCalls.get()).isEqualTo(1)
        assertThat(loadMoreCalls.get()).isEqualTo(1)

        composeTestRule.runOnIdle {
            hasMore.value = false
            hasNewer.value = false
        }
        composeTestRule.onAllNodesWithTag("public_following_refresh_newer").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("public_following_load_more").assertCountEquals(0)
    }
}
