package com.example.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.data.FollowingEntry
import com.example.data.PublicAccountBlocksState
import com.example.data.PublicAccountBlocksStatus
import com.example.data.PublicFeedPreferencesState
import com.example.data.PublicFeedPreferencesStatus
import com.example.ui.theme.MyApplicationTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicFollowingAccountsUiTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val readyPreferences = PublicFeedPreferencesState(status = PublicFeedPreferencesStatus.READY)
    private val readyBlocks = PublicAccountBlocksState(status = PublicAccountBlocksStatus.READY)

    private fun entry(id: String, name: String) = FollowingEntry(
        id = id,
        followerId = "viewer",
        followedId = id,
        followedUsername = name,
        followedAvatarUrl = "https://stale.example/$id.png"
    )

    @Test
    fun readyManagerDisclosesPrivateSnapshotsAndWiresOpenAndUnfollow() {
        val opened = mutableListOf<String>()
        val unfollowed = mutableListOf<FollowingEntry>()
        val followed = entry("alex_1", "alex")
        composeTestRule.setContent {
            MyApplicationTheme {
                Column {
                    FollowingAccountsManager(
                        following = listOf(followed),
                        searchMessage = null,
                        searchBusyUserIds = emptySet(),
                        feedPreferences = readyPreferences,
                        accountBlocks = readyBlocks,
                        onOpenProfile = { opened += it },
                        onUnfollow = { unfollowed += it },
                        onRetry = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("public_following_private_scope").assertIsDisplayed()
        composeTestRule.onNodeWithText("Nombre guardado al seguir · puede estar desactualizado").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_following_account_alex_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_following_unfollow_alex_1").performClick()
        assertThat(unfollowed).containsExactly(followed)
        composeTestRule.onNodeWithText("@alex").performClick()
        assertThat(opened).containsExactly("alex_1")
    }

    @Test
    fun busyAccountDisablesUnfollowButton() {
        composeTestRule.setContent {
            MyApplicationTheme {
                Column {
                    FollowingAccountsManager(
                        following = listOf(entry("alex_1", "alex")),
                        searchMessage = "Actualizando seguimiento…",
                        searchBusyUserIds = setOf("alex_1"),
                        feedPreferences = readyPreferences,
                        accountBlocks = readyBlocks,
                        onOpenProfile = {},
                        onUnfollow = {},
                        onRetry = {}
                    )
                }
            }
        }
        composeTestRule.onNodeWithTag("public_following_feedback").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_following_unfollow_alex_1").assertIsNotEnabled()
    }

    @Test
    fun loadingNeverClaimsEmpty() {
        composeTestRule.setContent {
            MyApplicationTheme {
                Column {
                    FollowingAccountsManager(
                        following = emptyList(),
                        searchMessage = null,
                        searchBusyUserIds = emptySet(),
                        feedPreferences = PublicFeedPreferencesState(status = PublicFeedPreferencesStatus.LOADING),
                        accountBlocks = readyBlocks,
                        onOpenProfile = {},
                        onUnfollow = {},
                        onRetry = {}
                    )
                }
            }
        }
        composeTestRule.onNodeWithTag("public_following_loading").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("public_following_empty").assertCountEquals(0)
    }

    @Test
    fun errorNeverClaimsEmptyAndExposesRetry() {
        var retries = 0
        composeTestRule.setContent {
            MyApplicationTheme {
                Column {
                    FollowingAccountsManager(
                        following = emptyList(),
                        searchMessage = null,
                        searchBusyUserIds = emptySet(),
                        feedPreferences = PublicFeedPreferencesState(
                            status = PublicFeedPreferencesStatus.ERROR,
                            message = "Preferencias no disponibles"
                        ),
                        accountBlocks = readyBlocks,
                        onOpenProfile = {},
                        onUnfollow = {},
                        onRetry = { retries++ }
                    )
                }
            }
        }
        composeTestRule.onNodeWithTag("public_following_error").assertIsDisplayed()
        composeTestRule.onNodeWithText("Preferencias no disponibles").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_following_retry").performClick()
        assertThat(retries).isEqualTo(1)
    }

    @Test
    fun emptyReadyListAndBlockedAccountsAreHandledSeparately() {
        composeTestRule.setContent {
            MyApplicationTheme {
                Column {
                    FollowingAccountsManager(
                        following = listOf(entry("blocked_1", "blocked")),
                        searchMessage = null,
                        searchBusyUserIds = emptySet(),
                        feedPreferences = readyPreferences,
                        accountBlocks = PublicAccountBlocksState(
                            status = PublicAccountBlocksStatus.READY,
                            blocks = listOf(
                                com.example.data.PublicAccountBlock(
                                    blockerId = "viewer",
                                    blockedUserId = "blocked_1",
                                    blockedUsername = "blocked",
                                    blockedAvatarUrl = "",
                                    createdAt = null
                                )
                            )
                        ),
                        onOpenProfile = {},
                        onUnfollow = {},
                        onRetry = {}
                    )
                }
            }
        }
        composeTestRule.onNodeWithTag("public_following_empty").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("public_following_account_blocked_1").assertCountEquals(0)
    }
}
