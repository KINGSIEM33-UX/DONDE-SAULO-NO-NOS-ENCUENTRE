package com.example.data

import com.google.common.truth.Truth.assertThat
import com.google.firebase.firestore.FieldValue
import org.junit.Assert.assertThrows
import org.junit.Test

class PublicContentReportTest {
    private val reporterId = "alice_123"
    private val postId = "public_post_${"a".repeat(32)}"
    private val rootId = "public_comment_${"b".repeat(32)}"
    private val replyId = "public_comment_${"c".repeat(32)}"

    @Test
    fun reportTargetsValidatePostRootCommentAndReplyPaths() {
        assertThat(PublicContentReportTarget.post(postId).isValid()).isTrue()
        assertThat(PublicContentReportTarget.comment(postId, rootId).isValid()).isTrue()
        assertThat(PublicContentReportTarget.comment(postId, replyId, rootId).isValid()).isTrue()
        assertThat(PublicContentReportTarget.post("public_post_${"A".repeat(32)}").isValid()).isFalse()
        assertThat(PublicContentReportTarget.comment(postId, "comment_bad").isValid()).isFalse()
        assertThat(PublicContentReportTarget.comment(postId, replyId, "bad-parent").isValid()).isFalse()
        assertThat(PublicContentReportTarget.comment(postId, rootId, rootId).isValid()).isFalse()
        assertThat(PublicContentReportTarget(postId, commentId = null, parentCommentId = rootId).isValid()).isFalse()
    }

    @Test
    fun accountReportTargetsAcceptOnlyFirestoreSafeAccountIds() {
        assertThat(PublicAccountReportTarget("alice_123").isValid()).isTrue()
        assertThat(PublicAccountReportTarget("user-123").isValid()).isTrue()
        assertThat(PublicAccountReportTarget("").isValid()).isFalse()
        assertThat(PublicAccountReportTarget("bad/account").isValid()).isFalse()
        assertThat(PublicAccountReportTarget("user with spaces").isValid()).isFalse()
        assertThat(PublicAccountReportTarget("x".repeat(129)).isValid()).isFalse()
    }

    @Test
    fun reportPayloadContainsOnlyPrivateIdentityReasonAndServerTimestamp() {
        val payload = PublicContentReport.toCreateMap(reporterId, PublicContentReportReason.HARASSMENT)
        assertThat(payload.keys).containsExactly("schemaVersion", "reporterId", "reason", "createdAt")
        assertThat(payload["schemaVersion"]).isEqualTo(PublicContentReport.CURRENT_SCHEMA_VERSION)
        assertThat(payload["reporterId"]).isEqualTo(reporterId)
        assertThat(payload["reason"]).isEqualTo("HARASSMENT")
        assertThat(payload["createdAt"]).isEqualTo(FieldValue.serverTimestamp())
        assertThat(PublicContentReportReason.entries.map { it.name }).containsExactly(
            "SPAM", "HARASSMENT", "HATE", "VIOLENCE", "SEXUAL_CONTENT", "SELF_HARM", "OTHER"
        ).inOrder()
        assertThat(PublicContentReportReason.fromWireValue("SPAM")).isEqualTo(PublicContentReportReason.SPAM)
        assertThat(PublicContentReportReason.fromWireValue("not-a-reason")).isNull()
    }

    @Test
    fun reportPayloadRejectsInvalidReporterIds() {
        assertThrows(IllegalArgumentException::class.java) {
            PublicContentReport.toCreateMap("bad/uid", PublicContentReportReason.OTHER)
        }
    }
}
