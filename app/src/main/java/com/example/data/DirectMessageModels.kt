package com.example.data

import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue

internal const val DIRECT_CONVERSATION_SCHEMA_VERSION = 1L
internal const val DIRECT_MESSAGE_MAX_TEXT_LENGTH = 2_000
internal const val DIRECT_MESSAGE_MAX_PREVIEW_LENGTH = 120
internal const val DIRECT_MESSAGE_INBOX_LIMIT = 50
internal const val DIRECT_MESSAGE_HISTORY_LIMIT = 50
internal const val DIRECT_CONVERSATION_ID_MAX_LENGTH = 260

internal fun isValidDirectMessageUserId(value: String): Boolean =
    value.matches(Regex("^[a-zA-Z0-9_\\-]{1,128}$"))

internal fun directConversationId(firstUserId: String, secondUserId: String): String {
    val first = firstUserId.trim()
    val second = secondUserId.trim()
    require(isValidDirectMessageUserId(first) && isValidDirectMessageUserId(second) && first != second) {
        "Las cuentas de la conversación no son válidas"
    }
    val ordered = listOf(first, second).sorted()
    return "dm_${ordered[0]}~${ordered[1]}"
}

internal fun isValidDirectConversationId(value: String): Boolean {
    if (value.length !in 6..DIRECT_CONVERSATION_ID_MAX_LENGTH) return false
    val match = Regex("^dm_([a-zA-Z0-9_\\-]{1,128})~([a-zA-Z0-9_\\-]{1,128})$")
        .matchEntire(value) ?: return false
    val first = match.groupValues[1]
    val second = match.groupValues[2]
    return first != second && first < second &&
        isValidDirectMessageUserId(first) && isValidDirectMessageUserId(second)
}

internal fun directConversationPeerId(conversationId: String, userId: String): String? {
    if (!isValidDirectConversationId(conversationId) || !isValidDirectMessageUserId(userId)) return null
    val participants = conversationId.removePrefix("dm_").split("~")
    return participants.singleOrNull { it != userId }
}

data class DirectConversation(
    val id: String,
    val schemaVersion: Long,
    val participantIds: List<String>,
    val participantNames: Map<String, String>,
    val lastMessageId: String,
    val lastMessageText: String,
    val lastMessageSenderId: String,
    val createdAt: Timestamp?,
    val updatedAt: Timestamp?
) {
    fun belongsTo(userId: String, peerId: String): Boolean =
        isValidDirectConversationId(id) && schemaVersion == DIRECT_CONVERSATION_SCHEMA_VERSION &&
            participantIds.size == 2 && participantIds == participantIds.distinct().sorted() &&
            participantIds.all(::isValidDirectMessageUserId) && participantIds.containsAll(listOf(userId, peerId)) &&
            userId != peerId && id == directConversationId(userId, peerId) &&
            participantNames.keys == participantIds.toSet() && participantNames.values.all(::isValidDirectMessageName) &&
            directMessageCharacterCount(lastMessageText) <= DIRECT_MESSAGE_MAX_TEXT_LENGTH &&
            ((lastMessageId == "" && lastMessageText == "" && lastMessageSenderId == "") ||
                (isValidDirectMessageId(lastMessageId) && lastMessageText.isNotBlank() &&
                    lastMessageText == lastMessageText.trim() && lastMessageSenderId in participantIds)) &&
            createdAt != null && updatedAt != null

    fun peerIdFor(userId: String): String? =
        participantIds.singleOrNull { it != userId }

    fun peerNameFor(userId: String): String? =
        peerIdFor(userId)?.let(participantNames::get)

    companion object {
        private val STORED_FIELDS = setOf(
            "schemaVersion", "participantIds", "participantNames", "lastMessageId",
            "lastMessageText", "lastMessageSenderId", "createdAt", "updatedAt"
        )

        fun fromStoredFields(documentId: String, fields: Map<String, Any?>): DirectConversation {
            require(isValidDirectConversationId(documentId) && fields.keys == STORED_FIELDS) {
                "La conversación contiene campos no válidos"
            }
            val version = (fields["schemaVersion"] as? Number)?.toLong()
                ?: error("La versión de la conversación no es válida")
            require(version == DIRECT_CONVERSATION_SCHEMA_VERSION) {
                "La versión de la conversación no es compatible"
            }
            val rawParticipants = fields["participantIds"] as? List<*>
                ?: error("Los participantes no son válidos")
            val participants = rawParticipants.filterIsInstance<String>()
            require(participants.size == rawParticipants.size && participants.size == 2 &&
                participants.all(::isValidDirectMessageUserId) && participants == participants.distinct().sorted() &&
                documentId == directConversationId(participants[0], participants[1])) {
                "Los participantes de la conversación no son válidos"
            }
            val rawNames = fields["participantNames"] as? Map<*, *>
                ?: error("Los nombres de la conversación no son válidos")
            val names = rawNames.entries.associate { (key, value) ->
                require(key is String && value is String) { "Los nombres de la conversación no son válidos" }
                key to value
            }
            require(names.keys == participants.toSet() && names.values.all(::isValidDirectMessageName)) {
                "Los nombres de la conversación no son válidos"
            }
            val lastMessageId = fields["lastMessageId"] as? String
                ?: error("El último mensaje no es válido")
            val lastMessageText = fields["lastMessageText"] as? String
                ?: error("El último mensaje no es válido")
            val lastMessageSenderId = fields["lastMessageSenderId"] as? String
                ?: error("El último remitente no es válido")
            val conversation = DirectConversation(
                id = documentId,
                schemaVersion = version,
                participantIds = participants,
                participantNames = names,
                lastMessageId = lastMessageId,
                lastMessageText = lastMessageText,
                lastMessageSenderId = lastMessageSenderId,
                createdAt = fields["createdAt"] as? Timestamp,
                updatedAt = fields["updatedAt"] as? Timestamp
            )
            require(conversation.belongsTo(participants[0], participants[1])) {
                "La conversación guardada no es válida"
            }
            return conversation
        }

        fun toCreateMap(
            firstUserId: String,
            firstUsername: String,
            secondUserId: String,
            secondUsername: String
        ): Map<String, Any> {
            val first = firstUserId.trim()
            val second = secondUserId.trim()
            require(isValidDirectMessageUserId(first) && isValidDirectMessageUserId(second) && first != second) {
                "Los participantes de la conversación no son válidos"
            }
            val namesById = mapOf(
                first to firstUsername.trim(),
                second to secondUsername.trim()
            )
            require(namesById.values.all(::isValidDirectMessageName)) {
                "Los nombres públicos de la conversación no son válidos"
            }
            val participants = listOf(first, second).sorted()
            require(participants.size == 2 && documentId(participants[0], participants[1]).length <= DIRECT_CONVERSATION_ID_MAX_LENGTH)
            return mapOf(
                "schemaVersion" to DIRECT_CONVERSATION_SCHEMA_VERSION,
                "participantIds" to participants,
                "participantNames" to namesById,
                "lastMessageId" to "",
                "lastMessageText" to "",
                "lastMessageSenderId" to "",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
        }

        private fun documentId(first: String, second: String): String = "dm_${first}~${second}"
    }
}

data class DirectMessage(
    val id: String,
    val senderId: String,
    val text: String,
    val createdAt: Timestamp?,
    val sharedPostId: String? = null,
    val sharedPostAuthorId: String? = null
) {
    fun belongsTo(conversation: DirectConversation): Boolean =
        isValidDirectMessageId(id) && senderId in conversation.participantIds &&
            text.isNotBlank() && text == text.trim() &&
            directMessageCharacterCount(text) <= DIRECT_MESSAGE_MAX_TEXT_LENGTH && createdAt != null &&
            when {
                sharedPostId == null && sharedPostAuthorId == null -> true
                sharedPostId != null && sharedPostAuthorId != null ->
                    isValidPublicPostId(sharedPostId) && isValidDirectMessageUserId(sharedPostAuthorId) &&
                        text == PUBLIC_POST_SHARE_TEXT
                else -> false
            }

    companion object {
        const val PUBLIC_POST_SHARE_TEXT = "Publicación compartida"
        private val STORED_FIELDS = setOf("senderId", "text", "createdAt")
        private val STORED_SHARE_FIELDS = STORED_FIELDS + setOf("sharedPostId", "sharedPostAuthorId")

        fun normalizeText(text: String): String {
            val normalized = text.trim()
            require(normalized.isNotBlank() &&
                directMessageCharacterCount(normalized) <= DIRECT_MESSAGE_MAX_TEXT_LENGTH
            ) {
                "El mensaje debe tener entre 1 y $DIRECT_MESSAGE_MAX_TEXT_LENGTH caracteres"
            }
            return normalized
        }

        fun preview(text: String): String {
            val normalized = normalizeText(text)
            val count = directMessageCharacterCount(normalized)
            return normalized.substring(0, normalized.offsetByCodePoints(0, minOf(count, DIRECT_MESSAGE_MAX_PREVIEW_LENGTH)))
        }

        fun fromStoredFields(documentId: String, fields: Map<String, Any?>): DirectMessage {
            require(isValidDirectMessageId(documentId) &&
                (fields.keys == STORED_FIELDS || fields.keys == STORED_SHARE_FIELDS)
            ) {
                "El mensaje contiene campos no válidos"
            }
            val message = DirectMessage(
                id = documentId,
                senderId = fields["senderId"] as? String ?: error("El remitente no es válido"),
                text = fields["text"] as? String ?: error("El texto del mensaje no es válido"),
                createdAt = fields["createdAt"] as? Timestamp,
                sharedPostId = if (fields.keys == STORED_SHARE_FIELDS) {
                    fields["sharedPostId"] as? String ?: error("La publicación compartida no es válida")
                } else null,
                sharedPostAuthorId = if (fields.keys == STORED_SHARE_FIELDS) {
                    fields["sharedPostAuthorId"] as? String ?: error("El autor compartido no es válido")
                } else null
            )
            require(isValidDirectMessageUserId(message.senderId) && message.text.isNotBlank() &&
                message.text == message.text.trim() &&
                directMessageCharacterCount(message.text) <= DIRECT_MESSAGE_MAX_TEXT_LENGTH &&
                message.createdAt != null &&
                (if (message.sharedPostId == null && message.sharedPostAuthorId == null) true else
                    message.sharedPostId != null && message.sharedPostAuthorId != null &&
                        isValidPublicPostId(message.sharedPostId) &&
                        isValidDirectMessageUserId(message.sharedPostAuthorId) &&
                        message.text == PUBLIC_POST_SHARE_TEXT)) {
                "El mensaje guardado no es válido"
            }
            return message
        }

        fun toCreateMap(senderId: String, text: String): Map<String, Any> {
            val cleanSenderId = senderId.trim()
            require(isValidDirectMessageUserId(cleanSenderId)) { "La cuenta remitente no es válida" }
            return mapOf(
                "senderId" to cleanSenderId,
                "text" to normalizeText(text),
                "createdAt" to FieldValue.serverTimestamp()
            )
        }

        fun toPublicPostShareCreateMap(senderId: String, postId: String, authorId: String): Map<String, Any> {
            val cleanSenderId = senderId.trim()
            val cleanPostId = postId.trim()
            val cleanAuthorId = authorId.trim()
            require(isValidDirectMessageUserId(cleanSenderId) && isValidPublicPostId(cleanPostId) &&
                isValidDirectMessageUserId(cleanAuthorId)
            ) { "La publicación compartida no es válida" }
            return mapOf(
                "senderId" to cleanSenderId,
                "text" to PUBLIC_POST_SHARE_TEXT,
                "createdAt" to FieldValue.serverTimestamp(),
                "sharedPostId" to cleanPostId,
                "sharedPostAuthorId" to cleanAuthorId
            )
        }
    }
}

data class DirectMessageInboxEntry(
    val conversationId: String,
    val ownerId: String,
    val peerId: String,
    val updatedAt: Timestamp?,
    val lastReadMessageId: String
) {
    fun belongsTo(userId: String): Boolean =
        ownerId == userId && isValidDirectMessageUserId(peerId) && peerId != userId &&
            isValidDirectConversationId(conversationId) &&
            conversationId == directConversationId(userId, peerId) && updatedAt != null &&
            (lastReadMessageId.isEmpty() || isValidDirectMessageId(lastReadMessageId))

    companion object {
        private val REQUIRED_STORED_FIELDS = setOf("conversationId", "ownerId", "peerId", "updatedAt")
        private val ALLOWED_STORED_FIELDS = REQUIRED_STORED_FIELDS + "lastReadMessageId"

        fun fromStoredFields(documentId: String, fields: Map<String, Any?>): DirectMessageInboxEntry {
            require(fields.keys.containsAll(REQUIRED_STORED_FIELDS) &&
                fields.keys.all { it in ALLOWED_STORED_FIELDS }
            ) { "La referencia de mensajes contiene campos no válidos" }
            val lastReadMessageId = if (fields.containsKey("lastReadMessageId")) {
                fields["lastReadMessageId"] as? String
                    ?: error("El último mensaje leído no es válido")
            } else {
                ""
            }
            val entry = DirectMessageInboxEntry(
                conversationId = fields["conversationId"] as? String
                    ?: error("La conversación no es válida"),
                ownerId = fields["ownerId"] as? String ?: error("La cuenta no es válida"),
                peerId = fields["peerId"] as? String ?: error("La otra cuenta no es válida"),
                updatedAt = fields["updatedAt"] as? Timestamp,
                lastReadMessageId = lastReadMessageId
            )
            require(documentId == entry.conversationId && entry.updatedAt != null &&
                entry.belongsTo(entry.ownerId)
            ) { "La referencia de mensajes no es válida" }
            return entry
        }

        fun toCreateMap(
            ownerId: String,
            peerId: String,
            conversationId: String = directConversationId(ownerId, peerId),
            updatedAt: Any = FieldValue.serverTimestamp()
        ): Map<String, Any> {
            require(ownerId != peerId && isValidDirectMessageUserId(ownerId) &&
                isValidDirectMessageUserId(peerId) && conversationId == directConversationId(ownerId, peerId)
            ) { "La referencia de mensajes no es válida" }
            return mapOf(
                "conversationId" to conversationId,
                "ownerId" to ownerId,
                "peerId" to peerId,
                "updatedAt" to updatedAt,
                "lastReadMessageId" to ""
            )
        }

        fun toUpdateMap(): Map<String, Any> = mapOf("updatedAt" to FieldValue.serverTimestamp())

        fun toMarkReadMap(messageId: String): Map<String, Any> {
            require(isValidDirectMessageId(messageId)) { "El mensaje leído no es válido" }
            return mapOf("lastReadMessageId" to messageId)
        }
    }
}

data class DirectMessageInboxConversation(
    val conversation: DirectConversation,
    val hasUnreadMessage: Boolean
) {
    val id: String get() = conversation.id
}

internal fun isValidDirectMessageId(value: String): Boolean =
    value.matches(Regex("^[a-zA-Z0-9_\\-]{20}$"))

internal fun directMessageCharacterCount(text: String): Int =
    text.codePointCount(0, text.length)

private fun isValidDirectMessageName(value: String): Boolean =
    value.matches(Regex("^[a-zA-Z0-9_.-]{2,60}$"))
