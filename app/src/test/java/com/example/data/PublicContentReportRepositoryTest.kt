package com.example.data

import com.example.base.FirestoreEmulatorTestBase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.util.UUID

class PublicContentReportRepositoryTest : FirestoreEmulatorTestBase() {
    @Test
    fun submitsPrivateReportsForPostRootAndReplyOncePerAccountAndTarget() = runBlocking {
        val bobUid = signInTestUser("public-report-author-${UUID.randomUUID()}@quedadas.test")
        val repository = SocialRepository(firestore)
        val username = "report${UUID.randomUUID().toString().replace("-", "").take(16)}"
        repository.saveUserProfile(UserProfile(username = username), bobUid).getOrThrow()
        repository.setPublicProfileEnabled(true, bobUid).getOrThrow()
        val postId = repository.createPublicPost("Contenido público", bobUid).getOrThrow()
        val rootId = repository.createPublicPostComment(postId, "Comentario público", userId = bobUid).getOrThrow()
        val replyId = repository.createPublicPostComment(postId, "Respuesta pública", rootId, bobUid).getOrThrow()

        auth.signOut()
        val aliceUid = signInTestUser("public-report-viewer-${UUID.randomUUID()}@quedadas.test")

        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.submitPublicContentReport(
                PublicContentReportTarget.post(postId), PublicContentReportReason.SPAM, aliceUid
            ).getOrThrow()
        }).isEqualTo(PublicContentReportSubmission.SUBMITTED)
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.submitPublicContentReport(
                PublicContentReportTarget.post(postId), PublicContentReportReason.HATE, aliceUid
            ).getOrThrow()
        }).isEqualTo(PublicContentReportSubmission.ALREADY_SUBMITTED)
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.submitPublicContentReport(
                PublicContentReportTarget.comment(postId, rootId), PublicContentReportReason.HARASSMENT, aliceUid
            ).getOrThrow()
        }).isEqualTo(PublicContentReportSubmission.SUBMITTED)
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.submitPublicContentReport(
                PublicContentReportTarget.comment(postId, replyId, rootId), PublicContentReportReason.OTHER, aliceUid
            ).getOrThrow()
        }).isEqualTo(PublicContentReportSubmission.SUBMITTED)
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.submitPublicAccountReport(
                PublicAccountReportTarget(bobUid), PublicContentReportReason.HARASSMENT, aliceUid
            ).getOrThrow()
        }).isEqualTo(PublicContentReportSubmission.SUBMITTED)
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.submitPublicAccountReport(
                PublicAccountReportTarget(bobUid), PublicContentReportReason.SPAM, aliceUid
            ).getOrThrow()
        }).isEqualTo(PublicContentReportSubmission.ALREADY_SUBMITTED)

        val postReport = firestore.collection(PublicContentReport.COLLECTION).document(aliceUid)
            .collection(PublicContentReport.POSTS_SUBCOLLECTION).document(postId).get().await()
        assertThat(postReport.data?.keys).containsExactly("schemaVersion", "reporterId", "reason", "createdAt")
        assertThat(postReport.getString("reporterId")).isEqualTo(aliceUid)
        assertThat(postReport.getString("reason")).isEqualTo("SPAM")
        assertThat(postReport.get("createdAt")).isNotNull()
        val accountReport = firestore.collection(PublicContentReport.COLLECTION).document(aliceUid)
            .collection(PublicContentReport.ACCOUNTS_SUBCOLLECTION).document(bobUid).get().await()
        assertThat(accountReport.data?.keys).containsExactly("schemaVersion", "reporterId", "reason", "createdAt")
        assertThat(accountReport.getString("reporterId")).isEqualTo(aliceUid)
        assertThat(accountReport.getString("reason")).isEqualTo("HARASSMENT")
        assertThat(accountReport.get("createdAt")).isNotNull()

        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.submitPublicContentReport(
                PublicContentReportTarget.comment(postId, "bad-comment-id"), PublicContentReportReason.SPAM, aliceUid
            )
        }.isFailure).isTrue()
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.submitPublicContentReport(
                PublicContentReportTarget.post(postId), PublicContentReportReason.SPAM, bobUid
            )
        }.isFailure).isTrue()
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.submitPublicAccountReport(
                PublicAccountReportTarget("bad/account"), PublicContentReportReason.SPAM, aliceUid
            )
        }.isFailure).isTrue()
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.submitPublicAccountReport(
                PublicAccountReportTarget("missing-account"), PublicContentReportReason.SPAM, aliceUid
            )
        }.isFailure).isTrue()
    }

    private companion object {
        const val TEST_TIMEOUT_MS = 15_000L
    }
}
