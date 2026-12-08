package com.example.ui

import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.base.FirestoreEmulatorTestBase
import com.example.data.AppDatabase
import com.example.data.PublicSocialActivity
import com.example.data.PublicSocialActivityStatus
import com.example.data.PublicSocialActivityType
import com.example.data.Repository
import com.example.data.SocialRepository
import com.example.data.UserProfile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicSocialActivityPaginationViewModelTest : FirestoreEmulatorTestBase() {
    @Test
    fun loadsOlderPrivateActivityMarksItReadAndClearsItWhenTheAccountChanges() = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val aliceEmail = testEmail("alice")
        val aliceUid = signInTestUser(aliceEmail)
        configurePublicProfile(socialRepository, aliceUid, "activityalice")
        val postId = socialRepository.createPublicPost("Publicación de actividad", aliceUid).getOrThrow()

        auth.signOut()
        val bobEmail = testEmail("bob")
        val bobUid = signInTestUser(bobEmail)
        configurePublicProfile(socialRepository, bobUid, "activitybob")
        val expectedActivityIds = withTimeout(TEST_TIMEOUT_MS) {
            buildSet {
                repeat(ACTIVITY_COUNT) { index ->
                    val commentId = socialRepository.createPublicPostComment(
                        postId,
                        "Comentario de paginación $index",
                        userId = bobUid
                    ).getOrThrow()
                    add(PublicSocialActivity.activityId(PublicSocialActivityType.COMMENT, commentId))
                }
            }
        }
        assertThat(expectedActivityIds).hasSize(ACTIVITY_COUNT)

        auth.signOut()
        signInTestUser(aliceEmail)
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
        val viewModelStore = ViewModelStore().apply { put("public-activity-pagination-test", viewModel) }
        val mainLooperPump = startMainLooperPump()
        try {
            val firstPage = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicSocialActivityState.first { state ->
                    state.status == PublicSocialActivityStatus.READY &&
                        state.items.size == PublicSocialActivity.PAGE_SIZE && state.hasMore
                }
            }
            val cursor = checkNotNull(firstPage.nextCursor)
            assertThat(firstPage.items.map { it.id }.toSet()).hasSize(PublicSocialActivity.PAGE_SIZE)
            assertThat(socialRepository.fetchOlderPublicSocialActivityPage(cursor, pageSize = 49).isFailure).isTrue()

            viewModel.markLoadedPublicSocialActivityRead()
            val firstPageRead = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicSocialActivityState.first { state ->
                    state.status == PublicSocialActivityStatus.READY && state.unreadCount == 0 &&
                        !state.isMarkingLoadedRead && state.busyIds.isEmpty()
                }
            }
            assertThat(firstPageRead.items).hasSize(PublicSocialActivity.PAGE_SIZE)
            val notYetLoadedPage = socialRepository.fetchOlderPublicSocialActivityPage(cursor).getOrThrow()
            assertThat(notYetLoadedPage.items).hasSize(1)
            assertThat(notYetLoadedPage.items.single().isUnread).isTrue()

            viewModel.loadMorePublicSocialActivity()
            val allPages = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicSocialActivityState.first { state ->
                    state.status == PublicSocialActivityStatus.READY &&
                        state.items.size == ACTIVITY_COUNT && !state.hasMore && !state.isLoadingMore
                }
            }
            assertThat(allPages.items.map { it.id }.toSet()).containsExactlyElementsIn(expectedActivityIds)
            assertThat(allPages.items.map { it.id }.toSet()).hasSize(allPages.items.size)
            assertThat(allPages.unreadCount).isEqualTo(1)

            viewModel.markLoadedPublicSocialActivityRead()
            val allLoadedRead = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicSocialActivityState.first { state ->
                    state.status == PublicSocialActivityStatus.READY && state.unreadCount == 0 &&
                        !state.isMarkingLoadedRead && state.busyIds.isEmpty()
                }
            }
            assertThat(allLoadedRead.items).hasSize(ACTIVITY_COUNT)
            val persistedOlderPage = socialRepository.fetchOlderPublicSocialActivityPage(cursor).getOrThrow()
            assertThat(persistedOlderPage.items.single().isUnread).isFalse()

            auth.signOut()
            val signedOut = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicSocialActivityState.first { it.status == PublicSocialActivityStatus.SIGNED_OUT }
            }
            assertThat(signedOut.items).isEmpty()
            assertThat(signedOut.hasMore).isFalse()

            signInTestUser(bobEmail)
            val secondAccountState = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicSocialActivityState.first { state ->
                    state.status == PublicSocialActivityStatus.READY && state.items.isEmpty()
                }
            }
            assertThat(secondAccountState.items.map { it.id }.toSet().intersect(expectedActivityIds)).isEmpty()
            assertThat(secondAccountState.nextCursor).isNull()
            assertThat(secondAccountState.hasMore).isFalse()
            assertThat(socialRepository.fetchOlderPublicSocialActivityPage(cursor).isFailure).isTrue()
        } finally {
            mainLooperPump.cancel()
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    private suspend fun configurePublicProfile(
        repository: SocialRepository,
        uid: String,
        namePrefix: String
    ) {
        repository.saveUserProfile(UserProfile(username = username(namePrefix)), uid).getOrThrow()
        repository.setPublicProfileEnabled(true, uid).getOrThrow()
    }

    private fun CoroutineScope.startMainLooperPump(): Job = launch {
        while (isActive) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(10)
        }
    }

    private fun username(prefix: String): String = "$prefix${UUID.randomUUID().toString().replace("-", "").take(12)}"
    private fun testEmail(label: String): String = "public-social-activity-$label-${UUID.randomUUID()}@adora.test"

    private companion object {
        const val ACTIVITY_COUNT = PublicSocialActivity.PAGE_SIZE + 1
        const val TEST_TIMEOUT_MS = 105_000L
    }
}
