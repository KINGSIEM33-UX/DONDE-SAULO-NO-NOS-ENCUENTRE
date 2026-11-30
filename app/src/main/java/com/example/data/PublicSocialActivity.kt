package com.example.data

import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue

/** Activity events are limited to public comments and replies; private likes and follows stay private. */
enum class PublicSocialActivityType(val wireValue: String) {
    COMMENT("COMMENT"),
    REPLY("REPLY");

    companion object {
        fun fromWireValue(value: String): PublicSocialActivityType? = entries.firstOrNull { it.wireValue == value }
    }
}

data class PublicSocialActivity(
    val id: String,
    val schemaVersion: Long,
    val targetId: String,
    val actorId: String,
    val actorName: String,
    val type: PublicSocialActivityType,
    val postAuthorId: String,
    val postId: String,
    val commentId: String,
    val parentCommentId: String,
    val createdAt: Timestamp?,
    val readAt: Timestamp?
) {
    val isUnread: Boolean get() = readAt == null

    fun belongsTo(userId: String): Boolean {
        val cleanUserId = userId.trim()
        val expectedId = runCatching { activityId(type, commentId, parentCommentId) }.getOrNull()
        return isValidSocialActivityUserId(cleanUserId) && targetId == cleanUserId &&
            isValidSocialActivityUserId(actorId) && actorId != targetId &&
            actorName.matches(Regex("^[a-zA-Z0-9_.-]{2,60}$")) &&
            isValidSocialActivityUserId(postAuthorId) && isValidPublicPostId(postId) &&
            isValidPublicPostCommentId(commentId) &&
            (parentCommentId.isEmpty() || isValidPublicPostCommentId(parentCommentId)) &&
            ((type == PublicSocialActivityType.COMMENT && parentCommentId.isEmpty()) ||
                (type == PublicSocialActivityType.REPLY && parentCommentId.isNotEmpty())) &&
            id == expectedId && schemaVersion == SCHEMA_VERSION && createdAt != null &&
            (readAt == null || readAt >= createdAt)
    }

    companion object {
        const val SCHEMA_VERSION = 1L
        const val PAGE_SIZE = 50
        const val COLLECTION = "social_notifications"
        const val ITEMS_SUBCOLLECTION = "items"

        fun activityId(
            type: PublicSocialActivityType,
            commentId: String,
            parentCommentId: String = ""
        ): String = when (type) {
            PublicSocialActivityType.COMMENT -> "public_activity_comment_$commentId"
            PublicSocialActivityType.REPLY -> "public_activity_reply_${parentCommentId}_$commentId"
        }

        fun toCreateMap(
            targetId: String,
            actorId: String,
            actorName: String,
            type: PublicSocialActivityType,
            postAuthorId: String,
            postId: String,
            commentId: String,
            parentCommentId: String = ""
        ): Map<String, Any?> {
            val cleanCommentId = commentId.trim()
            val cleanParentCommentId = parentCommentId.trim()
            val event = PublicSocialActivity(
                id = activityId(type, cleanCommentId, cleanParentCommentId),
                schemaVersion = SCHEMA_VERSION,
                targetId = targetId.trim(),
                actorId = actorId.trim(),
                actorName = actorName.trim(),
                type = type,
                postAuthorId = postAuthorId.trim(),
                postId = postId.trim(),
                commentId = cleanCommentId,
                parentCommentId = cleanParentCommentId,
                createdAt = Timestamp.now(),
                readAt = null
            )
            require(event.belongsTo(event.targetId)) { "La actividad social no es válida" }
            return mapOf(
                "schemaVersion" to SCHEMA_VERSION,
                "targetId" to event.targetId,
                "actorId" to event.actorId,
                "actorName" to event.actorName,
                "type" to event.type.wireValue,
                "postAuthorId" to event.postAuthorId,
                "postId" to event.postId,
                "commentId" to event.commentId,
                "parentCommentId" to event.parentCommentId,
                "createdAt" to FieldValue.serverTimestamp(),
                "readAt" to null
            )
        }

        fun fromStoredFields(documentId: String, fields: Map<String, Any?>): PublicSocialActivity {
            val expectedFields = setOf(
                "schemaVersion", "targetId", "actorId", "actorName", "type", "postAuthorId",
                "postId", "commentId", "parentCommentId", "createdAt", "readAt"
            )
            require(fields.keys == expectedFields) { "La actividad social contiene campos no válidos" }
            val readAtValue = fields["readAt"]
            require(readAtValue == null || readAtValue is Timestamp) { "La fecha de lectura no es válida" }
            val activity = PublicSocialActivity(
                id = documentId,
                schemaVersion = (fields["schemaVersion"] as? Number)?.toLong()
                    ?: error("La versión de actividad no es válida"),
                targetId = fields["targetId"] as? String ?: error("La cuenta de destino no es válida"),
                actorId = fields["actorId"] as? String ?: error("La cuenta autora no es válida"),
                actorName = fields["actorName"] as? String ?: error("El nombre público no es válido"),
                type = PublicSocialActivityType.fromWireValue(fields["type"] as? String ?: "")
                    ?: error("El tipo de actividad no es válido"),
                postAuthorId = fields["postAuthorId"] as? String
                    ?: error("El autor de la publicación no es válido"),
                postId = fields["postId"] as? String ?: error("La publicación no es válida"),
                commentId = fields["commentId"] as? String ?: error("El comentario no es válido"),
                parentCommentId = fields["parentCommentId"] as? String
                    ?: error("El comentario de origen no es válido"),
                createdAt = fields["createdAt"] as? Timestamp,
                readAt = readAtValue as? Timestamp
            )
            require(activity.belongsTo(activity.targetId)) { "La actividad social guardada no es válida" }
            return activity
        }
    }
}

enum class PublicSocialActivityStatus { SIGNED_OUT, LOADING, READY, ERROR }

data class PublicSocialActivityState(
    val status: PublicSocialActivityStatus = PublicSocialActivityStatus.SIGNED_OUT,
    val items: List<PublicSocialActivity> = emptyList(),
    val busyIds: Set<String> = emptySet(),
    val message: String? = null
) {
    val unreadCount: Int get() = items.count { it.isUnread }
}

private fun isValidSocialActivityUserId(value: String): Boolean =
    value.matches(Regex("^[a-zA-Z0-9_\\-]{1,128}$"))
