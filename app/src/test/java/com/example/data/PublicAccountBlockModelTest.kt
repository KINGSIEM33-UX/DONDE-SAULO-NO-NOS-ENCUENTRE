package com.example.data

import com.google.common.truth.Truth.assertThat
import com.google.firebase.Timestamp
import org.junit.Assert.assertThrows
import org.junit.Test

class PublicAccountBlockModelTest {
    @Test
    fun blockPayloadIsPrivateExactAndRoundTrips() {
        val payload = PublicAccountBlock.toCreateMap(
            blockerId = "alice_123",
            blockedUserId = "bob_456",
            blockedUsername = "Bob_1",
            blockedAvatarUrl = "https://cdn.example/bob.jpg"
        )

        assertThat(payload.keys).containsExactly(
            "schemaVersion", "blockerId", "blockedUserId", "blockedUsername", "blockedAvatarUrl", "createdAt"
        )
        assertThat(payload).doesNotContainKey("email")
        assertThat(payload).doesNotContainKey("groupId")
        assertThat(payload["schemaVersion"]).isEqualTo(PublicAccountBlock.CURRENT_SCHEMA_VERSION)
        assertThat(payload["createdAt"]).isInstanceOf(com.google.firebase.firestore.FieldValue::class.java)

        val parsed = PublicAccountBlock.fromStoredFields(
            documentId = "bob_456",
            blockerId = "alice_123",
            fields = payload + ("createdAt" to Timestamp(20, 3))
        )
        assertThat(parsed.blockerId).isEqualTo("alice_123")
        assertThat(parsed.blockedUserId).isEqualTo("bob_456")
        assertThat(parsed.blockedUsername).isEqualTo("Bob_1")
        assertThat(parsed.blockedAvatarUrl).isEqualTo("https://cdn.example/bob.jpg")
        assertThat(parsed.belongsTo("alice_123", "bob_456")).isTrue()
        assertThat(parsed.isMalformed).isFalse()
    }

    @Test
    fun blockParserRejectsOwnerPathSelfAndShapeMismatches() {
        val valid = mapOf(
            "schemaVersion" to PublicAccountBlock.CURRENT_SCHEMA_VERSION,
            "blockerId" to "alice_123",
            "blockedUserId" to "bob_456",
            "blockedUsername" to "Bob",
            "blockedAvatarUrl" to "",
            "createdAt" to Timestamp(20, 0)
        )

        assertThrows(IllegalArgumentException::class.java) {
            PublicAccountBlock.fromStoredFields("carol_789", "alice_123", valid)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicAccountBlock.fromStoredFields("alice_123", "alice_123", valid + ("blockedUserId" to "alice_123"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicAccountBlock.fromStoredFields("bob_456", "alice_123", valid + ("blockerId" to "mallory_1"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicAccountBlock.fromStoredFields("bob_456", "alice_123", valid + ("extra" to "private"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicAccountBlock.fromStoredFields("bob_456", "alice_123", valid - "createdAt")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicAccountBlock.fromStoredFields("bob_456", "alice_123", valid + ("schemaVersion" to 1.5))
        }
    }

    @Test
    fun blockParserRejectsUnsafeNameAndAvatarInsteadOfTrustingStoredDisplayData() {
        val valid = mapOf(
            "schemaVersion" to PublicAccountBlock.CURRENT_SCHEMA_VERSION,
            "blockerId" to "alice_123",
            "blockedUserId" to "bob_456",
            "blockedUsername" to "Bob",
            "blockedAvatarUrl" to "",
            "createdAt" to Timestamp(20, 0)
        )
        assertThrows(IllegalArgumentException::class.java) {
            PublicAccountBlock.fromStoredFields("bob_456", "alice_123", valid + ("blockedUsername" to "Bob Smith"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicAccountBlock.fromStoredFields(
                "bob_456", "alice_123", valid + ("blockedAvatarUrl" to "https://cdn.example/avatar.jpg?token=secret")
            )
        }
        assertThat(PublicAccountBlock.toCreateMap("alice_123", "bob_456", "", "file:///private/avatar.jpg")["blockedUsername"])
            .isEqualTo("Usuario")
        assertThat(PublicAccountBlock.toCreateMap("alice_123", "bob_456", "Bob", "file:///private/avatar.jpg")["blockedAvatarUrl"])
            .isEqualTo("")
    }

    @Test
    fun malformedPlaceholderDoesNotTrustStoredLabelsAndStillIdentifiesValidPathId() {
        val placeholder = PublicAccountBlock.malformedPlaceholder("alice_123", "bob_456")
        assertThat(placeholder.isMalformed).isTrue()
        assertThat(placeholder.safeDisplayName).isEqualTo("Registro no válido")
        assertThat(placeholder.blockedAvatarUrl).isEmpty()
        assertThat(placeholder.belongsTo("alice_123", "bob_456")).isFalse()
        assertThat(PublicAccountBlocksState(blocks = listOf(placeholder)).blockedUserIds)
            .containsExactly("bob_456")
    }

    @Test
    fun blockSnapshotsExposeOverflowAndMalformedRowsForFailClosedHandling() {
        val overflowBlocks = (0..PublicAccountBlock.MAX_BLOCKED_PUBLIC_ACCOUNTS).map { index ->
            PublicAccountBlock.pending("alice_123", "target_$index", "Target$index", "")
        }
        val overflow = PublicAccountBlocksSnapshot("alice_123", overflowBlocks)
        val malformed = PublicAccountBlocksSnapshot(
            "alice_123",
            listOf(PublicAccountBlock.malformedPlaceholder("alice_123", "broken_456"))
        )
        val withinLimit = PublicAccountBlocksSnapshot("alice_123", overflowBlocks.dropLast(1))

        assertThat(overflow.isOverflow).isTrue()
        assertThat(withinLimit.isOverflow).isFalse()
        assertThat(overflow.hasMalformedRecords).isFalse()
        assertThat(malformed.hasMalformedRecords).isTrue()
        assertThat(malformed.blocks.single().blockedUserId).isEqualTo("broken_456")
    }

    @Test
    fun effectiveFeedAuthorsExcludeMutedAndBlockedAccountsButAlwaysRetainViewer() {
        val authors = effectivePublicFeedAuthors(
            viewerId = "alice_123",
            followedIds = listOf("bob_456", "carol_789", "dave_1011", "alice_123", "bob_456", "bad/id"),
            mutedAuthorIds = setOf("bob_456", "alice_123"),
            blockedAuthorIds = setOf("carol_789", "alice_123", "bad/id")
        )

        assertThat(authors).containsExactly("dave_1011", "alice_123").inOrder()
    }
}
