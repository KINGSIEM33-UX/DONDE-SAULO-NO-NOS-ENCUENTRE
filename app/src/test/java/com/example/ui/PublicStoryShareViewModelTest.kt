package com.example.ui

import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.base.FirestoreEmulatorTestBase
import com.example.data.AppDatabase
import com.example.data.PublicFeedPreferencesStatus
import com.example.data.PublicFeedStatus
import com.example.data.PublicStorySharesStatus
import com.example.data.Repository
import com.example.data.SocialRepository
import com.example.data.UserProfile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicStoryShareViewModelTest : FirestoreEmulatorTestBase() {
    @Test
    fun storyFeedIsLimitedToSelfAndFollowedUnmutedAuthorsAndActionsAreSessionBound() = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val viewerEmail = testEmail("viewer")
        val viewerUid = signInTestUser(viewerEmail)
        socialRepository.saveUserProfile(UserProfile(username = username("viewer")), viewerUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, viewerUid).getOrThrow()
        val ownPostId = socialRepository.createPublicPost("Mi post", viewerUid).getOrThrow()

        auth.signOut()
        val followedAuthorUid = signInTestUser(testEmail("followed"))
        val followedName = username("followed")
        socialRepository.saveUserProfile(UserProfile(username = followedName), followedAuthorUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, followedAuthorUid).getOrThrow()
        val followedPostId = socialRepository.createPublicPost("Post de cuenta seguida", followedAuthorUid).getOrThrow()
        socialRepository.sharePublicPostAsStory(followedPostId, followedAuthorUid).getOrThrow()

        auth.signOut()
        val strangerUid = signInTestUser(testEmail("stranger"))
        socialRepository.saveUserProfile(UserProfile(username = username("stranger")), strangerUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, strangerUid).getOrThrow()
        val strangerPostId = socialRepository.createPublicPost("Post de cuenta no seguida", strangerUid).getOrThrow()
        socialRepository.sharePublicPostAsStory(strangerPostId, strangerUid).getOrThrow()

        auth.signOut()
        signInTestUser(viewerEmail)
        socialRepository.setFollowing(followedAuthorUid, shouldFollow = true, userId = viewerUid).getOrThrow()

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
        val viewModelStore = ViewModelStore().apply { put("public-story-viewmodel-test", viewModel) }
        try {
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicStorySharesState.first { state ->
                    state.status == PublicStorySharesStatus.READY &&
                        state.shares.any { it.authorId == followedAuthorUid }
                }
            }
            val initialStories = viewModel.publicStorySharesState.value.shares
            assertThat(initialStories.map { it.authorId }).containsExactly(followedAuthorUid)
            assertThat(initialStories.map { it.postId }).containsExactly(followedPostId)
            assertThat(initialStories.map { it.authorId }).doesNotContain(strangerUid)

            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { state ->
                    state.status == PublicFeedStatus.READY && state.posts.any { it.id == ownPostId }
                }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedPreferencesState.first { it.status == PublicFeedPreferencesStatus.READY }
            }
            viewModel.setPublicAuthorMuted(followedAuthorUid, followedName, shouldMute = true)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicStorySharesState.first { state ->
                    state.status == PublicStorySharesStatus.READY &&
                        state.shares.none { it.authorId == followedAuthorUid }
                }
            }
            viewModel.setPublicAuthorMuted(followedAuthorUid, followedName, shouldMute = false)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicStorySharesState.first { state ->
                    state.status == PublicStorySharesStatus.READY &&
                        state.shares.any { it.authorId == followedAuthorUid }
                }
            }
            viewModel.setPublicAccountBlocked(followedAuthorUid, followedName, "", shouldBlock = true)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicAccountBlocksState.first {
                    it.status == com.example.data.PublicAccountBlocksStatus.READY &&
                        followedAuthorUid in it.blockedUserIds
                }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicStorySharesState.first { state ->
                    state.status == PublicStorySharesStatus.READY &&
                        state.shares.none { it.authorId == followedAuthorUid }
                }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { state ->
                    state.status == PublicFeedStatus.READY && state.posts.any { it.id == ownPostId }
                }
            }

            viewModel.sharePublicPostAsStory(ownPostId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicStorySharesState.first { state ->
                    state.status == PublicStorySharesStatus.READY &&
                        state.shares.any { it.authorId == viewerUid && it.postId == ownPostId } &&
                        !state.isSharing
                }
            }
            viewModel.createPublicTextStory("Una historia independiente")
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicStorySharesState.first { state ->
                    state.status == PublicStorySharesStatus.READY &&
                        state.shares.any {
                            it.authorId == viewerUid && it.isTextStory &&
                                it.storyText == "Una historia independiente"
                        } && !state.isSharing
                }
            }
            viewModel.deletePublicStoryShare()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicStorySharesState.first { state ->
                    state.status == PublicStorySharesStatus.READY &&
                        state.shares.none { it.authorId == viewerUid } && !state.isRemoving
                }
            }

            auth.signOut()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicStorySharesState.first { it.status == PublicStorySharesStatus.SIGNED_OUT }
            }
            assertThat(viewModel.publicStorySharesState.value.shares).isEmpty()
        } finally {
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    private fun username(prefix: String): String = "$prefix${UUID.randomUUID().toString().replace("-", "").take(14)}"
    private fun testEmail(kind: String): String = "public-story-$kind-${UUID.randomUUID()}@adora.test"

    private companion object {
        const val TEST_TIMEOUT_MS = 15_000L
    }
}
