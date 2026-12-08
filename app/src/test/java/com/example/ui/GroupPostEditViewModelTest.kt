package com.example.ui

import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.base.FirestoreEmulatorTestBase
import com.example.data.AppDatabase
import com.example.data.GroupFeedStatus
import com.example.data.GroupPostCommentsStatus
import com.example.data.Repository
import com.example.data.SocialRepository
import com.example.data.UserProfile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.robolectric.annotation.Config
import java.util.UUID

@Config(manifest = Config.NONE, sdk = [36])
class GroupPostEditViewModelTest : FirestoreEmulatorTestBase() {
    @Test
    fun ownGroupPostCanBeEditedWithoutChangingItsPositionOrCommentsAndSessionChangeClosesEditor(): Unit = runBlocking {
        val uid = signInTestUser(testEmail())
        val socialRepository = SocialRepository(firestore)
        val group = withTimeout(TEST_TIMEOUT_MS) {
            socialRepository.createGroupAtomic("Grupo de edición", uid, "Alice").getOrThrow()
        }
        val postId = withTimeout(TEST_TIMEOUT_MS) {
            socialRepository.createGroupPost(
                com.example.data.GroupPost(
                    authorId = uid,
                    authorName = "Alice",
                    groupId = group.id,
                    text = "Texto original"
                ),
                uid
            ).getOrThrow()
        }
        val commentId = withTimeout(TEST_TIMEOUT_MS) {
            socialRepository.createGroupPostComment(
                postId = postId,
                groupId = group.id,
                generationId = group.generationId,
                authorName = "Alice",
                text = "Comentario que debe seguir intacto",
                userId = uid
            ).getOrThrow()
        }
        socialRepository.saveUserProfile(
            UserProfile(
                username = "Alice",
                groupId = group.id,
                groupInviteCode = group.inviteCode,
                groupName = group.name
            ),
            uid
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
        val viewModel = MainViewModel(localRepository, socialRepository)
        val viewModelStore = ViewModelStore().apply { put("group-post-edit-test", viewModel) }
        try {
            val loadedState = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.groupFeedState.first { state ->
                    state.status == GroupFeedStatus.READY && state.posts.any { it.id == postId }
                }
            }
            val originalIds = loadedState.posts.map { it.id }
            val originalCreatedAt = loadedState.posts.single { it.id == postId }.createdAt

            viewModel.toggleGroupPostComments(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.groupPostCommentsStates.first { states ->
                    states[postId]?.status == GroupPostCommentsStatus.READY &&
                        states[postId]?.comments?.any { it.id == commentId } == true
                }
            }

            viewModel.beginEditGroupPost(postId)
            assertThat(viewModel.groupPostEditState.value.isOpen).isTrue()
            viewModel.updateGroupPostEditDraft("   ")
            viewModel.saveGroupPostEdit()
            assertThat(viewModel.groupPostEditState.value.isOpen).isTrue()
            assertThat(viewModel.groupPostEditState.value.message).isNotNull()
            assertThat(viewModel.groupFeedState.value.posts.single { it.id == postId }.text)
                .isEqualTo("Texto original")

            viewModel.updateGroupPostEditDraft("Texto corregido")
            viewModel.saveGroupPostEdit()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.groupFeedState.first { state ->
                    state.posts.any { it.id == postId && it.text == "Texto corregido" }
                }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.groupPostEditState.first { !it.isOpen }
            }
            assertThat(viewModel.groupFeedState.value.posts.map { it.id }).containsExactlyElementsIn(originalIds).inOrder()
            assertThat(viewModel.groupFeedState.value.posts.single { it.id == postId }.createdAt)
                .isEqualTo(originalCreatedAt)
            assertThat(viewModel.groupPostCommentsStates.value[postId]?.comments?.single { it.id == commentId }?.text)
                .isEqualTo("Comentario que debe seguir intacto")

            viewModel.beginEditGroupPost(postId)
            assertThat(viewModel.groupPostEditState.value.isOpen).isTrue()
            auth.signOut()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.groupPostEditState.first { !it.isOpen }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.groupFeedState.first { it.status == GroupFeedStatus.SIGNED_OUT }
            }
        } finally {
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    private fun testEmail(): String = "group-post-edit-${UUID.randomUUID()}@adora.test"

    private companion object {
        const val TEST_TIMEOUT_MS = 45_000L
    }
}
