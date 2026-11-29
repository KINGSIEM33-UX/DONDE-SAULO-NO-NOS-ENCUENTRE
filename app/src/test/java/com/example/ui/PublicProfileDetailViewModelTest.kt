package com.example.ui

import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.base.FirestoreEmulatorTestBase
import com.example.data.AppDatabase
import com.example.data.PublicContentReportReason
import com.example.data.PublicContentReportSubmission
import com.example.data.PublicContentReportTarget
import com.example.data.PublicFeedStatus
import com.example.data.PublicPostCommentsStatus
import com.example.data.PublicProfileDetailStatus
import com.example.data.Repository
import com.example.data.SavedPostsStatus
import com.example.data.SocialRepository
import com.example.data.UserProfile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
class PublicProfileDetailViewModelTest : FirestoreEmulatorTestBase() {
    @Test
    fun nonFollowedProfilePostsSupportExistingActionsAndClearWhenPageCloses() = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val viewerEmail = testEmail("viewer")
        val viewerUid = signInTestUser(viewerEmail)
        socialRepository.saveUserProfile(UserProfile(username = username("viewer")), viewerUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, viewerUid).getOrThrow()

        auth.signOut()
        val authorUid = signInTestUser(testEmail("author"))
        socialRepository.saveUserProfile(UserProfile(username = username("author")), authorUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, authorUid).getOrThrow()
        val postId = socialRepository.createPublicPost("Publicación de un perfil no seguido", authorUid).getOrThrow()
        val commentId = socialRepository.createPublicPostComment(postId, "Comentario público de prueba", userId = authorUid).getOrThrow()

        auth.signOut()
        signInTestUser(viewerEmail)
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
        val viewModelStore = ViewModelStore().apply { put("public-profile-detail-test", viewModel) }
        try {
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { it.status == PublicFeedStatus.EMPTY }
            }
            viewModel.openPublicProfileDetail(authorUid)
            val detail = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { state ->
                    state.targetUserId == authorUid && state.status == PublicProfileDetailStatus.READY &&
                        state.posts.any { it.id == postId }
                }
            }
            assertThat(detail.profile?.userId).isEqualTo(authorUid)
            assertThat(viewModel.publicFeedState.value.posts.map { it.id }).doesNotContain(postId)
            assertThat(viewModel.followingEntries.value.map { it.followedId }).doesNotContain(authorUid)

            viewModel.beginEditPublicPost(detail.posts.single { it.id == postId })
            assertThat(viewModel.publicPostEditState.value.isOpen).isFalse()

            viewModel.loadPublicPostLike(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostLikeStates.first { it[postId]?.status == PublicPostLikeStatus.READY }
            }
            viewModel.togglePublicPostLike(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostLikeStates.first { it[postId]?.isLiked == true && it[postId]?.isSaving == false }
            }

            viewModel.togglePublicPostComments(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.status == PublicPostCommentsStatus.READY &&
                        states[postId]?.comments?.any { it.id == commentId } == true
                }
            }

            viewModel.loadPublicPostSaved(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostSaveStates.first { it[postId]?.status == PublicPostSaveStatus.READY }
            }
            viewModel.togglePublicPostSaved(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { state ->
                    state.status == SavedPostsStatus.READY && state.items.any { it.postId == postId && it.post?.id == postId }
                }
            }
            viewModel.removeSavedPublicPost(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { state ->
                    state.status == SavedPostsStatus.EMPTY && state.items.none { it.postId == postId }
                }
            }

            val reportTarget = PublicContentReportTarget.post(postId)
            viewModel.openPublicContentReport(reportTarget)
            assertThat(viewModel.publicContentReportState.value.target).isEqualTo(reportTarget)
            viewModel.selectPublicContentReportReason(PublicContentReportReason.SPAM)
            viewModel.submitPublicContentReport()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicContentReportState.first {
                    it.submission == PublicContentReportSubmission.SUBMITTED && !it.isSubmitting
                }
            }
            viewModel.dismissPublicContentReport()
            viewModel.openPublicContentReport(reportTarget)
            assertThat(viewModel.publicContentReportState.value.target).isEqualTo(reportTarget)

            viewModel.openPublicProfileDetail(viewerUid)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first {
                    it.targetUserId == viewerUid && it.status == PublicProfileDetailStatus.EMPTY
                }
            }
            assertThat(viewModel.publicPostLikeStates.value).doesNotContainKey(postId)
            assertThat(viewModel.publicPostSaveStates.value).doesNotContainKey(postId)
            assertThat(viewModel.publicPostCommentsStates.value).doesNotContainKey(postId)
            assertThat(viewModel.publicContentReportState.value.target).isNull()
            viewModel.openPublicContentReport(reportTarget)
            viewModel.togglePublicPostComments(postId)
            assertThat(viewModel.publicContentReportState.value.target).isNull()
            assertThat(viewModel.publicPostCommentsStates.value).doesNotContainKey(postId)

            val ownPostId = socialRepository.createPublicPost("Mi publicación de prueba", viewerUid).getOrThrow()
            val ownPostState = awaitProfileState(viewModel) { state ->
                state.targetUserId == viewerUid && state.posts.any { it.id == ownPostId }
            }
            val ownPost = ownPostState.posts.single { it.id == ownPostId }
            viewModel.beginEditPublicPost(ownPost)
            assertThat(viewModel.publicPostEditState.value.isOpen).isTrue()
            viewModel.updatePublicPostEditDraft("Mi publicación corregida")
            viewModel.savePublicPostEdit()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { state ->
                    state.posts.any { it.id == ownPostId && it.text == "Mi publicación corregida" }
                }
            }
            viewModel.deletePublicPost(ownPostId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { state ->
                    state.posts.none { it.id == ownPostId } && state.actionMessage == "Publicación eliminada."
                }
            }

            viewModel.openPublicProfileDetail(authorUid)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { it.status == PublicProfileDetailStatus.READY }
            }
            viewModel.loadPublicPostLike(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostLikeStates.first { it[postId]?.status == PublicPostLikeStatus.READY }
            }
            viewModel.closePublicProfileDetail()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { it.status == PublicProfileDetailStatus.CLOSED }
            }
            assertThat(viewModel.publicPostLikeStates.value).doesNotContainKey(postId)
            assertThat(viewModel.publicPostSaveStates.value).doesNotContainKey(postId)
            assertThat(viewModel.publicPostCommentsStates.value).doesNotContainKey(postId)

            viewModel.openPublicProfileDetail(authorUid)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { it.status == PublicProfileDetailStatus.READY }
            }
            auth.signOut()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { it.status == PublicProfileDetailStatus.CLOSED }
            }
            assertThat(viewModel.publicProfileDetailState.value.posts).isEmpty()
        } finally {
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    private fun username(prefix: String): String = "$prefix${UUID.randomUUID().toString().replace("-", "").take(14)}"
    private fun testEmail(kind: String): String = "public-profile-detail-$kind-${UUID.randomUUID()}@adora.test"

    private suspend fun awaitProfileState(
        viewModel: MainViewModel,
        predicate: (com.example.data.PublicProfileDetailState) -> Boolean
    ) = withTimeout(TEST_TIMEOUT_MS) {
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val state = viewModel.publicProfileDetailState.value
            if (predicate(state)) return@withTimeout state
            delay(100)
        }
        error("Unreachable")
    }

    private companion object {
        const val TEST_TIMEOUT_MS = 45_000L
    }
}
