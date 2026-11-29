package com.example.ui

import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.base.FirestoreEmulatorTestBase
import com.example.data.AppDatabase
import com.example.data.Repository
import com.example.data.SocialRepository
import com.example.data.UserProfile
import com.example.data.PublicFeedStatus
import com.example.data.PublicPostCommentsStatus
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
class PublicPostCommentsViewModelLifecycleTest : FirestoreEmulatorTestBase() {
    @Test
    fun publishingWorksAndChangingSessionClearsTheOpenCommentsConversation(): Unit = runBlocking {
        val uid = signInTestUser("public-comments-vm-${UUID.randomUUID()}@quedadas.test")
        val socialRepository = SocialRepository(firestore)
        val username = "vm${UUID.randomUUID().toString().replace("-", "").take(16)}"
        socialRepository.saveUserProfile(UserProfile(username = username), uid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, uid).getOrThrow()
        val postId = socialRepository.createPublicPost("Publicación de prueba ViewModel", uid).getOrThrow()
        val seededCommentIds = (0 until 22).map { index ->
            socialRepository.createPublicPostComment(postId, "Comentario de inicio $index", userId = uid).getOrThrow()
        }.toSet()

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
        val viewModelStore = ViewModelStore().apply { put("comments-test", viewModel) }
        try {
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { state ->
                    state.status == PublicFeedStatus.READY && state.posts.any { it.id == postId }
                }
            }
            viewModel.togglePublicPostComments(postId)
            val opened = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.status == PublicPostCommentsStatus.READY &&
                        states[postId]?.comments?.size == 20 && states[postId]?.hasMore == true
                }
            }
            assertThat(opened.getValue(postId).comments.map { it.id }.toSet()).hasSize(20)
            viewModel.loadMorePublicPostComments(postId)
            val paged = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.comments?.size == 22 && states[postId]?.hasMore == false &&
                        states[postId]?.isLoadingMore == false
                }
            }
            assertThat(paged.getValue(postId).comments.map { it.id }.toSet()).containsAtLeastElementsIn(seededCommentIds)

            val realtimeCommentId = socialRepository.createPublicPostComment(
                postId,
                "Comentario que llega durante la paginación",
                userId = uid
            ).getOrThrow()
            val afterRealtimeInsert = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.comments?.any { it.id == realtimeCommentId } == true &&
                        states[postId]?.comments?.size == 23
                }
            }
            assertThat(afterRealtimeInsert.getValue(postId).comments.map { it.id }.toSet())
                .containsAtLeastElementsIn(seededCommentIds + realtimeCommentId)
            assertThat(afterRealtimeInsert.getValue(postId).comments.map { it.id }.toSet())
                .hasSize(afterRealtimeInsert.getValue(postId).comments.size)

            val oldest = afterRealtimeInsert.getValue(postId).comments.last()
            viewModel.beginEditPublicPostComment(postId, oldest.id)
            viewModel.updatePublicPostCommentEditDraft(postId, "Comentario antiguo editado")
            viewModel.saveEditPublicPostComment(postId, oldest.id)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.editingCommentId == null &&
                        states[postId]?.comments?.any { it.id == oldest.id && it.text == "Comentario antiguo editado" } == true
                }
            }
            val afterEditTriggerId = socialRepository.createPublicPostComment(
                postId, "Disparar actualización tras editar", userId = uid
            ).getOrThrow()
            val afterEditRealtime = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.comments?.any { it.id == afterEditTriggerId } == true
                }
            }
            assertThat(afterEditRealtime.getValue(postId).comments.single { it.id == oldest.id }.text)
                .isEqualTo("Comentario antiguo editado")

            viewModel.softDeletePublicPostComment(postId, oldest.id)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.comments?.any { it.id == oldest.id && it.isDeleted } == true
                }
            }
            val afterDeleteTriggerId = socialRepository.createPublicPostComment(
                postId, "Disparar actualización tras retirar", userId = uid
            ).getOrThrow()
            val afterDeleteRealtime = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.comments?.any { it.id == afterDeleteTriggerId } == true
                }
            }
            assertThat(afterDeleteRealtime.getValue(postId).comments.single { it.id == oldest.id }.isDeleted).isTrue()
            assertThat(afterDeleteRealtime.getValue(postId).comments.single { it.id == oldest.id }.text).isEmpty()

            viewModel.updatePublicPostCommentDraft(postId, "Comentario enviado desde ViewModel")
            viewModel.publishPublicPostComment(postId)
            val published = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.comments?.any { it.text == "Comentario enviado desde ViewModel" } == true &&
                        states[postId]?.draft.isNullOrEmpty()
                }
            }
            assertThat(published.getValue(postId).comments).hasSize(26)
            assertThat(published.getValue(postId).comments.map { it.id }.toSet()).hasSize(26)

            auth.signOut()
            val cleared = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { it.isEmpty() }
            }
            assertThat(cleared).isEmpty()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { it.status == PublicFeedStatus.SIGNED_OUT }
            }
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
