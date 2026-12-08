package com.example.ui

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.base.FirestoreEmulatorTestBase
import com.example.data.AppDatabase
import com.example.data.PublicAccountBlocksStatus
import com.example.data.PublicFeedPreferencesStatus
import com.example.data.PublicPost
import com.example.data.PublicProfileDetailState
import com.example.data.PublicProfileDetailStatus
import com.example.data.PublicStorySharesStatus
import com.example.data.Repository
import com.example.data.SocialRepository
import com.example.data.UserProfile
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
@LooperMode(LooperMode.Mode.PAUSED)
class PublicStoryViewerScreenIntegrationTest : FirestoreEmulatorTestBase() {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun publicStoryRouteUsesFocusedPostsAndClosesWhenScopeChanges() = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val viewerEmail = testEmail("viewer")
        val authorEmail = testEmail("followed")
        val viewerName = username("viewer")
        val authorName = username("followed")
        val fixture = withMainLooperPumped {
            val viewerUid = signInTestUser(viewerEmail)
            socialRepository.saveUserProfile(UserProfile(username = viewerName), viewerUid).getOrThrow()
            socialRepository.setPublicProfileEnabled(true, viewerUid).getOrThrow()
            val ownPostId = socialRepository.createPublicPost("Texto del post propio", viewerUid).getOrThrow()
            socialRepository.sharePublicPostAsStory(ownPostId, viewerUid).getOrThrow()

            auth.signOut()
            val authorUid = signInTestUser(authorEmail)
            socialRepository.saveUserProfile(UserProfile(username = authorName), authorUid).getOrThrow()
            socialRepository.setPublicProfileEnabled(true, authorUid).getOrThrow()
            val followedPostId = socialRepository.createPublicPost("Texto del post seguido", authorUid).getOrThrow()
            socialRepository.sharePublicPostAsStory(followedPostId, authorUid).getOrThrow()

            auth.signOut()
            signInTestUser(viewerEmail)
            socialRepository.setFollowing(authorUid, shouldFollow = true, userId = viewerUid).getOrThrow()
            StoryFixture(viewerUid, authorUid, ownPostId, followedPostId, viewerName, authorName)
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val localDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val localRepository = Repository(
            bibleSectionDao = localDatabase.bibleSectionDao(),
            verseNoteDao = localDatabase.verseNoteDao(),
            favoriteVerseDao = localDatabase.favoriteVerseDao(),
            recentChapterDao = localDatabase.recentChapterDao(),
            studyEventDao = localDatabase.studyEventDao(),
            context = context
        )
        val viewModel = MainViewModel(localRepository, socialRepository)
        val viewModelStore = ViewModelStore().apply { put("public-story-viewer-integration", viewModel) }

        try {
            composeTestRule.setContent {
                MyApplicationTheme {
                    PublicSocialScreen(viewModel = viewModel)
                }
            }
            composeTestRule.waitUntil(timeoutMillis = TEST_TIMEOUT_MS) {
                viewModel.currentUserId.value == fixture.viewerUid &&
                    viewModel.publicFeedPreferencesState.value.status == PublicFeedPreferencesStatus.READY &&
                    viewModel.publicAccountBlocksState.value.status == PublicAccountBlocksStatus.READY &&
                    viewModel.publicStorySharesState.value.let { state ->
                        state.status == PublicStorySharesStatus.READY &&
                            state.shares.any { it.authorId == fixture.viewerUid && it.postId == fixture.ownPostId } &&
                            state.shares.any { it.authorId == fixture.authorUid && it.postId == fixture.followedPostId }
                    }
            }
            waitForNode("public_story_own")
            waitForNode("public_story_${fixture.authorUid}")

            composeTestRule.onNodeWithTag("public_story_own").performClick()
            waitForFocusedPost(viewModel, fixture, fixture.viewerUid, fixture.ownPostId)
            composeTestRule.onNodeWithTag("public_story_viewer").assertIsDisplayed()
            composeTestRule.onNodeWithTag("public_story_position")
                .assertTextEquals("Historia 1 de 2 · 24 h")
            composeTestRule.onNodeWithText("Texto del post propio").assertIsDisplayed()

            composeTestRule.onNodeWithTag("close_public_story_viewer").performClick()
            waitForNode("public_story_rail")
            waitForNodeToDisappear("public_story_viewer")

            composeTestRule.onNodeWithTag("public_story_own").performClick()
            waitForFocusedPost(viewModel, fixture, fixture.viewerUid, fixture.ownPostId)
            composeTestRule.onNodeWithTag("next_public_story").performClick()
            waitForFocusedPost(viewModel, fixture, fixture.authorUid, fixture.followedPostId)
            composeTestRule.onNodeWithTag("public_story_position")
                .assertTextEquals("Historia 2 de 2 · 24 h")
            composeTestRule.onNodeWithText("Texto del post seguido").assertIsDisplayed()

            composeTestRule.onNodeWithTag("previous_public_story").performClick()
            waitForFocusedPost(viewModel, fixture, fixture.viewerUid, fixture.ownPostId)
            composeTestRule.onNodeWithTag("open_public_story_post").performClick()
            waitForNode("public_profile_back")
            waitForNodeToDisappear("public_story_viewer")

            composeTestRule.onNodeWithTag("public_profile_back").performClick()
            waitForNode("public_story_${fixture.authorUid}")
            composeTestRule.onNodeWithTag("public_story_${fixture.authorUid}").performClick()
            waitForFocusedPost(viewModel, fixture, fixture.authorUid, fixture.followedPostId)
            viewModel.setPublicAccountBlocked(
                fixture.authorUid,
                fixture.authorName,
                "",
                shouldBlock = true
            )
            withMainLooperPumped {
                viewModel.publicAccountBlocksState.first { state ->
                    state.status == PublicAccountBlocksStatus.READY && fixture.authorUid in state.blockedUserIds
                }
            }
            waitForNodeToDisappear("public_story_viewer")

            composeTestRule.waitUntil(timeoutMillis = TEST_TIMEOUT_MS) {
                viewModel.publicStorySharesState.value.shares.any {
                    it.authorId == fixture.viewerUid && it.postId == fixture.ownPostId
                }
            }
            val readyStoryState = viewModel.publicStorySharesState.value
            composeTestRule.onNodeWithTag("public_story_own").performClick()
            waitForFocusedPost(viewModel, fixture, fixture.viewerUid, fixture.ownPostId)

            composeTestRule.runOnIdle {
                viewModel.publicStorySharesState.value = readyStoryState.copy(shares = emptyList())
            }
            waitForNodeToDisappear("public_story_viewer")

            composeTestRule.runOnIdle {
                viewModel.publicStorySharesState.value = readyStoryState
            }
            waitForNode("public_story_own")
            composeTestRule.onNodeWithTag("public_story_own").performClick()
            waitForFocusedPost(viewModel, fixture, fixture.viewerUid, fixture.ownPostId)
            composeTestRule.runOnIdle {
                viewModel.publicStorySharesState.value = readyStoryState.copy(
                    status = PublicStorySharesStatus.ERROR,
                    shares = emptyList(),
                    message = "No se pudieron cargar las historias públicas."
                )
            }
            waitForNodeToDisappear("public_story_viewer")

            composeTestRule.runOnIdle {
                viewModel.publicStorySharesState.value = readyStoryState
            }
            waitForNode("public_story_own")
            composeTestRule.onNodeWithTag("public_story_own").performClick()
            waitForFocusedPost(viewModel, fixture, fixture.viewerUid, fixture.ownPostId)
            auth.signOut()
            withMainLooperPumped { viewModel.currentUserId.first { it == null } }
            waitForNodeToDisappear("public_story_viewer")
        } finally {
            viewModelStore.clear()
            localDatabase.close()
            auth.signOut()
        }
    }

    private suspend fun <T> withMainLooperPumped(block: suspend () -> T): T = coroutineScope {
        val result = async(Dispatchers.IO) { block() }
        withTimeout(SEED_TIMEOUT_MS) {
            while (!result.isCompleted) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10)
            }
            result.await()
        }
    }

    private fun waitForFocusedPost(
        viewModel: MainViewModel,
        fixture: StoryFixture,
        authorId: String,
        postId: String
    ) {
        waitForNode("public_story_viewer")
        val (authorName, postText) = if (authorId == fixture.viewerUid) {
            fixture.viewerName to "Texto del post propio"
        } else {
            fixture.authorName to "Texto del post seguido"
        }
        viewModel.publicProfileDetailState.value = PublicProfileDetailState(
            targetUserId = authorId,
            focusedPostId = postId,
            status = PublicProfileDetailStatus.READY,
            posts = listOf(PublicPost(id = postId, authorId = authorId, authorName = authorName, text = postText))
        )
        composeTestRule.waitForIdle()
    }

    private fun waitForNode(tag: String) {
        composeTestRule.waitUntil(timeoutMillis = TEST_TIMEOUT_MS) {
            composeTestRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag(tag).assertIsDisplayed()
    }

    private fun waitForNodeToDisappear(tag: String) {
        composeTestRule.waitUntil(timeoutMillis = TEST_TIMEOUT_MS) {
            composeTestRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun username(prefix: String): String =
        "$prefix${UUID.randomUUID().toString().replace("-", "").take(14)}"

    private fun testEmail(kind: String): String = "public-story-viewer-$kind-${UUID.randomUUID()}@adora.test"

    private data class StoryFixture(
        val viewerUid: String,
        val authorUid: String,
        val ownPostId: String,
        val followedPostId: String,
        val viewerName: String,
        val authorName: String
    )

    private companion object {
        const val TEST_TIMEOUT_MS = 15_000L
        const val SEED_TIMEOUT_MS = 60_000L
    }
}
