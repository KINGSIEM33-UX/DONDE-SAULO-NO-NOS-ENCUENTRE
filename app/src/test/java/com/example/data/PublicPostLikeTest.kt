package com.example.data

import com.google.common.truth.Truth.assertThat
import com.google.firebase.firestore.FieldValue
import org.junit.Assert.assertThrows
import org.junit.Test

class PublicPostLikeTest {
    private val uid = "alice_123"
    private val postId = "public_post_${"a".repeat(32)}"

    @Test
    fun toCreateMapUsesExactVersionedOwnerPostAndServerTimestamps() {
        val payload = PublicPostLike().toCreateMap("  $uid  ", " $postId ")

        assertThat(payload.keys).containsExactly(
            "schemaVersion", "userId", "postId", "createdAt", "updatedAt"
        )
        assertThat(payload["schemaVersion"]).isEqualTo(1L)
        assertThat(payload["userId"]).isEqualTo(uid)
        assertThat(payload["postId"]).isEqualTo(postId)
        assertThat(payload["createdAt"]).isEqualTo(FieldValue.serverTimestamp())
        assertThat(payload["updatedAt"]).isEqualTo(FieldValue.serverTimestamp())
    }

    @Test
    fun toCreateMapRejectsInvalidIdentityAndPublicPostIds() {
        assertThrows(IllegalArgumentException::class.java) {
            PublicPostLike().toCreateMap("bad/uid", postId)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicPostLike().toCreateMap(uid, "public_post_${"A".repeat(32)}")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicPostLike().toCreateMap(uid, "group_post_${"a".repeat(32)}")
        }
    }

    @Test
    fun matchesOwnerAndPostBindsDocumentOwnerPostAndSchema() {
        val like = PublicPostLike(
            id = uid,
            schemaVersion = 1L,
            userId = uid,
            postId = postId
        )

        assertThat(like.matchesOwnerAndPost(uid, postId)).isTrue()
        assertThat(like.copy(id = "other_123").matchesOwnerAndPost(uid, postId)).isFalse()
        assertThat(like.copy(userId = "other_123").matchesOwnerAndPost(uid, postId)).isFalse()
        assertThat(like.matchesOwnerAndPost("other_123", postId)).isFalse()
        assertThat(like.matchesOwnerAndPost(uid, "public_post_${"b".repeat(32)}")).isFalse()
        assertThat(like.copy(schemaVersion = 2L).matchesOwnerAndPost(uid, postId)).isFalse()
    }
}
