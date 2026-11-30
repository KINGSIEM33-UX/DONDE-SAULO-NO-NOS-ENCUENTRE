package com.example.data

import com.google.common.truth.Truth.assertThat
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import org.junit.Assert.assertThrows
import org.junit.Test

class PublicSocialActivityTest {
    private val postId = "public_post_${"a".repeat(32)}"
    private val commentId = "public_comment_${"b".repeat(32)}"
    private val parentCommentId = "public_comment_${"c".repeat(32)}"
    private val createdAt = Timestamp(100, 0)

    private fun validCommentActivity(): PublicSocialActivity = PublicSocialActivity(
        id = PublicSocialActivity.activityId(PublicSocialActivityType.COMMENT, commentId),
        schemaVersion = PublicSocialActivity.SCHEMA_VERSION,
        targetId = "alice_123",
        actorId = "bob_456",
        actorName = "Bob",
        type = PublicSocialActivityType.COMMENT,
        postAuthorId = "alice_123",
        postId = postId,
        commentId = commentId,
        parentCommentId = "",
        createdAt = createdAt,
        readAt = null
    )

    private fun storedFields(
        activity: PublicSocialActivity = validCommentActivity()
    ): Map<String, Any?> = mapOf(
        "schemaVersion" to activity.schemaVersion,
        "targetId" to activity.targetId,
        "actorId" to activity.actorId,
        "actorName" to activity.actorName,
        "type" to activity.type.wireValue,
        "postAuthorId" to activity.postAuthorId,
        "postId" to activity.postId,
        "commentId" to activity.commentId,
        "parentCommentId" to activity.parentCommentId,
        "createdAt" to activity.createdAt,
        "readAt" to activity.readAt
    )

    @Test
    fun activityIdsAreDeterministicAndDifferentForCommentsAndReplies() {
        val commentActivityId = PublicSocialActivity.activityId(
            PublicSocialActivityType.COMMENT,
            commentId
        )
        val replyActivityId = PublicSocialActivity.activityId(
            PublicSocialActivityType.REPLY,
            commentId,
            parentCommentId
        )

        assertThat(commentActivityId).isEqualTo("public_activity_comment_$commentId")
        assertThat(replyActivityId).isEqualTo("public_activity_reply_${parentCommentId}_$commentId")
        assertThat(commentActivityId).isNotEqualTo(replyActivityId)
        assertThat(PublicSocialActivityType.fromWireValue("COMMENT"))
            .isEqualTo(PublicSocialActivityType.COMMENT)
        assertThat(PublicSocialActivityType.fromWireValue("FOLLOW")).isNull()
    }

    @Test
    fun validCommentAndReplyEventsBelongOnlyToTheirRecipient() {
        val comment = validCommentActivity()
        val reply = comment.copy(
            id = PublicSocialActivity.activityId(
                PublicSocialActivityType.REPLY,
                commentId,
                parentCommentId
            ),
            targetId = "carol_789",
            type = PublicSocialActivityType.REPLY,
            parentCommentId = parentCommentId
        )

        assertThat(comment.belongsTo("alice_123")).isTrue()
        assertThat(comment.belongsTo(" bob_456 ")).isFalse()
        assertThat(reply.belongsTo("carol_789")).isTrue()
        assertThat(reply.belongsTo("alice_123")).isFalse()
        assertThat(comment.isUnread).isTrue()
        assertThat(comment.copy(readAt = Timestamp(101, 0)).isUnread).isFalse()
    }

    @Test
    fun createPayloadIsExactTrimmedAndUsesServerTimestamp() {
        val payload = PublicSocialActivity.toCreateMap(
            targetId = " alice_123 ",
            actorId = " bob_456 ",
            actorName = " Bob ",
            type = PublicSocialActivityType.COMMENT,
            postAuthorId = " alice_123 ",
            postId = " $postId ",
            commentId = " $commentId "
        )

        assertThat(payload.keys).containsExactly(
            "schemaVersion", "targetId", "actorId", "actorName", "type", "postAuthorId",
            "postId", "commentId", "parentCommentId", "createdAt", "readAt"
        )
        assertThat(payload["targetId"]).isEqualTo("alice_123")
        assertThat(payload["actorId"]).isEqualTo("bob_456")
        assertThat(payload["actorName"]).isEqualTo("Bob")
        assertThat(payload["type"]).isEqualTo("COMMENT")
        assertThat(payload["parentCommentId"]).isEqualTo("")
        assertThat(payload["createdAt"]).isInstanceOf(FieldValue::class.java)
        assertThat(payload["readAt"]).isNull()
        assertThrows(IllegalArgumentException::class.java) {
            PublicSocialActivity.toCreateMap(
                targetId = "alice_123",
                actorId = "alice_123",
                actorName = "Alice",
                type = PublicSocialActivityType.COMMENT,
                postAuthorId = "alice_123",
                postId = postId,
                commentId = commentId
            )
        }
    }

    @Test
    fun storedEventsRoundTripAndRejectMalformedOrStaleFields() {
        val valid = validCommentActivity()
        val roundTrip = PublicSocialActivity.fromStoredFields(valid.id, storedFields(valid))
        assertThat(roundTrip).isEqualTo(valid)

        assertThat(valid.copy(actorId = valid.targetId).belongsTo(valid.targetId)).isFalse()
        assertThat(valid.copy(actorName = "Bob Smith").belongsTo(valid.targetId)).isFalse()
        assertThat(valid.copy(id = "forged").belongsTo(valid.targetId)).isFalse()
        assertThat(valid.copy(schemaVersion = 2L).belongsTo(valid.targetId)).isFalse()
        assertThat(valid.copy(readAt = Timestamp(99, 0)).belongsTo(valid.targetId)).isFalse()
        assertThat(valid.copy(createdAt = null).belongsTo(valid.targetId)).isFalse()

        assertThrows(IllegalArgumentException::class.java) {
            PublicSocialActivity.fromStoredFields(valid.id, storedFields(valid) + ("privateText" to "secret"))
        }
        assertThrows(IllegalStateException::class.java) {
            PublicSocialActivity.fromStoredFields(valid.id, storedFields(valid) + ("type" to "LIKE"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicSocialActivity.fromStoredFields(valid.id, storedFields(valid) + ("readAt" to "yesterday"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicSocialActivity.fromStoredFields(valid.id, storedFields(valid) + ("createdAt" to "now"))
        }
    }

    @Test
    fun activityStateCountsOnlyUnreadEvents() {
        val unread = validCommentActivity()
        val read = unread.copy(
            id = "public_activity_reply_${parentCommentId}_$commentId",
            type = PublicSocialActivityType.REPLY,
            parentCommentId = parentCommentId,
            readAt = Timestamp(101, 0)
        )
        val state = PublicSocialActivityState(
            status = PublicSocialActivityStatus.READY,
            items = listOf(unread, read)
        )

        assertThat(state.unreadCount).isEqualTo(1)
        assertThat(PublicSocialActivity.PAGE_SIZE).isEqualTo(50)
    }
}
