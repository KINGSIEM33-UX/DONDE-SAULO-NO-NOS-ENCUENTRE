package com.example.data

import com.google.common.truth.Truth.assertThat
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.Date

class PublicPostCommentTest {
    private val uid = "alice_123"
    private val postId = "public_post_${"a".repeat(32)}"
    private val parentId = "public_comment_${"b".repeat(32)}"
    private val profile = PublicProfile(
        id = uid,
        schemaVersion = PublicProfile.CURRENT_SCHEMA_VERSION,
        userId = uid,
        username = "Alice.dev",
        usernameLower = "alice.dev",
        avatarUrl = "https://cdn.example/alice.jpg",
        discoverable = true
    )

    @Test
    fun createPayloadUsesOnlyPublicIdentityAndServerTimestamps() {
        val payload = PublicPostComment().toCreateMap(
            authenticatedUserId = " $uid ",
            publicProfile = profile,
            expectedPostId = " $postId ",
            replyToCommentId = " $parentId ",
            commentText = "  Hola desde Adora  "
        )

        assertThat(payload.keys).containsExactly(
            "schemaVersion", "postId", "parentCommentId", "authorId", "authorName",
            "authorAvatarUrl", "text", "isDeleted", "createdAt", "updatedAt"
        )
        assertThat(payload["schemaVersion"]).isEqualTo(PublicPostComment.CURRENT_SCHEMA_VERSION)
        assertThat(payload["postId"]).isEqualTo(postId)
        assertThat(payload["parentCommentId"]).isEqualTo(parentId)
        assertThat(payload["authorId"]).isEqualTo(uid)
        assertThat(payload["authorName"]).isEqualTo("Alice.dev")
        assertThat(payload["authorAvatarUrl"]).isEqualTo("https://cdn.example/alice.jpg")
        assertThat(payload["text"]).isEqualTo("Hola desde Adora")
        assertThat(payload["isDeleted"]).isEqualTo(false)
        assertThat(payload["createdAt"]).isEqualTo(FieldValue.serverTimestamp())
        assertThat(payload["updatedAt"]).isEqualTo(FieldValue.serverTimestamp())
    }

    @Test
    fun createPayloadRejectsPrivateIdentityAndMalformedConversation() {
        assertThrows(IllegalArgumentException::class.java) {
            PublicPostComment().toCreateMap(uid, profile.copy(discoverable = false), postId, "", "Hola")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicPostComment().toCreateMap("bad/uid", profile, postId, "", "Hola")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicPostComment().toCreateMap(uid, profile, "public_post_${"A".repeat(32)}", "", "Hola")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicPostComment().toCreateMap(uid, profile, postId, "comment_bad", "Hola")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicPostComment().toCreateMap(uid, profile, postId, "", "  ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicPostComment().toCreateMap(uid, profile, postId, "", "x".repeat(PublicPostCommentsPaging.MAX_TEXT_LENGTH + 1))
        }
    }

    @Test
    fun commentMustMatchItsPostThreadSchemaAndDeletedTextContract() {
        val root = PublicPostComment(
            id = "public_comment_${"c".repeat(32)}",
            schemaVersion = PublicPostComment.CURRENT_SCHEMA_VERSION,
            postId = postId,
            parentCommentId = "",
            authorId = uid,
            authorName = profile.username,
            authorAvatarUrl = profile.avatarUrl,
            text = "Hola"
        )
        assertThat(root.belongsToConversation(postId, "")).isTrue()
        assertThat(root.belongsToConversation(postId, parentId)).isFalse()
        assertThat(root.copy(postId = "public_post_${"d".repeat(32)}").belongsToConversation(postId, "")).isFalse()
        assertThat(root.copy(id = "not-a-comment-id").belongsToConversation(postId, "")).isFalse()
        assertThat(root.copy(schemaVersion = 2L).belongsToConversation(postId, "")).isFalse()
        assertThat(root.copy(authorAvatarUrl = "https://cdn.example/a.jpg?token=secret").belongsToConversation(postId, "")).isFalse()
        assertThat(root.copy(isDeleted = true).belongsToConversation(postId, "")).isFalse()
        assertThat(root.copy(isDeleted = true, text = "").belongsToConversation(postId, "")).isTrue()
        assertThat(root.copy(isDeleted = true, text = "", removedBy = uid).belongsToConversation(postId, "")).isTrue()
        assertThat(root.copy(removedBy = uid).belongsToConversation(postId, "")).isFalse()
        assertThat(root.copy(isDeleted = true, text = "", removedBy = "bad/uid").belongsToConversation(postId, "")).isFalse()

        val reply = root.copy(id = parentId, parentCommentId = parentId)
        assertThat(reply.belongsToConversation(postId, parentId)).isTrue()
        assertThat(reply.belongsToConversation(postId, "")).isFalse()
    }

    @Test
    fun strictParserAcceptsOnlyExactWellFormedStoredRows() {
        val createdAt = Timestamp(Date(1_700_000_000_000L))
        val storedFields = mapOf<String, Any?>(
            "schemaVersion" to PublicPostComment.CURRENT_SCHEMA_VERSION,
            "postId" to postId,
            "parentCommentId" to "",
            "authorId" to uid,
            "authorName" to profile.username,
            "authorAvatarUrl" to profile.avatarUrl,
            "text" to "Hola",
            "isDeleted" to false,
            "createdAt" to createdAt,
            "updatedAt" to createdAt
        )

        val parsed = parsePublicPostComment("public_comment_${"c".repeat(32)}", postId, "", storedFields)
        assertThat(parsed?.text).isEqualTo("Hola")
        assertThat(parsed?.removedBy).isEmpty()
        val removedFields = storedFields + mapOf("text" to "", "isDeleted" to true, "removedBy" to uid)
        assertThat(parsePublicPostComment("public_comment_${"c".repeat(32)}", postId, "", removedFields)?.removedBy)
            .isEqualTo(uid)
        assertThat(parsePublicPostComment(
            "public_comment_${"c".repeat(32)}", postId, "", removedFields + ("removedBy" to "bad/uid")
        )).isNull()
        assertThat(parsePublicPostComment(
            "public_comment_${"c".repeat(32)}", postId, "", storedFields + ("removedBy" to uid)
        )).isNull()
        assertThat(parsePublicPostComment(
            "public_comment_${"c".repeat(32)}", postId, "", storedFields + ("privateNote" to "secreto")
        )).isNull()
        assertThat(parsePublicPostComment(
            "public_comment_${"c".repeat(32)}", postId, "", storedFields - "updatedAt"
        )).isNull()
        assertThat(parsePublicPostComment(
            "public_comment_${"c".repeat(32)}", postId, "", storedFields + ("schemaVersion" to "1")
        )).isNull()
        assertThat(parsePublicPostComment(
            "public_comment_${"c".repeat(32)}", postId, "", storedFields + ("schemaVersion" to 1.5)
        )).isNull()
        val legacyRemovedFields = storedFields + mapOf("text" to "", "isDeleted" to true)
        val legacyRemoved = parsePublicPostComment(
            "public_comment_${"c".repeat(32)}", postId, "", legacyRemovedFields
        )
        assertThat(legacyRemoved?.isDeleted).isTrue()
        assertThat(legacyRemoved?.removedBy).isEmpty()
        assertThat(parsePublicPostComment(
            "public_comment_${"c".repeat(32)}", postId, parentId, storedFields
        )).isNull()
        assertThat(parsePublicPostComment(
            "malformed-document-id", postId, "", storedFields
        )).isNull()
    }

    @Test
    fun pageMergePrefersRecentRealtimeValueWhenDocumentAppearsInBothWindows() {
        val commentId = "public_comment_${"e".repeat(32)}"
        val recent = PublicPostComment(
            id = commentId,
            postId = postId,
            authorId = uid,
            authorName = profile.username,
            text = "Texto actualizado"
        )
        val staleOlderCopy = recent.copy(text = "Texto antiguo")

        val merged = mergePublicPostCommentPages(listOf(recent), listOf(staleOlderCopy))
        assertThat(merged).hasSize(1)
        assertThat(merged.single().text).isEqualTo("Texto actualizado")
    }

    @Test
    fun commentVisibilityFiltersOnlyLocallyBlockedAuthors() {
        val blockedId = "blocked_123"
        val visible = PublicPostComment(
            id = "public_comment_${"f".repeat(32)}",
            postId = postId,
            authorId = uid,
            authorName = profile.username,
            text = "Visible"
        )
        val hidden = visible.copy(
            id = "public_comment_${"a".repeat(32)}",
            authorId = blockedId,
            authorName = "Blocked.user",
            text = "Hidden"
        )

        assertThat(visiblePublicPostComments(listOf(visible, hidden), setOf(blockedId)))
            .containsExactly(visible)
        assertThat(visiblePublicPostComments(listOf(visible, hidden), emptySet()))
            .containsExactly(visible, hidden)
    }
}
