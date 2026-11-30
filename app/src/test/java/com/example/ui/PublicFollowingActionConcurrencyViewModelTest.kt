package com.example.ui

import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.base.FirestoreEmulatorTestBase
import com.example.data.AppDatabase
import com.example.data.PublicAccountBlocksStatus
import com.example.data.PublicFeedPreferencesStatus
import com.example.data.PublicProfile
import com.example.data.Repository
import com.example.data.SocialRepository
import com.example.data.UserProfile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicFollowingActionConcurrencyViewModelTest : FirestoreEmulatorTestBase() {

    @Test
    fun retryWhileUnfollowIsPendingKeepsOneMutationAndRestoresFeedback() = runBlocking {
        withFixture { fixture ->
            val result = CompletableDeferred<Result<Unit>>()
            val entered = CompletableDeferred<Unit>()
            val calls = AtomicInteger(0)
            val viewModel = fixture.createViewModel { targetId, shouldFollow, viewerId ->
                assertThat(targetId).isEqualTo(fixture.targetUid)
                assertThat(shouldFollow).isFalse()
                assertThat(viewerId).isEqualTo(fixture.viewerUid)
                calls.incrementAndGet()
                entered.complete(Unit)
                result.await()
            }
            try {
                fixture.awaitReady(viewModel)
                val entry = viewModel.followingEntries.value.single { it.followedId == fixture.targetUid }
                viewModel.unfollowPublicAccount(entry)
                entered.awaitWithIdle()
                awaitState(viewModel) { fixture.targetUid in it.busyUserIds }

                viewModel.retryPublicSocial()
                awaitState(viewModel) { fixture.targetUid in it.busyUserIds }
                viewModel.setFollowing(fixture.profile, shouldFollow = false)
                viewModel.unfollowPublicAccount(entry)
                shadowOf(Looper.getMainLooper()).idle()
                assertThat(calls.get()).isEqualTo(1)
                assertThat(viewModel.publicProfileSearchState.value.busyUserIds)
                    .contains(fixture.targetUid)

                result.complete(Result.success(Unit))
                awaitState(viewModel) {
                    fixture.targetUid !in it.busyUserIds &&
                        it.message == "Has dejado de seguir a @${fixture.targetUsername}."
                }
            } finally {
                fixture.close()
            }
        }
    }

    @Test
    fun fullRefreshWhileUnfollowIsPendingKeepsOneMutationAndRestoresFeedback() = runBlocking {
        withFixture { fixture ->
            val result = CompletableDeferred<Result<Unit>>()
            val entered = CompletableDeferred<Unit>()
            val calls = AtomicInteger(0)
            val viewModel = fixture.createViewModel { _, shouldFollow, _ ->
                assertThat(shouldFollow).isFalse()
                calls.incrementAndGet()
                entered.complete(Unit)
                result.await()
            }
            try {
                fixture.awaitReady(viewModel)
                val entry = viewModel.followingEntries.value.single { it.followedId == fixture.targetUid }
                viewModel.unfollowPublicAccount(entry)
                entered.awaitWithIdle()
                awaitState(viewModel) { fixture.targetUid in it.busyUserIds }

                viewModel.refreshCloudData()
                awaitState(viewModel) { fixture.targetUid in it.busyUserIds }
                viewModel.setFollowing(fixture.profile, shouldFollow = false)
                viewModel.unfollowPublicAccount(entry)
                shadowOf(Looper.getMainLooper()).idle()
                assertThat(calls.get()).isEqualTo(1)
                assertThat(viewModel.publicProfileSearchState.value.busyUserIds)
                    .contains(fixture.targetUid)

                result.complete(Result.success(Unit))
                awaitState(viewModel) {
                    fixture.targetUid !in it.busyUserIds &&
                        it.message == "Has dejado de seguir a @${fixture.targetUsername}."
                }
            } finally {
                fixture.close()
            }
        }
    }

    @Test
    fun signOutAndAccountChangeWhileUnfollowIsPendingClearBusyAndStaleFeedback() = runBlocking {
        withFixture { fixture ->
            val result = CompletableDeferred<Result<Unit>>()
            val entered = CompletableDeferred<Unit>()
            val viewModel = fixture.createViewModel { _, _, _ ->
                entered.complete(Unit)
                result.await()
            }
            try {
                fixture.awaitReady(viewModel)
                val entry = viewModel.followingEntries.value.single { it.followedId == fixture.targetUid }
                viewModel.unfollowPublicAccount(entry)
                entered.awaitWithIdle()
                awaitState(viewModel) { fixture.targetUid in it.busyUserIds }

                auth.signOut()
                awaitTimeout {
                    viewModel.currentUserId.value == null &&
                        viewModel.followingEntries.value.isEmpty() &&
                        viewModel.publicProfileSearchState.value.busyUserIds.isEmpty() &&
                        viewModel.publicProfileSearchState.value.message == null
                }
                result.complete(Result.success(Unit))
                shadowOf(Looper.getMainLooper()).idle()
                assertThat(viewModel.publicProfileSearchState.value.busyUserIds).isEmpty()
                assertThat(viewModel.publicProfileSearchState.value.message).isNull()

                signInTestUser(testEmail("replacement"))
                awaitTimeout {
                    viewModel.currentUserId.value != null &&
                        viewModel.publicProfileSearchState.value.busyUserIds.isEmpty() &&
                        viewModel.publicProfileSearchState.value.message == null
                }
                assertThat(viewModel.publicProfileSearchState.value.message).isNull()
            } finally {
                fixture.close()
            }
        }
    }

    private suspend fun withFixture(block: suspend (Fixture) -> Unit) {
        val socialRepository = SocialRepository(firestore)
        val viewerEmail = testEmail("viewer")
        val viewerUid = signInTestUser(viewerEmail)
        socialRepository.saveUserProfile(UserProfile(username = username("viewer")), viewerUid)
            .getOrThrow()
        socialRepository.setPublicProfileEnabled(true, viewerUid).getOrThrow()

        auth.signOut()
        val targetEmail = testEmail("target")
        val targetUid = signInTestUser(targetEmail)
        val targetUsername = username("target")
        socialRepository.saveUserProfile(UserProfile(username = targetUsername), targetUid)
            .getOrThrow()
        socialRepository.setPublicProfileEnabled(true, targetUid).getOrThrow()

        auth.signOut()
        signInTestUser(viewerEmail)
        socialRepository.setFollowing(targetUid, shouldFollow = true, userId = viewerUid)
            .getOrThrow()

        block(Fixture(socialRepository, viewerUid, targetUid, targetUsername))
    }

    private inner class Fixture(
        private val socialRepository: SocialRepository,
        val viewerUid: String,
        val targetUid: String,
        val targetUsername: String
    ) {
        val profile = PublicProfile(
            id = targetUid,
            userId = targetUid,
            username = targetUsername,
            usernameLower = targetUsername.lowercase(),
            discoverable = true
        )
        private val context = ApplicationProvider.getApplicationContext<Context>()
        private val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        private val localRepository = Repository(
            bibleSectionDao = database.bibleSectionDao(),
            verseNoteDao = database.verseNoteDao(),
            favoriteVerseDao = database.favoriteVerseDao(),
            recentChapterDao = database.recentChapterDao(),
            studyEventDao = database.studyEventDao(),
            context = context
        )
        private val viewModelStore = ViewModelStore()

        fun createViewModel(
            mutation: suspend (String, Boolean, String) -> Result<Unit>
        ): MainViewModel = MainViewModel(
            localRepository,
            socialRepository,
            publicFollowingMutation = mutation
        ).also { viewModelStore.put("public-following-action-concurrency", it) }

        suspend fun awaitReady(viewModel: MainViewModel) {
            awaitTimeout {
                viewModel.publicFeedPreferencesState.value.status == PublicFeedPreferencesStatus.READY &&
                    viewModel.publicAccountBlocksState.value.status == PublicAccountBlocksStatus.READY &&
                    viewModel.followingEntries.value.any { it.followedId == targetUid }
            }
        }

        fun close() {
            auth.signOut()
            viewModelStore.clear()
            database.close()
        }
    }

    private suspend fun CompletableDeferred<Unit>.awaitWithIdle() {
        awaitTimeout { isCompleted }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private suspend fun awaitState(
        viewModel: MainViewModel,
        predicate: (com.example.data.PublicProfileSearchState) -> Boolean
    ) = awaitTimeout { predicate(viewModel.publicProfileSearchState.value) }

    private suspend fun awaitTimeout(predicate: () -> Boolean) = withTimeout(TEST_TIMEOUT_MS) {
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return@withTimeout
            delay(POLL_INTERVAL_MS)
        }
    }

    private fun username(prefix: String): String =
        "$prefix${UUID.randomUUID().toString().replace("-", "").take(14)}"

    private fun testEmail(kind: String): String =
        "public-following-concurrency-$kind-${UUID.randomUUID()}@adora.test"

    private companion object {
        const val TEST_TIMEOUT_MS = 8_000L
        const val POLL_INTERVAL_MS = 25L
    }
}
