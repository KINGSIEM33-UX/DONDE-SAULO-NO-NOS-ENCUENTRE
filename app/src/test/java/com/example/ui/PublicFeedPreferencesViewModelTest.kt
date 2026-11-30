package com.example.ui

import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.base.FirestoreEmulatorTestBase
import com.example.data.AppDatabase
import com.example.data.PublicAccountBlock
import com.example.data.PublicAccountBlocksSnapshot
import com.example.data.PublicAccountBlocksStatus
import com.example.data.PublicFeedPreferences
import com.example.data.PublicFeedPreferencesStatus
import com.example.data.PublicFeedState
import com.example.data.PublicFeedStatus
import com.example.data.PublicProfileDetailStatus
import com.example.data.Repository
import com.example.data.SavedPostsStatus
import com.example.data.SocialRepository
import com.example.data.UserProfile
import com.google.common.truth.Truth.assertThat
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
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
class PublicFeedPreferencesViewModelTest : FirestoreEmulatorTestBase() {

    @Test
    fun muteOnlyFiltersFollowingFeedAndAccountSwitchClearsPrivatePreferenceState() {
        runBlocking {
            val socialRepository = SocialRepository(firestore)
            val betaUid = signInTestUser(testEmail("beta"))
            socialRepository.saveUserProfile(UserProfile(username = username("beta")), betaUid).getOrThrow()
            socialRepository.setPublicProfileEnabled(true, betaUid).getOrThrow()
            val betaPostIds = (0 until 21).map { index ->
                socialRepository.createPublicPost("Beta post $index", betaUid).getOrThrow()
            }

            val alphaUid = signInTestUser(testEmail("alpha"))
            val alphaUsername = username("alpha")
            socialRepository.saveUserProfile(UserProfile(username = alphaUsername), alphaUid).getOrThrow()
            socialRepository.setPublicProfileEnabled(true, alphaUid).getOrThrow()
            val alphaPostIds = (0 until 2).map { index ->
                socialRepository.createPublicPost("Alpha post $index", alphaUid).getOrThrow()
            }

            val viewerUid = signInTestUser(testEmail("viewer"))
            socialRepository.saveUserProfile(UserProfile(username = username("viewer")), viewerUid).getOrThrow()
            socialRepository.setPublicProfileEnabled(true, viewerUid).getOrThrow()
            socialRepository.setFollowing(betaUid, shouldFollow = true, userId = viewerUid).getOrThrow()
            socialRepository.setFollowing(alphaUid, shouldFollow = true, userId = viewerUid).getOrThrow()
            socialRepository.setOwnPublicPostSaved(alphaPostIds.last(), saved = true).getOrThrow()
            val ownPostId = socialRepository.createPublicPost("Viewer's own post", viewerUid).getOrThrow()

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
            val viewModelStore = ViewModelStore().apply { put("public-feed-preferences-test", viewModel) }
            try {
                awaitPreferences(viewModel) { it.status == PublicFeedPreferencesStatus.READY }
                val initialFeed = awaitFeed(viewModel) {
                    it.status == PublicFeedStatus.READY && it.posts.size == 20 && it.hasMore
                }
                assertThat(initialFeed.posts.map { it.authorId }.toSet())
                    .containsAtLeast(viewerUid, alphaUid, betaUid)
                awaitSavedPosts(viewModel) {
                    it.status == SavedPostsStatus.READY && it.items.any { item -> item.postId == alphaPostIds.last() }
                }

                viewModel.setPublicAuthorMuted(alphaUid, alphaUsername, shouldMute = true)
                awaitPreferences(viewModel) {
                    it.status == PublicFeedPreferencesStatus.READY && alphaUid in it.mutedAuthorIds
                }
                val filteredFeed = awaitFeed(viewModel) {
                    it.status == PublicFeedStatus.READY && it.posts.isNotEmpty() &&
                        it.posts.none { post -> post.authorId == alphaUid } &&
                        it.posts.any { post -> post.authorId == viewerUid }
                }
                assertThat(filteredFeed.posts.map { it.authorId }.toSet()).contains(betaUid)
                assertThat(viewModel.followingEntries.value.map { it.followedId })
                    .containsAtLeast(alphaUid, betaUid)
                assertThat(viewModel.savedPostsState.value.items.map { it.postId })
                    .contains(alphaPostIds.last())

                viewModel.openPublicProfileDetail(alphaUid)
                val profilePosts = awaitProfileDetail(viewModel) {
                    it.targetUserId == alphaUid &&
                        it.status == PublicProfileDetailStatus.READY &&
                        it.posts.any { post -> post.id == alphaPostIds.last() }
                }
                assertThat(profilePosts.posts.map { it.authorId }.toSet()).containsExactly(alphaUid)
                viewModel.closePublicProfileDetail()

                viewModel.loadMorePublicFollowingPosts()
                val paginated = awaitFeed(viewModel) {
                    it.status == PublicFeedStatus.READY && it.posts.size == 22 && !it.hasMore
                }
                assertThat(paginated.posts.map { it.authorId }.toSet()).containsAtLeast(viewerUid, betaUid)
                assertThat(paginated.posts.map { it.authorId }).doesNotContain(alphaUid)

                val newerOwnPostId = socialRepository.createPublicPost("New post after pagination", viewerUid).getOrThrow()
                awaitFeed(viewModel) { it.hasNewerPosts }
                viewModel.refreshPublicFollowingFeed()
                val refreshed = awaitFeed(viewModel) {
                    it.status == PublicFeedStatus.READY &&
                        it.posts.any { post -> post.id == newerOwnPostId } &&
                        !it.hasNewerPosts
                }
                assertThat(refreshed.posts.map { it.authorId }).doesNotContain(alphaUid)
                assertThat(viewModel.savedPostsState.value.items.map { it.postId })
                    .contains(alphaPostIds.last())

                viewModel.setPublicAuthorMuted(alphaUid, alphaUsername, shouldMute = false)
                awaitPreferences(viewModel) {
                    it.status == PublicFeedPreferencesStatus.READY && alphaUid !in it.mutedAuthorIds
                }
                val restoredFeed = awaitFeed(viewModel) {
                    it.status == PublicFeedStatus.READY && it.posts.any { post -> post.id in alphaPostIds }
                }
                assertThat(restoredFeed.posts.map { it.authorId }).contains(alphaUid)
                assertThat(viewModel.followingEntries.value.map { it.followedId }).contains(alphaUid)

                auth.signOut()
                withTimeout(TEST_TIMEOUT_MS) {
                    while (true) {
                        shadowOf(Looper.getMainLooper()).idle()
                        if (viewModel.currentUserId.value == null &&
                            viewModel.publicFeedPreferencesState.value.status == PublicFeedPreferencesStatus.SIGNED_OUT &&
                            viewModel.publicFeedPreferencesState.value.mutedAuthorIds.isEmpty() &&
                            viewModel.followingEntries.value.isEmpty() &&
                            viewModel.publicFeedState.value.status == PublicFeedStatus.SIGNED_OUT
                        ) break
                        delay(50)
                    }
                }

                val secondViewerUid = signInTestUser(testEmail("second-viewer"))
                socialRepository.saveUserProfile(UserProfile(username = username("second")), secondViewerUid).getOrThrow()
                socialRepository.setPublicProfileEnabled(true, secondViewerUid).getOrThrow()
                val secondViewerPostId = socialRepository.createPublicPost("Second account only", secondViewerUid).getOrThrow()
                awaitPreferences(viewModel) {
                    it.status == PublicFeedPreferencesStatus.READY && it.mutedAuthorIds.isEmpty()
                }
                val secondAccountFeed = awaitFeed(viewModel) {
                    it.status == PublicFeedStatus.READY && it.posts.any { post -> post.id == secondViewerPostId }
                }
                assertThat(secondAccountFeed.posts.map { it.authorId }.toSet()).containsExactly(secondViewerUid)
                assertThat(viewModel.followingEntries.value).isEmpty()
                assertThat(viewModel.savedPostsState.value.items.map { it.postId })
                    .doesNotContain(alphaPostIds.last())
                assertThat(betaPostIds).hasSize(21)
                assertThat(ownPostId).isNotEqualTo(secondViewerPostId)
            } finally {
                auth.signOut()
                viewModelStore.clear()
                localDatabase.close()
            }
        }
    }

    @Test
    fun preferenceObserverFailureClearsFollowingFeedUntilPreferencesRecover() {
        runBlocking {
            val socialRepository = SocialRepository(firestore)
            val uid = signInTestUser(testEmail("preference-error"))
            socialRepository.saveUserProfile(UserProfile(username = username("error")), uid).getOrThrow()
            socialRepository.setPublicProfileEnabled(true, uid).getOrThrow()
            val ownPostId = socialRepository.createPublicPost("Feed must clear on preference error", uid).getOrThrow()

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
            var failPreferences = false
            val preferencesObserver: (String) -> Flow<PublicFeedPreferences> = { viewerId ->
                if (failPreferences) {
                    flow {
                        throw FirebaseFirestoreException(
                            "Simulated preference read denial",
                            FirebaseFirestoreException.Code.PERMISSION_DENIED
                        )
                    }
                } else {
                    socialRepository.observePublicFeedPreferences(viewerId)
                }
            }
            val viewModel = MainViewModel(localRepository, socialRepository, preferencesObserver)
            val viewModelStore = ViewModelStore().apply { put("public-feed-preference-error-test", viewModel) }
            try {
                awaitPreferences(viewModel) { it.status == PublicFeedPreferencesStatus.READY }
                awaitFeed(viewModel) { it.status == PublicFeedStatus.READY && it.posts.any { post -> post.id == ownPostId } }

                failPreferences = true
                viewModel.retryPublicSocial()
                withTimeout(15_000L) {
                    awaitPreferences(viewModel) { it.status == PublicFeedPreferencesStatus.ERROR }
                }
                val failedFeed = awaitFeed(viewModel) {
                    it.status == PublicFeedStatus.ERROR && it.posts.isEmpty()
                }
                assertThat(failedFeed.posts).isEmpty()

                failPreferences = false
                viewModel.retryPublicSocial()
                awaitPreferences(viewModel) { it.status == PublicFeedPreferencesStatus.READY }
                val recovered = awaitFeed(viewModel) {
                    it.status == PublicFeedStatus.READY && it.posts.any { post -> post.id == ownPostId }
                }
                assertThat(recovered.posts.map { it.authorId }.toSet()).containsExactly(uid)
            } finally {
                auth.signOut()
                viewModelStore.clear()
                localDatabase.close()
            }
        }
    }

    @Test
    fun blockListObserverFailurePurgesSavedBodiesAndFailsClosedUntilRecovery(): Unit = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val uid = signInTestUser(testEmail("block-list-error"))
        socialRepository.saveUserProfile(UserProfile(username = username("blockerr")), uid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, uid).getOrThrow()
        val postId = socialRepository.createPublicPost("Saved content must fail closed", uid).getOrThrow()
        socialRepository.setOwnPublicPostSaved(postId, saved = true).getOrThrow()
        val blockedUid = "blocked_account_001"
        socialRepository.setPublicAccountBlocked(
            targetUserId = blockedUid,
            shouldBlock = true,
            targetUsername = "Blocked",
            targetAvatarUrl = "",
            blockerId = uid
        ).getOrThrow()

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
        var failBlocks = false
        val blocksObserver: (String) -> Flow<PublicAccountBlocksSnapshot> = { blockerId ->
            if (failBlocks) {
                flow {
                    throw FirebaseFirestoreException(
                        "Simulated private block-list failure",
                        FirebaseFirestoreException.Code.PERMISSION_DENIED
                    )
                }
            } else {
                socialRepository.observePublicAccountBlocks(blockerId)
            }
        }
        val viewModel = MainViewModel(
            localRepository,
            socialRepository,
            publicAccountBlocksObserver = blocksObserver
        )
        val viewModelStore = ViewModelStore().apply { put("public-block-list-error-test", viewModel) }
        try {
            awaitBlockState(viewModel) {
                it.status == PublicAccountBlocksStatus.READY && blockedUid in it.blockedUserIds
            }
            awaitFeed(viewModel) { it.status == PublicFeedStatus.READY && it.posts.any { post -> post.id == postId } }
            awaitSavedPosts(viewModel) {
                it.items.any { item -> item.postId == postId && item.post?.text == "Saved content must fail closed" }
            }

            failBlocks = true
            viewModel.retryPublicSocial()
            awaitBlockState(viewModel) { it.status == PublicAccountBlocksStatus.ERROR }
            assertThat(viewModel.publicAccountBlocksState.value.blocks).isEmpty()
            val failedFeed = awaitFeed(viewModel) { it.status == PublicFeedStatus.ERROR && it.posts.isEmpty() }
            val hiddenSavedPosts = awaitSavedPosts(viewModel) { it.status == SavedPostsStatus.ERROR }
            assertThat(failedFeed.posts).isEmpty()
            assertThat(hiddenSavedPosts.items.mapNotNull { it.post }).isEmpty()
            assertThat(viewModel.publicProfileDetailState.value.posts).isEmpty()

            failBlocks = false
            viewModel.retryPublicSocial()
            awaitBlockState(viewModel) {
                it.status == PublicAccountBlocksStatus.READY && blockedUid in it.blockedUserIds
            }
            awaitSavedPosts(viewModel) {
                it.items.any { item -> item.postId == postId && item.post?.text == "Saved content must fail closed" }
            }
            awaitFeed(viewModel) { it.status == PublicFeedStatus.READY && it.posts.any { post -> post.id == postId } }
        } finally {
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    @Test
    fun malformedBlockRowCanBeUnblockedByRouteIdAndThePrivateListRechecked(): Unit = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val uid = signInTestUser(testEmail("malformed-block-recovery"))
        val malformedTargetId = "broken_block_004"
        var emitMalformedSnapshot = true
        val blocksObserver: (String) -> Flow<PublicAccountBlocksSnapshot> = { blockerId ->
            if (emitMalformedSnapshot) {
                flow {
                    emit(
                        PublicAccountBlocksSnapshot(
                            blockerId,
                            listOf(PublicAccountBlock.malformedPlaceholder(blockerId, malformedTargetId))
                        )
                    )
                }
            } else {
                socialRepository.observePublicAccountBlocks(blockerId)
            }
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
        val viewModel = MainViewModel(
            localRepository,
            socialRepository,
            publicAccountBlocksObserver = blocksObserver
        )
        val viewModelStore = ViewModelStore().apply { put("malformed-block-recovery-test", viewModel) }
        try {
            awaitBlockState(viewModel) {
                it.status == PublicAccountBlocksStatus.ERROR && malformedTargetId in it.blockedUserIds
            }
            emitMalformedSnapshot = false
            viewModel.setPublicAccountBlocked(malformedTargetId, "", "", shouldBlock = false)
            awaitBlockState(viewModel) {
                it.status == PublicAccountBlocksStatus.READY && malformedTargetId !in it.blockedUserIds
            }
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

    private suspend fun awaitPreferences(
        viewModel: MainViewModel,
        predicate: (com.example.data.PublicFeedPreferencesState) -> Boolean
    ) = withTimeout(TEST_TIMEOUT_MS) {
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val state = viewModel.publicFeedPreferencesState.value
            if (predicate(state)) return@withTimeout state
            delay(50)
        }
        error("Unreachable")
    }

    private suspend fun awaitSavedPosts(
        viewModel: MainViewModel,
        predicate: (com.example.data.SavedPostsState) -> Boolean
    ) = withTimeout(TEST_TIMEOUT_MS) {
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val state = viewModel.savedPostsState.value
            if (predicate(state)) return@withTimeout state
            delay(50)
        }
        error("Unreachable")
    }

    private suspend fun awaitBlockState(
        viewModel: MainViewModel,
        predicate: (com.example.data.PublicAccountBlocksState) -> Boolean
    ) = withTimeout(TEST_TIMEOUT_MS) {
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val state = viewModel.publicAccountBlocksState.value
            if (predicate(state)) return@withTimeout state
            delay(50)
        }
        error("Unreachable")
    }

    private suspend fun awaitProfileDetail(
        viewModel: MainViewModel,
        predicate: (com.example.data.PublicProfileDetailState) -> Boolean
    ) = withTimeout(TEST_TIMEOUT_MS) {
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val state = viewModel.publicProfileDetailState.value
            if (predicate(state)) return@withTimeout state
            delay(50)
        }
        error("Unreachable")
    }

    private fun username(prefix: String): String = "$prefix${UUID.randomUUID().toString().replace("-", "").take(14)}"
    private fun testEmail(kind: String): String = "public-feed-mute-$kind-${UUID.randomUUID()}@adora.test"

    private companion object {
        const val TEST_TIMEOUT_MS = 120_000L
    }
}
