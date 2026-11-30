package com.example.ui

import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.base.FirestoreEmulatorTestBase
import com.example.data.AppDatabase
import com.example.data.FollowingEntry
import com.example.data.PublicFeedPreferencesStatus
import com.example.data.PublicFeedStatus
import com.example.data.Repository
import com.example.data.SocialRepository
import com.example.data.UserProfile
import com.google.common.truth.Truth.assertThat
import com.google.firebase.firestore.Source
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicFollowingAccountsViewModelTest : FirestoreEmulatorTestBase() {

    @Test
    fun unfollowingOneOfSeveralRemovesItFromPrivateListAndFollowingFeed() = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val viewerEmail = testEmail("viewer")
        val viewerUid = signInTestUser(viewerEmail)
        socialRepository.saveUserProfile(UserProfile(username = username("viewer")), viewerUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, viewerUid).getOrThrow()

        auth.signOut()
        val firstUid = signInTestUser(testEmail("first"))
        val firstUsername = username("first")
        socialRepository.saveUserProfile(UserProfile(username = firstUsername), firstUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, firstUid).getOrThrow()
        val firstPostId = socialRepository.createPublicPost("First followed author", firstUid).getOrThrow()

        auth.signOut()
        val secondEmail = testEmail("second")
        val secondUid = signInTestUser(secondEmail)
        val secondUsername = username("second")
        socialRepository.saveUserProfile(UserProfile(username = secondUsername), secondUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, secondUid).getOrThrow()
        val secondPostId = socialRepository.createPublicPost("Second followed author", secondUid).getOrThrow()

        auth.signOut()
        signInTestUser(viewerEmail)
        socialRepository.setFollowing(firstUid, shouldFollow = true, userId = viewerUid).getOrThrow()
        socialRepository.setFollowing(secondUid, shouldFollow = true, userId = viewerUid).getOrThrow()

        // Retire the target through its own authorized transaction after both edges exist.
        // The transaction removes the public profile and handle but intentionally retains posts
        // and the already-created following edge until the viewer unfollows it.
        auth.signOut()
        signInTestUser(secondEmail)
        socialRepository.setPublicProfileEnabled(false, secondUid).getOrThrow()
        auth.signOut()
        signInTestUser(viewerEmail)
        val retiredPost = firestore.collection(SocialRepository.PUBLIC_POSTS_COLLECTION)
            .document(secondPostId)
            .get(Source.SERVER)
            .await()
        assertThat(retiredPost.exists()).isTrue()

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
        val viewModelStore = ViewModelStore().apply { put("public-following-accounts-test", viewModel) }
        try {
            awaitFeed(viewModel) {
                it.status == PublicFeedStatus.READY &&
                    it.posts.any { post -> post.id == firstPostId } &&
                    it.posts.any { post -> post.id == secondPostId }
            }
            awaitPreferences(viewModel) { it.status == PublicFeedPreferencesStatus.READY }
            awaitFollowing(viewModel) { entries ->
                entries.map { it.followedId }.toSet() == setOf(firstUid, secondUid)
            }

            val firstEntry = viewModel.followingEntries.value.single { it.followedId == firstUid }
            viewModel.unfollowPublicAccount(firstEntry)

            awaitPublicProfileMessage(viewModel) {
                it == "Has dejado de seguir a @$firstUsername."
            }
            awaitFollowing(viewModel) { entries -> entries.none { it.followedId == firstUid } }
            val feedAfterFirstUnfollow = awaitFeed(viewModel) {
                it.status == PublicFeedStatus.READY &&
                    it.posts.none { post -> post.authorId == firstUid } &&
                    it.posts.any { post -> post.authorId == secondUid }
            }
            assertThat(feedAfterFirstUnfollow.status).isEqualTo(PublicFeedStatus.READY)
            assertThat(feedAfterFirstUnfollow.posts.map { it.authorId }).doesNotContain(firstUid)
            assertThat(feedAfterFirstUnfollow.posts.map { it.authorId }).contains(secondUid)
            assertThat(viewModel.publicProfileSearchState.value.busyUserIds).doesNotContain(firstUid)
            assertThat(viewModel.publicProfileSearchState.value.message)
                .isEqualTo("Has dejado de seguir a @$firstUsername.")

            // The retired profile still has a hydrated following edge. Unfollow must be safe
            // through the repository's delete path and must not re-read the retired profile.
            val secondEntry = viewModel.followingEntries.value.single { it.followedId == secondUid }
            viewModel.unfollowPublicAccount(secondEntry)
            awaitPublicProfileMessage(viewModel) {
                it == "Has dejado de seguir a @$secondUsername."
            }
            awaitFollowing(viewModel) { entries -> entries.isEmpty() }
            val feedAfterRetiredUnfollow = awaitFeed(viewModel) {
                it.status == PublicFeedStatus.EMPTY && it.posts.none { post -> post.authorId == secondUid }
            }
            assertThat(feedAfterRetiredUnfollow.status).isEqualTo(PublicFeedStatus.EMPTY)
            assertThat(viewModel.publicProfileSearchState.value.busyUserIds).isEmpty()
            assertThat(viewModel.publicProfileSearchState.value.message)
                .isEqualTo("Has dejado de seguir a @$secondUsername.")
        } finally {
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    @Test
    fun spoofedOrWrongOwnerEntriesAreRejectedAndSignOutClearsSessionState() = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val ownerEmail = testEmail("owner")
        val viewerUid = signInTestUser(ownerEmail)
        socialRepository.saveUserProfile(UserProfile(username = username("owner")), viewerUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, viewerUid).getOrThrow()

        auth.signOut()
        val targetUid = signInTestUser(testEmail("target"))
        val targetUsername = username("target")
        socialRepository.saveUserProfile(UserProfile(username = targetUsername), targetUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, targetUid).getOrThrow()
        val targetPostId = socialRepository.createPublicPost("Target remains followed", targetUid).getOrThrow()

        auth.signOut()
        signInTestUser(ownerEmail)
        socialRepository.setFollowing(targetUid, shouldFollow = true, userId = viewerUid).getOrThrow()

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
        val viewModelStore = ViewModelStore().apply { put("public-following-integrity-test", viewModel) }
        try {
            awaitFeed(viewModel) {
                it.status == PublicFeedStatus.READY && it.posts.any { post -> post.id == targetPostId }
            }
            awaitFollowing(viewModel) { entries -> entries.any { it.followedId == targetUid } }
            val validEntry = viewModel.followingEntries.value.single { it.followedId == targetUid }

            val spoofedEntry = validEntry.copy(followerId = "another-owner")
            viewModel.unfollowPublicAccount(spoofedEntry)
            awaitPublicProfileMessage(viewModel) {
                it == "Esta cuenta seguida ya no está disponible en tu lista actual."
            }
            assertThat(viewModel.followingEntries.value.map { it.followedId }).contains(targetUid)
            val edgeAfterSpoof = firestore.collection(SocialRepository.SOCIAL_GRAPH_COLLECTION)
                .document(viewerUid)
                .collection(SocialRepository.FOLLOWING_SUBCOLLECTION)
                .document(targetUid)
                .get(Source.SERVER)
                .await()
            assertThat(edgeAfterSpoof.exists()).isTrue()

            val wrongRouteEntry = validEntry.copy(id = "different-target")
            viewModel.unfollowPublicAccount(wrongRouteEntry)
            awaitPublicProfileMessage(viewModel) {
                it == "Esta cuenta seguida ya no está disponible en tu lista actual."
            }
            assertThat(viewModel.followingEntries.value.map { it.followedId }).contains(targetUid)
            assertThat(viewModel.publicProfileSearchState.value.busyUserIds).isEmpty()

            // Signing out must clear all hydrated private/public-following state.
            auth.signOut()
            withTimeout(TEST_TIMEOUT_MS) {
                while (true) {
                    shadowOf(Looper.getMainLooper()).idle()
                    if (viewModel.currentUserId.value == null &&
                        viewModel.followingEntries.value.isEmpty() &&
                        viewModel.publicFeedState.value.status == PublicFeedStatus.SIGNED_OUT &&
                        viewModel.publicProfileSearchState.value == com.example.data.PublicProfileSearchState()
                    ) break
                    delay(50)
                }
            }
        } finally {
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    private suspend fun awaitFeed(
        viewModel: MainViewModel,
        predicate: (com.example.data.PublicFeedState) -> Boolean
    ) = withTimeout(TEST_TIMEOUT_MS) {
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

    private suspend fun awaitFollowing(
        viewModel: MainViewModel,
        predicate: (List<FollowingEntry>) -> Boolean
    ): List<FollowingEntry> = withTimeout(TEST_TIMEOUT_MS) {
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val entries = viewModel.followingEntries.value
            if (predicate(entries)) return@withTimeout entries
            delay(50)
        }
        error("Unreachable")
    }

    private suspend fun awaitPublicProfileMessage(
        viewModel: MainViewModel,
        predicate: (String?) -> Boolean
    ): String = withTimeout(TEST_TIMEOUT_MS) {
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val message = viewModel.publicProfileSearchState.value.message
            if (predicate(message)) return@withTimeout checkNotNull(message)
            delay(50)
        }
        error("Unreachable")
    }

    private fun username(prefix: String): String = "$prefix${UUID.randomUUID().toString().replace("-", "").take(14)}"
    private fun testEmail(kind: String): String = "public-following-$kind-${UUID.randomUUID()}@adora.test"

    private companion object {
        const val TEST_TIMEOUT_MS = 20_000L
    }
}
