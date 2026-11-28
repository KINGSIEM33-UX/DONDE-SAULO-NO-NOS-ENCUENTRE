package com.example.data

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class GroupPostReactionTest {

    @Test
    fun createMapUsesAuthenticatedOwnerAndOnlyPrivateReactionFields() {
        val payload = GroupPostReaction(userId = "spoofed-uid").toCreateMap(
            "member-uid", "post-1", "group-1", "a".repeat(32)
        )

        assertThat(payload.keys).containsExactly(
            "userId", "postId", "groupId", "groupGenerationId", "type", "createdAt", "updatedAt"
        )
        assertThat(payload["userId"]).isEqualTo("member-uid")
        assertThat(payload["postId"]).isEqualTo("post-1")
        assertThat(payload["groupId"]).isEqualTo("group-1")
        assertThat(payload["groupGenerationId"]).isEqualTo("a".repeat(32))
        assertThat(payload["type"]).isEqualTo(GroupPostReaction.LIKE)
    }

    @Test
    fun createMapRejectsMissingIdentityOrInvalidPostScope() {
        assertThrows(IllegalArgumentException::class.java) {
            GroupPostReaction().toCreateMap("", "post-1", "group-1", "a".repeat(32))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GroupPostReaction().toCreateMap("member-uid", "", "group-1", "a".repeat(32))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GroupPostReaction().toCreateMap("member-uid", "post-1", "", "a".repeat(32))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GroupPostReaction().toCreateMap("member-uid", "post-1", "group-1", "stale")
        }
        assertThrows(IllegalArgumentException::class.java) {
            GroupPostReaction().toCreateMap("member-uid", "post/child", "group-1", "a".repeat(32))
        }
    }

    @Test
    fun matchesOwnerPostAndGenerationWithoutAllowingCrossScopeReuse() {
        val reaction = GroupPostReaction(
            id = "member-uid",
            userId = "member-uid",
            postId = "post-1",
            groupId = "group-1",
            groupGenerationId = "a".repeat(32)
        )

        assertThat(reaction.matchesOwnerAndPost("member-uid", "post-1", "group-1", "a".repeat(32))).isTrue()
        assertThat(reaction.copy(id = "other-uid").matchesOwnerAndPost(
            "member-uid", "post-1", "group-1", "a".repeat(32)
        )).isFalse()
        assertThat(reaction.matchesOwnerAndPost("other-uid", "post-1", "group-1", "a".repeat(32))).isFalse()
        assertThat(reaction.matchesOwnerAndPost("member-uid", "other-post", "group-1", "a".repeat(32))).isFalse()
        assertThat(reaction.matchesOwnerAndPost("member-uid", "post-1", "group-1", "b".repeat(32))).isFalse()
        assertThat(reaction.copy(type = "LOVE").matchesOwnerAndPost(
            "member-uid", "post-1", "group-1", "a".repeat(32)
        )).isFalse()
    }
}
