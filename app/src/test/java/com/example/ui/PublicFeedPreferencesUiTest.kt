package com.example.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.FollowingEntry
import com.example.data.PublicFeedPreferencesState
import com.example.data.PublicFeedPreferencesStatus
import com.example.data.PublicProfile
import com.example.ui.theme.MyApplicationTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicFeedPreferencesUiTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun followedProfileCanMuteAndOwnerCanUnmuteFollowedOrUnfollowedAccounts() {
        val profile = PublicProfile(
            id = "author_one",
            userId = "author_one",
            username = "alex",
            usernameLower = "alex",
            discoverable = true
        )
        val muteCalls = mutableListOf<Triple<String, String, Boolean>>()
        val unmuteCalls = mutableListOf<Pair<String, String>>()
        val state = PublicFeedPreferencesState(
            status = PublicFeedPreferencesStatus.READY,
            mutedAuthorIds = setOf("author_one", "retired_author")
        )
        val following = listOf(
            FollowingEntry(
                id = "author_one",
                followerId = "viewer",
                followedId = "author_one",
                followedUsername = "alex",
                followedAvatarUrl = ""
            )
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                Column {
                    PublicProfileDetailHeader(
                        profile = profile,
                        fallbackPost = null,
                        isOwnProfile = false,
                        isFollowing = true,
                        isBusy = false,
                        isMuted = false,
                        isMuteBusy = false,
                        isMuteEnabled = true,
                        notice = null,
                        actionMessage = null,
                        onFollowChanged = { _, _ -> },
                        onMuteChanged = { id, name, mute -> muteCalls += Triple(id, name, mute) }
                    )
                    MutedPublicAccountsSection(following, state) { id, name ->
                        unmuteCalls += id to name
                    }
                }
            }
        }

        composeTestRule.onNodeWithTag("public_profile_detail_mute").assertIsDisplayed().performClick()
        assertThat(muteCalls).containsExactly(Triple("author_one", "alex", true))

        composeTestRule.onNodeWithTag("public_muted_accounts_manage").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("public_muted_author_author_one").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("public_muted_author_retired_author").assertIsDisplayed().performClick()
        composeTestRule.onAllNodesWithText("@alex").assertCountEquals(2)
        composeTestRule.onNodeWithText("ID: retired_author").assertIsDisplayed()
        assertThat(unmuteCalls).containsExactly(
            "author_one" to "alex",
            "retired_author" to "Cuenta no seguida"
        ).inOrder()
    }

    @Test
    fun unfollowedUnmutedProfileHasNoMuteControlAndLoadingPreferencesDisableManager() {
        val profile = PublicProfile(
            id = "author_two",
            userId = "author_two",
            username = "maria",
            usernameLower = "maria",
            discoverable = true
        )
        composeTestRule.setContent {
            MyApplicationTheme {
                Column {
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
                        onMuteChanged = { _, _, _ -> }
                    )
                    MutedPublicAccountsSection(
                        following = emptyList(),
                        state = PublicFeedPreferencesState(status = PublicFeedPreferencesStatus.LOADING),
                        onUnmute = { _, _ -> }
                    )
                }
            }
        }
        composeTestRule.onAllNodesWithTag("public_profile_detail_mute").assertCountEquals(0)
        composeTestRule.onNodeWithTag("public_muted_accounts_manage").assertIsNotEnabled()
    }
}
