package com.example.data

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue

/** Recipient-private events. Likes and follows are never exposed through public counters or lists. */
enum class PublicSocialActivityType(val wireValue: String) {
    COMMENT("COMMENT"),
    REPLY("REPLY"),
    FOLLOW("FOLLOW"),
    LIKE("LIKE");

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
        val validTarget = isValidSocialActivityUserId(cleanUserId) && targetId == cleanUserId
        val validActor = isValidSocialActivityUserId(actorId) && actorId != targetId
        val validPostAuthor = isValidSocialActivityUserId(postAuthorId)
        val validName = actorName.matches(Regex("^[a-zA-Z0-9_.-]{2,60}$"))
        val validTargetDetails = when (type) {
            PublicSocialActivityType.COMMENT ->
                isValidPublicPostId(postId) && isValidPublicPostCommentId(commentId) &&
                    parentCommentId.isEmpty() && postAuthorId == targetId &&
                    id == activityId(type, commentId)
            PublicSocialActivityType.REPLY ->
                isValidPublicPostId(postId) && isValidPublicPostCommentId(commentId) &&
                    isValidPublicPostCommentId(parentCommentId) &&
                    id == activityId(type, commentId, parentCommentId)
            PublicSocialActivityType.FOLLOW ->
                postAuthorId == targetId && postId.isEmpty() && commentId.isEmpty() &&
                    parentCommentId.isEmpty() && isValidInteractionActivityId(type, id)
            PublicSocialActivityType.LIKE ->
                postAuthorId == targetId && isValidPublicPostId(postId) && commentId.isEmpty() &&
                    parentCommentId.isEmpty() && isValidInteractionActivityId(type, id)
        }
        return validTarget && validActor && validPostAuthor && validName && validTargetDetails &&
            schemaVersion == SCHEMA_VERSION && createdAt != null &&
            (readAt == null || readAt >= createdAt)
    }

    companion object {
        const val SCHEMA_VERSION = 1L
        const val PAGE_SIZE = 50
        const val COLLECTION = "social_notifications"
        const val ITEMS_SUBCOLLECTION = "items"
        const val PRIVATE_ACTOR_NAME = "alguien"

        fun activityId(
            type: PublicSocialActivityType,
            commentId: String,
            parentCommentId: String = ""
        ): String = when (type) {
            PublicSocialActivityType.COMMENT -> "public_activity_comment_$commentId"
            PublicSocialActivityType.REPLY -> "public_activity_reply_${parentCommentId}_$commentId"
            else -> error("Los eventos de interacción necesitan un nonce único")
        }

        fun interactionActivityId(type: PublicSocialActivityType, nonce: String): String {
            require(type == PublicSocialActivityType.FOLLOW || type == PublicSocialActivityType.LIKE) {
                "El tipo de actividad no es una interacción"
            }
            val cleanNonce = nonce.trim()
            require(cleanNonce.matches(Regex("^[a-f0-9]{32}$"))) { "El identificador de evento no es válido" }
            return when (type) {
                PublicSocialActivityType.FOLLOW -> "public_activity_follow_$cleanNonce"
                PublicSocialActivityType.LIKE -> "public_activity_like_$cleanNonce"
                else -> error("El tipo de actividad no es una interacción")
            }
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
            return createMap(event)
        }

        fun toInteractionCreateMap(
            activityId: String,
            targetId: String,
            actorId: String,
            actorName: String,
            type: PublicSocialActivityType,
            postAuthorId: String,
            postId: String = ""
        ): Map<String, Any?> {
            val event = PublicSocialActivity(
                id = activityId.trim(),
                schemaVersion = SCHEMA_VERSION,
                targetId = targetId.trim(),
                actorId = actorId.trim(),
                actorName = actorName.trim(),
                type = type,
                postAuthorId = postAuthorId.trim(),
                postId = postId.trim(),
                commentId = "",
                parentCommentId = "",
                createdAt = Timestamp.now(),
                readAt = null
            )
            require(event.belongsTo(event.targetId)) { "La actividad social no es válida" }
            return createMap(event)
        }

        private fun createMap(event: PublicSocialActivity): Map<String, Any?> = mapOf(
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

data class PublicSocialActivityDedupe(
    val id: String,
    val schemaVersion: Long,
    val actorId: String,
    val type: PublicSocialActivityType,
    val targetId: String,
    val postId: String,
    val activityId: String,
    val createdAt: Timestamp?
) {
    fun belongsTo(userId: String, eventKey: String): Boolean {
        val cleanUserId = userId.trim()
        val cleanEventKey = eventKey.trim()
        val isValidActor = isValidSocialActivityUserId(cleanUserId) && actorId == cleanUserId
        val isValidTarget = isValidSocialActivityUserId(targetId) && targetId != actorId
        val validKey = when (type) {
            PublicSocialActivityType.FOLLOW -> postId.isEmpty() && cleanEventKey == "follow_$targetId"
            PublicSocialActivityType.LIKE -> isValidPublicPostId(postId) && cleanEventKey == "like_$postId"
            else -> false
        }
        return id == cleanEventKey && isValidActor && isValidTarget && validKey &&
            schemaVersion == SCHEMA_VERSION && isValidInteractionActivityId(type, activityId) && createdAt != null
    }

    companion object {
        const val SCHEMA_VERSION = 1L
        const val COLLECTION = "social_activity_dedupes"
        const val EVENTS_SUBCOLLECTION = "events"

        fun eventKey(type: PublicSocialActivityType, targetId: String, postId: String = ""): String = when (type) {
            PublicSocialActivityType.FOLLOW -> "follow_${targetId.trim()}"
            PublicSocialActivityType.LIKE -> "like_${postId.trim()}"
            else -> error("El tipo de actividad no requiere deduplicación")
        }

        fun toCreateMap(
            actorId: String,
            type: PublicSocialActivityType,
            targetId: String,
            postId: String = "",
            activityId: String
        ): Map<String, Any> {
            val event = PublicSocialActivityDedupe(
                id = eventKey(type, targetId, postId),
                schemaVersion = SCHEMA_VERSION,
                actorId = actorId.trim(),
                type = type,
                targetId = targetId.trim(),
                postId = postId.trim(),
                activityId = activityId.trim(),
                createdAt = Timestamp.now()
            )
            require(event.belongsTo(event.actorId, event.id)) { "La deduplicación de actividad no es válida" }
            return mapOf(
                "schemaVersion" to SCHEMA_VERSION,
                "actorId" to event.actorId,
                "type" to event.type.wireValue,
                "targetId" to event.targetId,
                "postId" to event.postId,
                "activityId" to event.activityId,
                "createdAt" to FieldValue.serverTimestamp()
            )
        }

        fun fromStoredFields(documentId: String, fields: Map<String, Any?>): PublicSocialActivityDedupe {
            val expectedFields = setOf("schemaVersion", "actorId", "type", "targetId", "postId", "activityId", "createdAt")
            require(fields.keys == expectedFields) { "La deduplicación contiene campos no válidos" }
            val event = PublicSocialActivityDedupe(
                id = documentId,
                schemaVersion = (fields["schemaVersion"] as? Number)?.toLong()
                    ?: error("La versión de deduplicación no es válida"),
                actorId = fields["actorId"] as? String ?: error("La cuenta autora no es válida"),
                type = PublicSocialActivityType.fromWireValue(fields["type"] as? String ?: "")
                    ?: error("El tipo de deduplicación no es válido"),
                targetId = fields["targetId"] as? String ?: error("La cuenta de destino no es válida"),
                postId = fields["postId"] as? String ?: error("La publicación no es válida"),
                activityId = fields["activityId"] as? String ?: error("El evento vinculado no es válido"),
                createdAt = fields["createdAt"] as? Timestamp
            )
            require(event.belongsTo(event.actorId, documentId)) { "La deduplicación guardada no es válida" }
            return event
        }
    }
}

class PublicSocialActivityCursor internal constructor(
    internal val userId: String,
    internal val pageSize: Int,
    internal val lastDocument: DocumentSnapshot
)

data class PublicSocialActivityPage(
    val items: List<PublicSocialActivity>,
    val nextCursor: PublicSocialActivityCursor?,
    val hasMore: Boolean
)

internal fun mergePublicSocialActivityPages(
    recentItems: List<PublicSocialActivity>,
    olderItems: List<PublicSocialActivity>
): List<PublicSocialActivity> {
    val uniqueById = linkedMapOf<String, PublicSocialActivity>()
    (olderItems + recentItems).forEach { activity ->
        if (activity.id.isNotBlank()) uniqueById[activity.id] = activity
    }
    return uniqueById.values.sortedWith(
        compareByDescending<PublicSocialActivity> { it.createdAt?.seconds ?: Long.MIN_VALUE }
            .thenByDescending { it.createdAt?.nanoseconds ?: 0 }
            .thenBy { it.id }
    )
}

internal fun preserveShiftedOutPublicSocialActivity(
    previousRecentItems: List<PublicSocialActivity>,
    newRecentItems: List<PublicSocialActivity>,
    previousOlderItems: List<PublicSocialActivity>
): List<PublicSocialActivity> {
    val newRecentIds = newRecentItems.mapTo(mutableSetOf()) { it.id }
    val shiftedOut = previousRecentItems.filterNot { it.id in newRecentIds }
    return mergePublicSocialActivityPages(shiftedOut, previousOlderItems)
}

enum class PublicSocialActivityStatus { SIGNED_OUT, LOADING, READY, ERROR }

data class PublicSocialActivityState(
    val status: PublicSocialActivityStatus = PublicSocialActivityStatus.SIGNED_OUT,
    val items: List<PublicSocialActivity> = emptyList(),
    val nextCursor: PublicSocialActivityCursor? = null,
    val hasMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    val isMarkingLoadedRead: Boolean = false,
    val busyIds: Set<String> = emptySet(),
    val message: String? = null,
    val locallyReadIds: Set<String> = emptySet()
) {
    fun isUnread(activity: PublicSocialActivity): Boolean =
        activity.isUnread && activity.id !in locallyReadIds

    val unreadCount: Int get() = items.count(::isUnread)
}

data class PublicSocialActivityReadBatchProgress(
    val readIds: Set<String>,
    val failure: Throwable? = null
)

internal fun loadedUnreadPublicSocialActivityIds(
    state: PublicSocialActivityState,
    userId: String
): List<String> = state.items.asSequence()
    .filter { state.isUnread(it) && it.belongsTo(userId) }
    .map { it.id }
    .distinct()
    .toList()

private fun isValidSocialActivityUserId(value: String): Boolean =
    value.matches(Regex("^[a-zA-Z0-9_\\-]{1,128}$"))

private fun isValidInteractionActivityId(type: PublicSocialActivityType, value: String): Boolean = when (type) {
    PublicSocialActivityType.FOLLOW -> value.matches(Regex("^public_activity_follow_[a-f0-9]{32}$"))
    PublicSocialActivityType.LIKE -> value.matches(Regex("^public_activity_like_[a-f0-9]{32}$"))
    else -> false
}
