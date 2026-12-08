package com.example.ui

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.base.FirestoreEmulatorTestBase
import com.example.data.AppDatabase
import com.example.data.PublicAccountBlocksStatus
import com.example.data.PublicFeedPreferencesStatus
import com.example.data.PublicProfileDetailStatus
import com.example.data.PublicSocialActivityStatus
import com.example.data.PublicSocialActivityType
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
class PublicSocialActivityNavigationIntegrationTest : FirestoreEmulatorTestBase() {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun realCommentReplyAndLikeActivitiesNavigateWithAuthorizedCommentOpening() = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val fixture = withMainLooperPumped {
            val authorEmail = testEmail("author")
            val commenterEmail = testEmail("commenter")
            val replierEmail = testEmail("replier")
            val authorName = username("author")
            val commenterName = username("commenter")
            val replierName = username("replier")

            val authorUid = signInTestUser(authorEmail)
            socialRepository.saveUserProfile(UserProfile(username = authorName), authorUid).getOrThrow()
            socialRepository.setPublicProfileEnabled(true, authorUid).getOrThrow()
            val postId = socialRepository.createPublicPost("Actividad de integración", authorUid).getOrThrow()
            val rootCommentId = socialRepository.createPublicPostComment(
                postId = postId,
                text = "Comentario raíz del autor",
                userId = authorUid
            ).getOrThrow()

            auth.signOut()
            val commenterUid = signInTestUser(commenterEmail)
            socialRepository.saveUserProfile(UserProfile(username = commenterName), commenterUid).getOrThrow()
            socialRepository.setPublicProfileEnabled(true, commenterUid).getOrThrow()
            socialRepository.createPublicPostComment(
                postId = postId,
                text = "Comentario raíz de integración",
                userId = commenterUid
            ).getOrThrow()

            auth.signOut()
            val replierUid = signInTestUser(replierEmail)
            socialRepository.saveUserProfile(UserProfile(username = replierName), replierUid).getOrThrow()
            socialRepository.setPublicProfileEnabled(true, replierUid).getOrThrow()
            socialRepository.createPublicPostComment(
                postId = postId,
                text = "Respuesta de integración",
                parentCommentId = rootCommentId,
                userId = replierUid
            ).getOrThrow()
            socialRepository.setOwnPublicPostLike(postId, liked = true).getOrThrow()

            auth.signOut()
            signInTestUser(authorEmail)
            ActivityFixture(authorUid = authorUid, postId = postId)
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
        val viewModelStore = ViewModelStore().apply {
            put("public-social-activity-navigation-integration", viewModel)
        }

        try {
            composeTestRule.setContent {
                MyApplicationTheme {
                    PublicSocialScreen(viewModel = viewModel)
                }
            }

            composeTestRule.waitUntil(timeoutMillis = TEST_TIMEOUT_MS) {
                viewModel.currentUserId.value == fixture.authorUid &&
                    viewModel.publicFeedPreferencesState.value.status == PublicFeedPreferencesStatus.READY &&
                    viewModel.publicAccountBlocksState.value.status == PublicAccountBlocksStatus.READY &&
                    viewModel.publicSocialActivityState.value.status == PublicSocialActivityStatus.READY &&
                    viewModel.publicSocialActivityState.value.items.any {
                        it.postId == fixture.postId && it.type == PublicSocialActivityType.COMMENT
                    }
            }
            composeTestRule.onNodeWithTag("public_activity_tab").performClick()
            waitForNode("public_activity_list")

            val activities = viewModel.publicSocialActivityState.value.items.filter { it.postId == fixture.postId }
            val comment = checkNotNull(activities.firstOrNull { it.type == PublicSocialActivityType.COMMENT })

            openCommentActivityAndCloseWithRecomposition(viewModel, comment.id, fixture)
            val panelTag = "public_post_comments_panel_${fixture.postId}"
            composeTestRule.onNodeWithTag("public_post_comments_toggle_${fixture.postId}")
                .performScrollTo().performClick()
            composeTestRule.waitUntil(timeoutMillis = TEST_TIMEOUT_MS) {
                composeTestRule.onAllNodesWithTag(panelTag).fetchSemanticsNodes().isNotEmpty()
            }
            auth.signOut()
            withMainLooperPumped { viewModel.currentUserId.first { it == null } }
            composeTestRule.waitUntil(timeoutMillis = TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.value.status == PublicProfileDetailStatus.CLOSED
            }
            waitForNodeToDisappear(panelTag)
        } finally {
            viewModelStore.clear()
            localDatabase.close()
            auth.signOut()
        }
    }

    private fun openCommentActivityAndCloseWithRecomposition(
        viewModel: MainViewModel,
        activityId: String,
        fixture: ActivityFixture
    ) {
        composeTestRule.onNodeWithTag("public_activity_item_$activityId").performClick()
        waitForFocusedProfile(viewModel, fixture)
        val panelTag = "public_post_comments_panel_${fixture.postId}"
        composeTestRule.waitUntil(timeoutMillis = TEST_TIMEOUT_MS) {
            composeTestRule.onAllNodesWithTag(panelTag).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag(panelTag).assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_post_comments_toggle_${fixture.postId}")
            .performScrollTo().performClick()
        waitForNodeToDisappear("public_post_comments_panel_${fixture.postId}")
        composeTestRule.runOnIdle {
            viewModel.publicProfileDetailState.value = viewModel.publicProfileDetailState.value.copy(
                posts = viewModel.publicProfileDetailState.value.posts.toList()
            )
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("public_post_comments_panel_${fixture.postId}").assertDoesNotExist()
    }

    private fun waitForFocusedProfile(viewModel: MainViewModel, fixture: ActivityFixture) {
        waitForNode("public_profile_back")
        try {
            composeTestRule.waitUntil(timeoutMillis = TEST_TIMEOUT_MS) {
                shadowOf(Looper.getMainLooper()).idle()
                val detail = viewModel.publicProfileDetailState.value
                detail.status == PublicProfileDetailStatus.READY &&
                    detail.targetUserId == fixture.authorUid &&
                    detail.focusedPostId == fixture.postId &&
                    detail.posts.any { it.id == fixture.postId && it.authorId == fixture.authorUid }
            }
        } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError(
                "Focused profile did not load. currentUid=${viewModel.currentUserId.value}, " +
                    "detail=${viewModel.publicProfileDetailState.value}, " +
                    "blocks=${viewModel.publicAccountBlocksState.value}",
                timeout
            )
        }
        composeTestRule.onNodeWithTag("public_profile_back").assertIsDisplayed()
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

    private fun username(prefix: String): String =
        "$prefix${UUID.randomUUID().toString().replace("-", "").take(14)}"

    private fun testEmail(kind: String): String =
        "public-social-activity-navigation-$kind-${UUID.randomUUID()}@adora.test"

    private data class ActivityFixture(
        val authorUid: String,
        val postId: String
    )

    private companion object {
        const val TEST_TIMEOUT_MS = 20_000L
        const val SEED_TIMEOUT_MS = 60_000L
    }
}
