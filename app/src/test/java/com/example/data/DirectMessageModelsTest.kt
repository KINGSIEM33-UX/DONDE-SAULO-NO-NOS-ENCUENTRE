package com.example.data

import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectMessageModelsTest {
    @Test
    fun conversationIdIsCanonicalAndAllowsTheMaximumValidPairLength() {
        assertEquals("dm_Alice_1~bob-2", directConversationId("bob-2", "Alice_1"))
        assertEquals(directConversationId("Alice_1", "bob-2"), directConversationId("bob-2", "Alice_1"))
        val longId = directConversationId("a".repeat(128), "z".repeat(128))
        assertEquals(260, longId.length)
        assertTrue(isValidDirectConversationId(longId))
        assertEquals("dm_a~b", directConversationId("a", "b"))
        assertTrue(isValidDirectConversationId("dm_a~b"))
        assertFalse(isValidDirectConversationId("dm_z~a"))
        assertFalse(isValidDirectMessageUserId("bad~uid"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun conversationIdRejectsSelfConversation() {
        directConversationId("same_user", "same_user")
    }

    @Test
    fun strictConversationParserAcceptsExactPrivateShapeAndFindsPeer() {
        val conversation = DirectConversation.fromStoredFields(
            directConversationId("alice_123", "bob_456"),
            validConversationFields()
        )

        assertTrue(conversation.belongsTo("alice_123", "bob_456"))
        assertEquals("bob_456", conversation.peerIdFor("alice_123"))
        assertEquals("Bob_456", conversation.peerNameFor("alice_123"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun conversationParserRejectsAdditionalPrivateFields() {
        DirectConversation.fromStoredFields(
            directConversationId("alice_123", "bob_456"),
            validConversationFields() + ("email" to "not-allowed@example.com")
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun conversationParserRejectsUnsortedOrMismatchedParticipantIds() {
        val fields = validConversationFields().toMutableMap()
        fields["participantIds"] = listOf("bob_456", "alice_123")
        DirectConversation.fromStoredFields(directConversationId("alice_123", "bob_456"), fields)
    }

    @Test(expected = IllegalArgumentException::class)
    fun conversationParserRejectsNameSnapshotForUnknownParticipant() {
        val fields = validConversationFields().toMutableMap()
        fields["participantNames"] = mapOf("alice_123" to "Alice_123", "mallory" to "Mallory")
        DirectConversation.fromStoredFields(directConversationId("alice_123", "bob_456"), fields)
    }

    @Test(expected = IllegalArgumentException::class)
    fun conversationParserRejectsIncompleteLastMessageFields() {
        val fields = validConversationFields().toMutableMap()
        fields["lastMessageId"] = "m".repeat(20)
        DirectConversation.fromStoredFields(directConversationId("alice_123", "bob_456"), fields)
    }

    @Test
    fun conversationStoresFullMessageTextWhilePreviewIsOnlyForDisplay() {
        val fields = validConversationFields().toMutableMap()
        fields["lastMessageId"] = "m".repeat(20)
        fields["lastMessageText"] = "😀".repeat(130)
        fields["lastMessageSenderId"] = "alice_123"
        val conversation = DirectConversation.fromStoredFields(
            directConversationId("alice_123", "bob_456"), fields
        )
        assertEquals("😀".repeat(130), conversation.lastMessageText)
        assertEquals("😀".repeat(120), DirectMessage.preview(conversation.lastMessageText))
    }

    @Test
    fun messageTextIsTrimmedBoundedAndUnicodePreviewDoesNotSplitSurrogatePairs() {
        assertEquals("hola", DirectMessage.normalizeText("  hola  "))
        assertEquals(120, directMessageCharacterCount(DirectMessage.preview("😀".repeat(130))))
        assertEquals("😀".repeat(120), DirectMessage.preview("😀".repeat(130)))
        assertEquals(2_000, directMessageCharacterCount(DirectMessage.normalizeText("😀".repeat(2_000))))
    }

    @Test(expected = IllegalArgumentException::class)
    fun messageTextRejectsBlankContent() {
        DirectMessage.normalizeText(" \n  ")
    }

    @Test(expected = IllegalArgumentException::class)
    fun messageTextRejectsMoreThanTwoThousandCodePoints() {
        DirectMessage.normalizeText("😀".repeat(2_001))
    }

    @Test
    fun messageParserRequiresExactFieldsAndValidSenderTextAndTimestamp() {
        val conversation = DirectConversation.fromStoredFields(
            directConversationId("alice_123", "bob_456"),
            validConversationFields()
        )
        val message = DirectMessage.fromStoredFields(
            "m".repeat(20),
            mapOf("senderId" to "alice_123", "text" to " hello ".trim(), "createdAt" to Timestamp.now())
        )
        assertTrue(message.belongsTo(conversation))
        assertEquals("hello", DirectMessage.normalizeText(" hello "))
        assertFalse(message.copy(senderId = "mallory").belongsTo(conversation))
    }

    @Test
    fun legacyTextMessageAndTypedPublicPostShareBothParseStrictly() {
        val conversation = DirectConversation.fromStoredFields(
            directConversationId("alice_123", "bob_456"),
            validConversationFields()
        )
        val timestamp = Timestamp.now()
        val legacy = DirectMessage.fromStoredFields(
            "l".repeat(20),
            mapOf("senderId" to "alice_123", "text" to "Hola", "createdAt" to timestamp)
        )
        val sharedPostId = "public_post_${"a".repeat(32)}"
        val shared = DirectMessage.fromStoredFields(
            "s".repeat(20),
            mapOf(
                "senderId" to "alice_123",
                "text" to DirectMessage.PUBLIC_POST_SHARE_TEXT,
                "createdAt" to timestamp,
                "sharedPostId" to sharedPostId,
                "sharedPostAuthorId" to "bob_456"
            )
        )

        assertTrue(legacy.belongsTo(conversation))
        assertEquals(null, legacy.sharedPostId)
        assertTrue(shared.belongsTo(conversation))
        assertEquals(sharedPostId, shared.sharedPostId)
        assertEquals("bob_456", shared.sharedPostAuthorId)
    }

    @Test(expected = IllegalArgumentException::class)
    fun sharedPostMessageRejectsMismatchedFieldsOrText() {
        DirectMessage.fromStoredFields(
            "s".repeat(20),
            mapOf(
                "senderId" to "alice_123",
                "text" to "Texto cualquiera",
                "createdAt" to Timestamp.now(),
                "sharedPostId" to "public_post_${"a".repeat(32)}",
                "sharedPostAuthorId" to "bob_456"
            )
        )
    }

    @Test
    fun shareCreateMapCarriesOnlyPostReferenceAndFixedInboxText() {
        val postId = "public_post_${"b".repeat(32)}"
        val map = DirectMessage.toPublicPostShareCreateMap("alice_123", postId, "bob_456")
        assertEquals(
            setOf("senderId", "text", "createdAt", "sharedPostId", "sharedPostAuthorId"),
            map.keys
        )
        assertEquals(DirectMessage.PUBLIC_POST_SHARE_TEXT, map["text"])
        assertEquals(postId, map["sharedPostId"])
        assertEquals("bob_456", map["sharedPostAuthorId"])
    }

    @Test
    fun inboxIndexContainsOnlyCanonicalPeerAndPrivateReadMarker() {
        val conversationId = directConversationId("alice_123", "bob_456")
        val entry = DirectMessageInboxEntry.fromStoredFields(
            conversationId,
            mapOf(
                "conversationId" to conversationId,
                "ownerId" to "alice_123",
                "peerId" to "bob_456",
                "updatedAt" to Timestamp.now(),
                "lastReadMessageId" to "m".repeat(20)
            )
        )
        assertTrue(entry.belongsTo("alice_123"))
        assertFalse(entry.belongsTo("bob_456"))
        assertEquals("bob_456", entry.peerId)
        assertEquals("m".repeat(20), entry.lastReadMessageId)
        assertEquals(mapOf("lastReadMessageId" to "m".repeat(20)),
            DirectMessageInboxEntry.toMarkReadMap("m".repeat(20)))
        assertEquals("", DirectMessageInboxEntry.fromStoredFields(
            conversationId,
            mapOf(
                "conversationId" to conversationId,
                "ownerId" to "alice_123",
                "peerId" to "bob_456",
                "updatedAt" to Timestamp.now()
            )
        ).lastReadMessageId)
    }

    @Test(expected = IllegalArgumentException::class)
    fun inboxIndexRejectsMessageTextOrAnyAdditionalField() {
        val conversationId = directConversationId("alice_123", "bob_456")
        DirectMessageInboxEntry.fromStoredFields(
            conversationId,
            mapOf(
                "conversationId" to conversationId,
                "ownerId" to "alice_123",
                "peerId" to "bob_456",
                "updatedAt" to Timestamp.now(),
                "lastMessageText" to "must not leak through the index"
            )
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun inboxIndexRejectsPeerOutsideItsCanonicalConversationId() {
        val conversationId = directConversationId("alice_123", "bob_456")
        DirectMessageInboxEntry.toCreateMap(
            ownerId = "alice_123",
            peerId = "mallory_789",
            conversationId = conversationId
        )
    }

    private fun validConversationFields(): Map<String, Any?> {
        val now = Timestamp.now()
        return mapOf(
            "schemaVersion" to DIRECT_CONVERSATION_SCHEMA_VERSION,
            "participantIds" to listOf("alice_123", "bob_456"),
            "participantNames" to mapOf("alice_123" to "Alice_123", "bob_456" to "Bob_456"),
            "lastMessageId" to "",
            "lastMessageText" to "",
            "lastMessageSenderId" to "",
            "createdAt" to now,
            "updatedAt" to now
        )
    }
}
