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
import com.example.data.PublicAccountBlock
import com.example.data.PublicAccountBlocksState
import com.example.data.PublicAccountBlocksStatus
import com.example.data.FollowingEntry
import com.example.data.PublicFeedPreferencesState
import com.example.data.PublicFeedPreferencesStatus
import com.example.data.PublicProfile
import com.example.ui.theme.MyApplicationTheme
import com.google.common.truth.Truth.assertThat
import com.google.firebase.Timestamp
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

    @Test
    fun blockActionRequiresConfirmationAndExplainsItsEffects() {
        val profile = PublicProfile(
            id = "author_two",
            userId = "author_two",
            username = "maria",
            usernameLower = "maria",
            discoverable = true
        )
        val blockCalls = mutableListOf<List<Any>>()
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
                    isBlockEnabled = true,
                    onBlockChanged = { id, name, avatar, blocked -> blockCalls += listOf(id, name, avatar, blocked) }
                )
            }
        }

        composeTestRule.onNodeWithTag("public_profile_detail_block").performClick()
        composeTestRule.onNodeWithText("¿Bloquear a @maria?").assertIsDisplayed()
        composeTestRule.onNodeWithText("La lista de bloqueos solo la ves tú; no se enviará un aviso.", substring = true).assertIsDisplayed()
        assertThat(blockCalls).isEmpty()
        composeTestRule.onNodeWithTag("public_profile_detail_block_confirm").performClick()
        assertThat(blockCalls).containsExactly(listOf("author_two", "maria", "", true))
    }

    @Test
    fun privateBlockedAccountsManagerCanUnblockAndKeepsRowsScopedToBlockOwner() {
        val block = PublicAccountBlock(
            blockerId = "viewer",
            blockedUserId = "bob_456",
            blockedUsername = "bob",
            blockedAvatarUrl = "",
            createdAt = Timestamp(100, 0)
        )
        val unblocked = mutableListOf<PublicAccountBlock>()
        composeTestRule.setContent {
            MyApplicationTheme {
                BlockedPublicAccountsSection(
                    state = PublicAccountBlocksState(
                        status = PublicAccountBlocksStatus.READY,
                        blocks = listOf(block)
                    ),
                    onUnblock = { unblocked += it },
                    onRetry = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("public_blocked_accounts_manage").performClick()
        composeTestRule.onNodeWithText("Solo tú puedes ver esta lista. Puedes desbloquear una cuenta cuando quieras.", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_blocked_author_bob_456").performClick()
        assertThat(unblocked).containsExactly(block)
    }

    @Test
    fun blockListErrorStillAllowsSafeUnblockingOfMalformedRows() {
        val malformed = PublicAccountBlock.malformedPlaceholder("viewer", "bob_456")
        val unblocked = mutableListOf<PublicAccountBlock>()
        composeTestRule.setContent {
            MyApplicationTheme {
                BlockedPublicAccountsSection(
                    state = PublicAccountBlocksState(
                        status = PublicAccountBlocksStatus.ERROR,
                        blocks = listOf(malformed),
                        message = "La lista privada contiene un registro no válido."
                    ),
                    onUnblock = { unblocked += it },
                    onRetry = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("public_blocked_accounts_manage").performClick()
        composeTestRule.onNodeWithText("Registro no válido").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_blocked_author_bob_456").performClick()
        assertThat(unblocked).containsExactly(malformed)
    }

    @Test
    fun blockControlsRemainDisabledUntilPrivateBlockListIsReady() {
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
                        onMuteChanged = { _, _, _ -> },
                        isBlockEnabled = false
                    )
                    BlockedPublicAccountsSection(
                        state = PublicAccountBlocksState(status = PublicAccountBlocksStatus.LOADING),
                        onUnblock = {},
                        onRetry = {}
                    )
                }
            }
        }
        composeTestRule.onNodeWithTag("public_profile_detail_block").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("public_blocked_accounts_manage").assertIsNotEnabled()
    }
}
