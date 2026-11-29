package com.example.ui

import android.content.Context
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
class SavedPublicCommentsViewModelTest : FirestoreEmulatorTestBase() {
    @Test
    fun savedOnlyPostCanOpenThreadsReportContentAndClearsWhenRemovedOrSignedOut(): Unit = runBlocking {
        val suffix = UUID.randomUUID().toString()
        val authorEmail = "saved-comments-author-$suffix@adora.test"
        val viewerEmail = "saved-comments-viewer-$suffix@adora.test"
        val socialRepository = SocialRepository(firestore)

        val authorUid = signInTestUser(authorEmail)
        val authorName = "author${suffix.replace("-", "").take(12)}"
        socialRepository.saveUserProfile(UserProfile(username = authorName), authorUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, authorUid).getOrThrow()
        val savedOnlyPostId = socialRepository.createPublicPost("Post visible only because it is saved", authorUid).getOrThrow()
        val rootCommentId = socialRepository.createPublicPostComment(
            savedOnlyPostId,
            "Foreign root comment",
            userId = authorUid
        ).getOrThrow()
        val replyId = socialRepository.createPublicPostComment(
            savedOnlyPostId,
            "Foreign reply",
            parentCommentId = rootCommentId,
            userId = authorUid
        ).getOrThrow()

        auth.signOut()
        val viewerUid = signInTestUser(viewerEmail)
        val viewerName = "viewer${suffix.replace("-", "").take(12)}"
        socialRepository.saveUserProfile(UserProfile(username = viewerName), viewerUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, viewerUid).getOrThrow()
        socialRepository.setOwnPublicPostSaved(savedOnlyPostId, true).getOrThrow()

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
        val viewModelStore = ViewModelStore().apply { put("saved-comments-test", viewModel) }
        try {
            val savedReady = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { state ->
                    state.status == SavedPostsStatus.READY &&
                        state.items.any { it.postId == savedOnlyPostId && it.post?.id == savedOnlyPostId }
                }
            }
            assertThat(savedReady.items.single { it.postId == savedOnlyPostId }.post?.authorId)
                .isEqualTo(authorUid)
            viewModel.retrySavedPublicPosts()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { state ->
                    state.status == SavedPostsStatus.READY &&
                        state.items.any { it.postId == savedOnlyPostId && it.post?.id == savedOnlyPostId }
                }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { state ->
                    state.status == PublicFeedStatus.EMPTY && state.posts.none { it.id == savedOnlyPostId }
                }
            }

            viewModel.togglePublicPostComments(savedOnlyPostId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[savedOnlyPostId]?.status == PublicPostCommentsStatus.READY &&
                        states[savedOnlyPostId]?.parentComment == null &&
                        states[savedOnlyPostId]?.comments?.any { it.id == rootCommentId } == true
                }
            }
            val rootComment = viewModel.publicPostCommentsStates.value.getValue(savedOnlyPostId)
                .comments.single { it.id == rootCommentId }

            reportAndAssertSubmitted(
                viewModel,
                PublicContentReportTarget.post(savedOnlyPostId),
                PublicContentReportReason.SPAM
            )
            viewModel.dismissPublicContentReport()
            reportAndAssertSubmitted(
                viewModel,
                PublicContentReportTarget.comment(savedOnlyPostId, rootCommentId),
                PublicContentReportReason.HARASSMENT
            )

            viewModel.dismissPublicContentReport()
            viewModel.openPublicPostCommentThread(savedOnlyPostId, rootComment)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[savedOnlyPostId]?.status == PublicPostCommentsStatus.READY &&
                        states[savedOnlyPostId]?.parentComment?.id == rootCommentId &&
                        states[savedOnlyPostId]?.comments?.any { it.id == replyId } == true
                }
            }
            reportAndAssertSubmitted(
                viewModel,
                PublicContentReportTarget.comment(savedOnlyPostId, replyId, rootCommentId),
                PublicContentReportReason.OTHER
            )

            viewModel.dismissPublicContentReport()
            viewModel.returnToPublicPostComments(savedOnlyPostId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[savedOnlyPostId]?.parentComment == null &&
                        states[savedOnlyPostId]?.comments?.any { it.id == rootCommentId } == true
                }
            }
            viewModel.updatePublicPostCommentDraft(savedOnlyPostId, "My own comment")
            viewModel.publishPublicPostComment(savedOnlyPostId)
            val ownCommentId = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[savedOnlyPostId]?.comments?.any {
                        it.authorId == viewerUid && it.text == "My own comment"
                    } == true
                }
            }.let {
                viewModel.publicPostCommentsStates.value.getValue(savedOnlyPostId).comments
                    .first { it.authorId == viewerUid && it.text == "My own comment" }.id
            }
            val ownCommentTarget = PublicContentReportTarget.comment(savedOnlyPostId, ownCommentId)
            viewModel.openPublicContentReport(ownCommentTarget)
            assertThat(viewModel.publicContentReportState.value.target).isNull()

            viewModel.openPublicContentReport(PublicContentReportTarget.post(savedOnlyPostId))
            assertThat(viewModel.publicContentReportState.value.target).isNotNull()
            viewModel.retrySavedPublicPosts()
            assertThat(viewModel.publicPostCommentsStates.value).isEmpty()
            assertThat(viewModel.publicContentReportState.value.target).isNull()
            viewModel.togglePublicPostComments(savedOnlyPostId)
            assertThat(viewModel.publicPostCommentsStates.value).isEmpty()
            viewModel.openPublicContentReport(PublicContentReportTarget.post(savedOnlyPostId))
            assertThat(viewModel.publicContentReportState.value.target).isNull()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { state ->
                    state.status == SavedPostsStatus.READY &&
                        state.items.any { it.postId == savedOnlyPostId && it.post?.id == savedOnlyPostId }
                }
            }
            viewModel.togglePublicPostComments(savedOnlyPostId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[savedOnlyPostId]?.status == PublicPostCommentsStatus.READY &&
                        states[savedOnlyPostId]?.comments?.any { it.id == rootCommentId } == true
                }
            }
            viewModel.openPublicContentReport(PublicContentReportTarget.post(savedOnlyPostId))
            assertThat(viewModel.publicContentReportState.value.target)
                .isEqualTo(PublicContentReportTarget.post(savedOnlyPostId))
            socialRepository.setOwnPublicPostSaved(savedOnlyPostId, false).getOrThrow()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { it.status == SavedPostsStatus.EMPTY }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { it.isEmpty() }
            }
            assertThat(viewModel.publicContentReportState.value.target).isNull()

            auth.signOut()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { it.status == SavedPostsStatus.SIGNED_OUT }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { it.status == PublicFeedStatus.SIGNED_OUT }
            }
            assertThat(viewModel.publicPostCommentsStates.value).isEmpty()
            assertThat(viewModel.publicContentReportState.value.target).isNull()
        } finally {
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    private suspend fun reportAndAssertSubmitted(
        viewModel: MainViewModel,
        target: PublicContentReportTarget,
        reason: PublicContentReportReason
    ) {
        viewModel.openPublicContentReport(target)
        assertThat(viewModel.publicContentReportState.value.target).isEqualTo(target)
        viewModel.selectPublicContentReportReason(reason)
        viewModel.submitPublicContentReport()
        withTimeout(TEST_TIMEOUT_MS) {
            viewModel.publicContentReportState.first {
                it.submission == PublicContentReportSubmission.SUBMITTED && !it.isSubmitting
            }
        }
        assertThat(viewModel.publicContentReportState.value.reason).isEqualTo(reason)
    }

    private companion object {
        const val TEST_TIMEOUT_MS = 45_000L
    }
}
