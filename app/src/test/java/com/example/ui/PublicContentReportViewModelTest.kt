package com.example.ui

import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.base.FirestoreEmulatorTestBase
import com.example.data.AppDatabase
import com.example.data.PublicAccountBlocksStatus
import com.example.data.PublicAccountReportTarget
import com.example.data.PublicContentReportReason
import com.example.data.PublicContentReportSubmission
import com.example.data.PublicContentReportTarget
import com.example.data.PublicFeedStatus
import com.example.data.PublicPostCommentsStatus
import com.example.data.PublicProfileDetailStatus
import com.example.data.Repository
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
class PublicContentReportViewModelTest : FirestoreEmulatorTestBase() {
    @Test
    fun reportingUsesVisibleForeignContentDeduplicatesAndClearsOnSignOut(): Unit = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val bobEmail = "public-report-vm-author-${UUID.randomUUID()}@quedadas.test"
        val aliceEmail = "public-report-vm-viewer-${UUID.randomUUID()}@quedadas.test"
        val bobUid = signInTestUser(bobEmail)
        val bobName = "author${UUID.randomUUID().toString().replace("-", "").take(14)}"
        socialRepository.saveUserProfile(UserProfile(username = bobName), bobUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, bobUid).getOrThrow()
        val postId = socialRepository.createPublicPost("Publicación reportable", bobUid).getOrThrow()
        val commentId = socialRepository.createPublicPostComment(
            postId, "Comentario reportable", userId = bobUid
        ).getOrThrow()
        val replyId = socialRepository.createPublicPostComment(
            postId, "Respuesta reportable", commentId, bobUid
        ).getOrThrow()

        auth.signOut()
        val aliceUid = signInTestUser(aliceEmail)
        val aliceName = "viewer${UUID.randomUUID().toString().replace("-", "").take(14)}"
        socialRepository.saveUserProfile(UserProfile(username = aliceName), aliceUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, aliceUid).getOrThrow()
        val ownPostId = socialRepository.createPublicPost("Mi publicación", aliceUid).getOrThrow()
        socialRepository.setFollowing(bobUid, true, aliceUid).getOrThrow()

        auth.signOut()
        assertThat(signInTestUser(bobEmail)).isEqualTo(bobUid)
        val foreignCommentOnOwnPost = socialRepository.createPublicPostComment(
            ownPostId, "Comentario de otra persona", userId = bobUid
        ).getOrThrow()
        auth.signOut()
        assertThat(signInTestUser(aliceEmail)).isEqualTo(aliceUid)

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
        val viewModelStore = ViewModelStore().apply { put("reports-test", viewModel) }
        try {
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { state ->
                    state.status == PublicFeedStatus.READY &&
                        state.posts.any { it.id == postId } && state.posts.any { it.id == ownPostId }
                }
            }

            viewModel.openPublicContentReport(PublicContentReportTarget.post(ownPostId))
            assertThat(viewModel.publicContentReportState.value.target).isNull()

            val postTarget = PublicContentReportTarget.post(postId)
            viewModel.openPublicContentReport(postTarget)
            assertThat(viewModel.publicContentReportState.value.target).isEqualTo(postTarget)
            viewModel.selectPublicContentReportReason(PublicContentReportReason.SPAM)
            viewModel.submitPublicContentReport()
            val savedPostReport = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicContentReportState.first {
                    it.submission == PublicContentReportSubmission.SUBMITTED && !it.isSubmitting
                }
            }
            assertThat(savedPostReport.reason).isEqualTo(PublicContentReportReason.SPAM)

            viewModel.dismissPublicContentReport()
            viewModel.openPublicContentReport(postTarget)
            viewModel.selectPublicContentReportReason(PublicContentReportReason.HATE)
            viewModel.submitPublicContentReport()
            val duplicatePostReport = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicContentReportState.first {
                    it.submission == PublicContentReportSubmission.ALREADY_SUBMITTED && !it.isSubmitting
                }
            }
            assertThat(duplicatePostReport.target).isEqualTo(postTarget)

            viewModel.dismissPublicContentReport()
            viewModel.togglePublicPostComments(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.status == PublicPostCommentsStatus.READY &&
                        states[postId]?.comments?.any { it.id == commentId } == true
                }
            }
            val commentTarget = PublicContentReportTarget.comment(postId, commentId)
            viewModel.openPublicContentReport(commentTarget)
            assertThat(viewModel.publicContentReportState.value.target).isEqualTo(commentTarget)
            viewModel.selectPublicContentReportReason(PublicContentReportReason.HARASSMENT)
            viewModel.submitPublicContentReport()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicContentReportState.first {
                    it.submission == PublicContentReportSubmission.SUBMITTED && !it.isSubmitting
                }
            }

            viewModel.dismissPublicContentReport()
            val rootComment = viewModel.publicPostCommentsStates.value.getValue(postId).comments
                .first { it.id == commentId }
            viewModel.openPublicPostCommentThread(postId, rootComment)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.status == PublicPostCommentsStatus.READY &&
                        states[postId]?.parentComment?.id == commentId &&
                        states[postId]?.comments?.any { it.id == replyId } == true
                }
            }
            viewModel.openPublicContentReport(commentTarget)
            assertThat(viewModel.publicContentReportState.value.target).isEqualTo(commentTarget)
            viewModel.dismissPublicContentReport()
            val replyTarget = PublicContentReportTarget.comment(postId, replyId, commentId)
            viewModel.openPublicContentReport(replyTarget)
            assertThat(viewModel.publicContentReportState.value.target).isEqualTo(replyTarget)
            viewModel.selectPublicContentReportReason(PublicContentReportReason.OTHER)
            viewModel.submitPublicContentReport()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicContentReportState.first {
                    it.submission == PublicContentReportSubmission.SUBMITTED && !it.isSubmitting
                }
            }

            viewModel.dismissPublicContentReport()
            viewModel.togglePublicPostComments(ownPostId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[ownPostId]?.status == PublicPostCommentsStatus.READY &&
                        states[ownPostId]?.comments?.any { it.id == foreignCommentOnOwnPost } == true
                }
            }
            val foreignCommentTarget = PublicContentReportTarget.comment(ownPostId, foreignCommentOnOwnPost)
            viewModel.openPublicContentReport(foreignCommentTarget)
            assertThat(viewModel.publicContentReportState.value.target).isEqualTo(foreignCommentTarget)
            viewModel.selectPublicContentReportReason(PublicContentReportReason.HARASSMENT)
            viewModel.submitPublicContentReport()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicContentReportState.first {
                    it.submission == PublicContentReportSubmission.SUBMITTED && !it.isSubmitting
                }
            }

            viewModel.removePublicPostCommentAsPostAuthor(ownPostId, foreignCommentOnOwnPost)
            val moderatedComment = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[ownPostId]?.comments?.any {
                        it.id == foreignCommentOnOwnPost && it.isDeleted && it.removedBy == aliceUid
                    } == true
                }
            }.getValue(ownPostId).comments.single { it.id == foreignCommentOnOwnPost }
            assertThat(moderatedComment.authorId).isEqualTo(bobUid)

            viewModel.togglePublicPostComments(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.status == PublicPostCommentsStatus.READY &&
                        states[postId]?.comments?.any { it.id == commentId && !it.isDeleted } == true
                }
            }
            viewModel.removePublicPostCommentAsPostAuthor(postId, commentId)
            assertThat(viewModel.publicPostCommentsStates.value.getValue(postId).comments
                .single { it.id == commentId }.isDeleted).isFalse()

            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicAccountBlocksState.first { it.status == PublicAccountBlocksStatus.READY }
            }
            viewModel.openPublicProfileDetail(bobUid)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first {
                    it.targetUserId == bobUid && it.profile?.userId == bobUid &&
                        it.status in setOf(PublicProfileDetailStatus.READY, PublicProfileDetailStatus.EMPTY)
                }
            }
            viewModel.openPublicAccountReport(PublicAccountReportTarget("other-account"))
            assertThat(viewModel.publicAccountReportState.value.target).isNull()

            val accountTarget = PublicAccountReportTarget(bobUid)
            viewModel.openPublicAccountReport(accountTarget)
            assertThat(viewModel.publicAccountReportState.value.target).isEqualTo(accountTarget)
            viewModel.selectPublicAccountReportReason(PublicContentReportReason.HARASSMENT)
            viewModel.submitPublicAccountReport()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicAccountReportState.first {
                    it.submission == PublicContentReportSubmission.SUBMITTED && !it.isSubmitting
                }
            }

            viewModel.dismissPublicAccountReport()
            viewModel.openPublicAccountReport(accountTarget)
            viewModel.selectPublicAccountReportReason(PublicContentReportReason.SPAM)
            viewModel.submitPublicAccountReport()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicAccountReportState.first {
                    it.submission == PublicContentReportSubmission.ALREADY_SUBMITTED && !it.isSubmitting
                }
            }

            viewModel.closePublicProfileDetail()
            viewModel.openPublicProfileDetail(aliceUid)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first {
                    it.targetUserId == aliceUid && it.profile?.userId == aliceUid &&
                        it.status in setOf(PublicProfileDetailStatus.READY, PublicProfileDetailStatus.EMPTY)
                }
            }
            viewModel.openPublicAccountReport(PublicAccountReportTarget(aliceUid))
            assertThat(viewModel.publicAccountReportState.value.target).isNull()
            viewModel.closePublicProfileDetail()

            auth.signOut()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicContentReportState.first { it.target == null && it.submission == null }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicAccountReportState.first { it.target == null && it.submission == null }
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

    private companion object {
        const val TEST_TIMEOUT_MS = 45_000L
    }
}
