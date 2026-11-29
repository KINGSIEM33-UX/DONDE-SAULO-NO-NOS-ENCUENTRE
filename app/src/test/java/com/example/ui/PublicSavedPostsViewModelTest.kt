package com.example.ui

import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.base.FirestoreEmulatorTestBase
import com.example.data.AppDatabase
import com.example.data.PublicFeedStatus
import com.example.data.Repository
import com.example.data.SavedPostsStatus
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
class PublicSavedPostsViewModelTest : FirestoreEmulatorTestBase() {
    @Test
    fun saveAppearsInPrivateListCanBeRemovedAndClearsOnSignOut() = runBlocking {
        val uid = signInTestUser("saved-posts-vm-${UUID.randomUUID()}@adora.test")
        val socialRepository = SocialRepository(firestore)
        val username = "savevm${UUID.randomUUID().toString().replace("-", "").take(14)}"
        socialRepository.saveUserProfile(UserProfile(username = username), uid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, uid).getOrThrow()
        val postId = socialRepository.createPublicPost("Publicación para guardar", uid).getOrThrow()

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
        val viewModelStore = ViewModelStore().apply { put("saved-posts-test", viewModel) }
        try {
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { state ->
                    state.status == PublicFeedStatus.READY && state.posts.any { it.id == postId }
                }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { it.status == SavedPostsStatus.EMPTY }
            }

            viewModel.loadPublicPostSaved(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostSaveStates.first { it[postId]?.status == PublicPostSaveStatus.READY }
            }
            viewModel.togglePublicPostSaved(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { state ->
                    state.items.any { it.postId == postId && it.post?.id == postId }
                }
            }
            assertThat(viewModel.publicPostSaveStates.value[postId]?.isSaved).isTrue()

            viewModel.removeSavedPublicPost(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { state ->
                    state.items.none { it.postId == postId } && state.status == SavedPostsStatus.EMPTY
                }
            }
            assertThat(viewModel.publicPostSaveStates.value[postId]?.isSaved).isFalse()

            auth.signOut()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { it.status == SavedPostsStatus.SIGNED_OUT }
            }
            assertThat(viewModel.publicPostSaveStates.value).isEmpty()
        } finally {
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    private companion object {
        const val TEST_TIMEOUT_MS = 45_000L
    }
}
