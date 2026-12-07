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

    private fun commentActivity(hex: Char, seconds: Long): PublicSocialActivity {
        val id = "public_comment_${hex.toString().repeat(32)}"
        return validCommentActivity().copy(
            id = PublicSocialActivity.activityId(PublicSocialActivityType.COMMENT, id),
            commentId = id,
            createdAt = Timestamp(seconds, 0)
        )
    }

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
        assertThat(PublicSocialActivityType.fromWireValue("FOLLOW"))
            .isEqualTo(PublicSocialActivityType.FOLLOW)
        assertThat(PublicSocialActivityType.fromWireValue("LIKE"))
            .isEqualTo(PublicSocialActivityType.LIKE)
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
        assertThat(reply.copy(postAuthorId = "not/a/uid").belongsTo("carol_789")).isFalse()
        assertThat(comment.isUnread).isTrue()
        assertThat(comment.copy(readAt = Timestamp(101, 0)).isUnread).isFalse()
    }

    @Test
    fun interactionEventsAndDedupeMarkersAreStrictAndRecipientScoped() {
        val nonce = "d".repeat(32)
        val followId = PublicSocialActivity.interactionActivityId(PublicSocialActivityType.FOLLOW, nonce)
        val likeId = PublicSocialActivity.interactionActivityId(PublicSocialActivityType.LIKE, nonce)
        val follow = PublicSocialActivity(
            id = followId,
            schemaVersion = PublicSocialActivity.SCHEMA_VERSION,
            targetId = "alice_123",
            actorId = "bob_456",
            actorName = PublicSocialActivity.PRIVATE_ACTOR_NAME,
            type = PublicSocialActivityType.FOLLOW,
            postAuthorId = "alice_123",
            postId = "",
            commentId = "",
            parentCommentId = "",
            createdAt = createdAt,
            readAt = null
        )
        val like = follow.copy(
            id = likeId,
            actorName = "Bob",
            type = PublicSocialActivityType.LIKE,
            postId = postId
        )

        assertThat(follow.belongsTo("alice_123")).isTrue()
        assertThat(follow.belongsTo("bob_456")).isFalse()
        assertThat(like.belongsTo("alice_123")).isTrue()
        assertThat(like.copy(commentId = commentId).belongsTo("alice_123")).isFalse()
        assertThat(PublicSocialActivity.interactionActivityId(PublicSocialActivityType.FOLLOW, nonce))
            .isEqualTo(followId)
        assertThat(followId).isNotEqualTo(likeId)
        assertThrows(IllegalArgumentException::class.java) {
            PublicSocialActivity.interactionActivityId(PublicSocialActivityType.LIKE, "bad")
        }

        val payload = PublicSocialActivityDedupe.toCreateMap(
            actorId = "bob_456",
            type = PublicSocialActivityType.LIKE,
            targetId = "alice_123",
            postId = postId,
            activityId = likeId
        )
        assertThat(payload.keys).containsExactly(
            "schemaVersion", "actorId", "type", "targetId", "postId", "activityId", "createdAt"
        )
        assertThat(payload["createdAt"]).isInstanceOf(FieldValue::class.java)
        val dedupeId = PublicSocialActivityDedupe.eventKey(PublicSocialActivityType.LIKE, "alice_123", postId)
        val stored = PublicSocialActivityDedupe.fromStoredFields(
            dedupeId,
            payload + ("createdAt" to createdAt)
        )
        assertThat(stored.belongsTo("bob_456", dedupeId)).isTrue()
        assertThat(stored.belongsTo("alice_123", dedupeId)).isFalse()
        assertThat(stored.copy(activityId = followId).belongsTo("bob_456", dedupeId)).isFalse()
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
            PublicSocialActivity.fromStoredFields(valid.id, storedFields(valid) + ("type" to "UNKNOWN"))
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
        assertThat(state.isUnread(unread)).isTrue()
        val locallyRead = state.copy(locallyReadIds = setOf(unread.id))
        assertThat(locallyRead.isUnread(unread)).isFalse()
        assertThat(locallyRead.unreadCount).isEqualTo(0)
        assertThat(PublicSocialActivity.PAGE_SIZE).isEqualTo(50)
    }

    @Test
    fun pagesMergeWithoutDuplicatesInFirestoreOrderAndPreferRecentSnapshots() {
        val sameTimestampFirst = commentActivity('a', 100)
        val sameTimestampSecond = commentActivity('b', 100)
        val staleDuplicate = sameTimestampSecond.copy(actorName = "OldName", createdAt = Timestamp(99, 0))
        val recentDuplicate = sameTimestampSecond.copy(actorName = "NewName")

        val merged = mergePublicSocialActivityPages(
            recentItems = listOf(recentDuplicate),
            olderItems = listOf(sameTimestampSecond, staleDuplicate, sameTimestampFirst)
        )

        assertThat(merged.map { it.id }).containsExactly(sameTimestampFirst.id, sameTimestampSecond.id).inOrder()
        assertThat(merged.single { it.id == sameTimestampSecond.id }.actorName).isEqualTo("NewName")
    }

    @Test
    fun newlyArrivedRecentEventsDoNotDiscardItemsShiftedOutOfTheLivePage() {
        val oldest = commentActivity('a', 1)
        val shifted = commentActivity('b', 2)
        val retainedRecent = commentActivity('c', 3)
        val newEvent = commentActivity('d', 4)

        val retainedOlder = preserveShiftedOutPublicSocialActivity(
            previousRecentItems = listOf(retainedRecent, shifted),
            newRecentItems = listOf(newEvent, retainedRecent),
            previousOlderItems = listOf(oldest, shifted)
        )
        val merged = mergePublicSocialActivityPages(
            recentItems = listOf(newEvent, retainedRecent),
            olderItems = retainedOlder
        )

        assertThat(merged.map { it.id }).containsExactly(
            newEvent.id, retainedRecent.id, shifted.id, oldest.id
        ).inOrder()
        assertThat(merged.map { it.id }.toSet()).hasSize(merged.size)
    }
}
