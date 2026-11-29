package com.example.ui

import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.base.FirestoreEmulatorTestBase
import com.example.data.AppDatabase
import com.example.data.PublicFeedState
import com.example.data.PublicFeedStatus
import com.example.data.Repository
import com.example.data.SocialRepository
import com.example.data.UserProfile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicFollowingFeedPaginationViewModelTest : FirestoreEmulatorTestBase() {
    @Test
    fun followingFeedPagesBoundSnapshotDefersNewerItemsAndResetsAcrossMutationsAndUsers() = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val firstEmail = testEmail("first")
        val firstUid = signInTestUser(firstEmail)
        socialRepository.saveUserProfile(UserProfile(username = username("first")), firstUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, firstUid).getOrThrow()
        repeat(61) { index ->
            socialRepository.createPublicPost("Initial post $index", firstUid).getOrThrow()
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
        val viewModelStore = ViewModelStore().apply { put("following-feed-pagination-test", viewModel) }
        try {
            val firstPage = awaitFeed(viewModel) {
                it.status == PublicFeedStatus.READY && it.posts.size == 20 && it.hasMore
            }
            assertThat(firstPage.posts.map { it.id }.toSet()).hasSize(20)
            val firstPageVisibleIds = firstPage.posts.map { it.id }
            val firstNewerPostId = socialRepository.createPublicPost("A post arriving on the first page", firstUid).getOrThrow()
            val firstPendingNewerSnapshot = awaitFeed(viewModel) { it.hasNewerPosts }
            assertThat(firstPendingNewerSnapshot.posts.map { it.id }).isEqualTo(firstPageVisibleIds)

            viewModel.refreshPublicFollowingFeed()
            val firstPageRefreshed = awaitFeed(viewModel) {
                it.posts.size == 20 && firstNewerPostId in it.posts.map { post -> post.id } && !it.hasNewerPosts
            }
            assertThat(firstPageRefreshed.posts.size).isEqualTo(20)

            viewModel.loadMorePublicFollowingPosts()
            val secondPage = awaitFeed(viewModel) { it.posts.size == 40 && it.hasMore }
            assertThat(secondPage.posts.map { it.id }.toSet()).hasSize(40)

            viewModel.loadMorePublicFollowingPosts()
            val thirdPage = awaitFeed(viewModel) { it.posts.size == 60 && !it.hasMore }
            assertThat(thirdPage.posts.map { it.id }.toSet()).hasSize(60)
            val visibleIdsBeforeRefresh = thirdPage.posts.map { it.id }

            val newestPostId = socialRepository.createPublicPost("A post arriving after pagination", firstUid).getOrThrow()
            val pendingNewerSnapshot = awaitFeed(viewModel) { it.hasNewerPosts }
            assertThat(pendingNewerSnapshot.posts.map { it.id }).isEqualTo(visibleIdsBeforeRefresh)

            viewModel.refreshPublicFollowingFeed()
            val refreshed = awaitFeed(viewModel) {
                it.posts.size == 60 && newestPostId in it.posts.map { post -> post.id } && !it.hasNewerPosts
            }
            assertThat(refreshed.posts.size).isEqualTo(60)

            val deletedPostId = refreshed.posts.last().id
            viewModel.deletePublicPost(deletedPostId)
            awaitFeed(viewModel) {
                it.actionMessage == "Publicación eliminada." && it.posts.none { post -> post.id == deletedPostId }
            }

            viewModel.retryPublicSocial()
            val retried = awaitFeed(viewModel) {
                it.status == PublicFeedStatus.READY && it.posts.size == 20 && it.posts.none { post -> post.id == deletedPostId }
            }
            assertThat(retried.posts.map { it.id }).doesNotContain(deletedPostId)

            auth.signOut()
            val signedOut = awaitFeed(viewModel) {
                it.status == PublicFeedStatus.SIGNED_OUT && it.posts.isEmpty()
            }
            assertThat(signedOut.hasMore).isFalse()
            assertThat(signedOut.hasNewerPosts).isFalse()

            val secondUid = signInTestUser(testEmail("second"))
            socialRepository.saveUserProfile(UserProfile(username = username("second")), secondUid).getOrThrow()
            socialRepository.setPublicProfileEnabled(true, secondUid).getOrThrow()
            val secondUsersPostId = socialRepository.createPublicPost("Only the second account's post", secondUid).getOrThrow()
            val secondUsersFeed = awaitFeed(viewModel) {
                it.status == PublicFeedStatus.READY && it.posts.size == 1 && it.posts.single().id == secondUsersPostId
            }
            assertThat(secondUsersFeed.posts.map { it.authorId }.toSet()).containsExactly(secondUid)
            assertThat(secondUsersFeed.hasMore).isFalse()
        } finally {
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    private suspend fun awaitFeed(
        viewModel: MainViewModel,
        predicate: (PublicFeedState) -> Boolean
    ): PublicFeedState = withTimeout(TEST_TIMEOUT_MS) {
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val state = viewModel.publicFeedState.value
            if (predicate(state)) return@withTimeout state
            delay(50)
        }
        error("Unreachable")
    }

    private fun username(prefix: String): String = "$prefix${UUID.randomUUID().toString().replace("-", "").take(14)}"
    private fun testEmail(kind: String): String = "following-feed-pagination-$kind-${UUID.randomUUID()}@adora.test"

    private companion object {
        const val TEST_TIMEOUT_MS = 90_000L
    }
}
