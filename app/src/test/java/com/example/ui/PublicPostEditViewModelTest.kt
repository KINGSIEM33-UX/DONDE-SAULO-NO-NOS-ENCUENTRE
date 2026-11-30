package com.example.ui

import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.base.FirestoreEmulatorTestBase
import com.example.data.AppDatabase
import com.example.data.PublicFeedStatus
import com.example.data.PublicPostCommentsStatus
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
class PublicPostEditViewModelTest : FirestoreEmulatorTestBase() {
    @Test
    fun ownSavedPostCanBeEditedWithoutChangingIdentityAndForeignPostCannot(): Unit = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val ownerEmail = testEmail("owner")
        val ownerUid = signInTestUser(ownerEmail)
        val ownerName = username("owner")
        socialRepository.saveUserProfile(UserProfile(username = ownerName), ownerUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, ownerUid).getOrThrow()
        val postId = socialRepository.createPublicPost("Original public text", ownerUid).getOrThrow()
        val commentId = socialRepository.createPublicPostComment(postId, "Existing comment", userId = ownerUid).getOrThrow()

        auth.signOut()
        val foreignUid = signInTestUser(testEmail("foreign"))
        val foreignName = username("foreign")
        socialRepository.saveUserProfile(UserProfile(username = foreignName), foreignUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, foreignUid).getOrThrow()
        val foreignPostId = socialRepository.createPublicPost("Foreign public text", foreignUid).getOrThrow()

        auth.signOut()
        signInTestUser(ownerEmail)
        socialRepository.setOwnPublicPostSaved(postId, true).getOrThrow()
        socialRepository.setOwnPublicPostSaved(foreignPostId, true).getOrThrow()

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
        val viewModelStore = ViewModelStore().apply { put("public-post-edit-test", viewModel) }
        try {
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { state ->
                    state.status == PublicFeedStatus.READY && state.posts.any { it.id == postId }
                }
            }
            val loadedSavedPosts = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { state ->
                    state.status == SavedPostsStatus.READY &&
                        state.items.any { it.postId == postId && it.post != null } &&
                        state.items.any { it.postId == foreignPostId && it.post != null }
                }
            }.items
            val ownSavedPost = loadedSavedPosts.single { it.postId == postId }.post!!
            val foreignSavedPost = loadedSavedPosts.single { it.postId == foreignPostId }.post!!
            val originalFeedIds = viewModel.publicFeedState.value.posts.map { it.id }
            val originalCreatedAt = ownSavedPost.createdAt

            viewModel.beginEditPublicPost(foreignSavedPost)
            assertThat(viewModel.publicPostEditState.value.isOpen).isFalse()

            viewModel.togglePublicPostComments(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.status == PublicPostCommentsStatus.READY &&
                        states[postId]?.comments?.any { it.id == commentId } == true
                }
            }
            viewModel.beginEditPublicPost(ownSavedPost)
            assertThat(viewModel.publicPostEditState.value.draft).isEqualTo("Original public text")
            viewModel.updatePublicPostEditDraft("   ")
            viewModel.savePublicPostEdit()
            assertThat(viewModel.publicPostEditState.value.isOpen).isTrue()
            assertThat(viewModel.publicPostEditState.value.message).isNotNull()
            assertThat(viewModel.publicFeedState.value.posts.single { it.id == postId }.text)
                .isEqualTo("Original public text")

            viewModel.updatePublicPostEditDraft("Corrected public text")
            viewModel.savePublicPostEdit()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { state ->
                    state.posts.any { it.id == postId && it.text == "Corrected public text" }
                }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { state ->
                    state.items.any { it.postId == postId && it.post?.text == "Corrected public text" }
                }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostEditState.first { !it.isOpen }
            }
            assertThat(viewModel.publicFeedState.value.posts.map { it.id }).containsExactlyElementsIn(originalFeedIds).inOrder()
            assertThat(viewModel.publicFeedState.value.posts.single { it.id == postId }.createdAt).isEqualTo(originalCreatedAt)
            assertThat(viewModel.publicPostCommentsStates.value[postId]?.comments?.single { it.id == commentId }?.text)
                .isEqualTo("Existing comment")

            viewModel.beginEditPublicPost(viewModel.savedPostsState.value.items.single { it.postId == postId }.post!!)
            assertThat(viewModel.publicPostEditState.value.isOpen).isTrue()
            auth.signOut()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostEditState.first { !it.isOpen }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { it.status == PublicFeedStatus.SIGNED_OUT }
            }
        } finally {
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    private fun username(prefix: String): String = "$prefix${UUID.randomUUID().toString().replace("-", "").take(14)}"
    private fun testEmail(suffix: String): String = "public-post-edit-vm-$suffix-${UUID.randomUUID()}@adora.test"

    private companion object {
        const val TEST_TIMEOUT_MS = 45_000L
    }
}
