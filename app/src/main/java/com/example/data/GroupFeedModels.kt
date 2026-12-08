package com.example.data

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@IgnoreExtraProperties
data class GroupPost(
    @DocumentId val id: String = "",
    val authorId: String = "",
    val authorName: String = "",
    val groupId: String = "",
    val groupGenerationId: String = "",
    val text: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun belongsToGeneration(expectedGroupId: String, expectedGenerationId: String): Boolean =
        expectedGroupId.isNotBlank() &&
            expectedGenerationId.matches(Regex("^[a-f0-9]{32}$")) &&
            groupId == expectedGroupId &&
            groupGenerationId == expectedGenerationId

    fun toCreateMap(uid: String): Map<String, Any> {
        require(uid.isNotBlank()) { "El usuario autenticado es obligatorio" }
        val cleanGroupId = groupId.trim().take(128)
        require(cleanGroupId.isNotBlank()) { "El grupo activo es obligatorio" }
        val cleanGenerationId = groupGenerationId.trim()
        require(cleanGenerationId.matches(Regex("^[a-f0-9]{32}$"))) {
            "La generación actual del grupo debe tener 32 caracteres hexadecimales"
        }
        val cleanText = text.trim().take(2000)
        require(cleanText.isNotBlank()) { "La publicación no puede estar vacía" }
        return mapOf(
            "authorId" to uid,
            "authorName" to authorName.trim().take(80).ifBlank { "Miembro" },
            "groupId" to cleanGroupId,
            "groupGenerationId" to cleanGenerationId,
            "text" to cleanText,
            "createdAt" to (createdAt ?: FieldValue.serverTimestamp()),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    fun toEditUpdateMap(
        authenticatedUid: String,
        expectedPostId: String,
        expectedGroupId: String,
        expectedGenerationId: String,
        replacementText: String
    ): Map<String, Any> {
        val uid = authenticatedUid.trim()
        val cleanText = replacementText.trim()
        require(uid.isNotBlank() && authorId == uid) { "Solo puedes editar tus propias publicaciones" }
        require(id == expectedPostId && belongsToGeneration(expectedGroupId, expectedGenerationId)) {
            "La publicación ya no pertenece al grupo activo"
        }
        require(createdAt != null && updatedAt != null && authorName.isNotBlank() && authorName.length <= 80) {
            "La publicación no es válida para editar"
        }
        require(text.isNotBlank() && text.length <= 2000) { "La publicación original no es válida" }
        require(cleanText.isNotBlank() && cleanText.length <= 2000) {
            "El texto debe tener entre 1 y 2000 caracteres"
        }
        return mapOf(
            "text" to cleanText,
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }
}

@IgnoreExtraProperties
data class GroupPostReaction(
    @DocumentId val id: String = "",
    val userId: String = "",
    val postId: String = "",
    val groupId: String = "",
    val groupGenerationId: String = "",
    val type: String = LIKE,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun matchesOwnerAndPost(
        expectedUserId: String,
        expectedPostId: String,
        expectedGroupId: String,
        expectedGenerationId: String
    ): Boolean = expectedUserId.isNotBlank() &&
        expectedPostId.isNotBlank() &&
        expectedGroupId.isNotBlank() &&
        expectedGenerationId.matches(Regex("^[a-f0-9]{32}$")) &&
        id == expectedUserId &&
        userId == expectedUserId &&
        postId == expectedPostId &&
        groupId == expectedGroupId &&
        groupGenerationId == expectedGenerationId &&
        type == LIKE

    fun toCreateMap(
        authenticatedUid: String,
        postId: String,
        groupId: String,
        generationId: String
    ): Map<String, Any> {
        val uid = authenticatedUid.trim()
        val cleanPostId = postId.trim()
        val cleanGroupId = groupId.trim()
        val cleanGenerationId = generationId.trim()
        require(uid.isNotBlank()) { "El usuario autenticado es obligatorio" }
        require(cleanPostId.isNotBlank() && cleanPostId.length <= 128 && '/' !in cleanPostId) {
            "La publicación no es válida"
        }
        require(cleanGroupId.isNotBlank() && cleanGroupId.length <= 128 && '/' !in cleanGroupId) {
            "El grupo activo es obligatorio"
        }
        require(cleanGenerationId.matches(Regex("^[a-f0-9]{32}$"))) {
            "La generación actual del grupo no es válida"
        }
        return mapOf(
            "userId" to uid,
            "postId" to cleanPostId,
            "groupId" to cleanGroupId,
            "groupGenerationId" to cleanGenerationId,
            "type" to LIKE,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    companion object {
        const val LIKE = "LIKE"
    }
}

@IgnoreExtraProperties
data class GroupPostComment(
    @DocumentId val id: String = "",
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val postId: String = "",
    val groupId: String = "",
    val groupGenerationId: String = "",
    val authorId: String = "",
    val authorName: String = "",
    val text: String = "",
    val parentCommentId: String = "",
    val isDeleted: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun belongsToConversation(
        expectedPostId: String,
        expectedGroupId: String,
        expectedGenerationId: String,
        expectedParentCommentId: String
    ): Boolean = id.isNotBlank() &&
        schemaVersion == CURRENT_SCHEMA_VERSION &&
        postId == expectedPostId &&
        groupId == expectedGroupId &&
        groupGenerationId == expectedGenerationId &&
        parentCommentId == expectedParentCommentId

    fun toCreateMap(
        authenticatedUid: String,
        authenticatedDisplayName: String,
        expectedPostId: String,
        expectedGroupId: String,
        expectedGenerationId: String,
        replyToCommentId: String,
        commentText: String
    ): Map<String, Any> {
        val uid = authenticatedUid.trim()
        val cleanAuthorName = authenticatedDisplayName.trim().take(80).ifBlank { "Miembro" }
        val cleanPostId = expectedPostId.trim()
        val cleanGroupId = expectedGroupId.trim()
        val cleanGenerationId = expectedGenerationId.trim()
        val cleanParentId = replyToCommentId.trim()
        val cleanText = commentText.trim().take(GroupPostCommentsPaging.MAX_TEXT_LENGTH)
        require(uid.isNotBlank() && uid.length <= 128) { "El usuario autenticado no es válido" }
        require(cleanPostId.matches(SOCIAL_DOCUMENT_ID_REGEX)) { "La publicación no es válida" }
        require(cleanGroupId.matches(SOCIAL_DOCUMENT_ID_REGEX)) { "El grupo activo no es válido" }
        require(cleanGenerationId.matches(Regex("^[a-f0-9]{32}$"))) {
            "La generación actual del grupo no es válida"
        }
        require(cleanParentId.isEmpty() || cleanParentId.matches(SOCIAL_DOCUMENT_ID_REGEX)) {
            "El comentario al que respondes no es válido"
        }
        require(cleanText.isNotBlank()) { "El comentario no puede estar vacío" }
        return mapOf(
            "schemaVersion" to CURRENT_SCHEMA_VERSION,
            "postId" to cleanPostId,
            "groupId" to cleanGroupId,
            "groupGenerationId" to cleanGenerationId,
            "authorId" to uid,
            "authorName" to cleanAuthorName,
            "text" to cleanText,
            "parentCommentId" to cleanParentId,
            "isDeleted" to false,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        private val SOCIAL_DOCUMENT_ID_REGEX = Regex("^[a-zA-Z0-9_\\-]{1,128}$")
    }
}

/** A transient pagination boundary that cannot be reused by another user or group generation. */
class GroupPostCursor internal constructor(
    internal val userId: String,
    internal val groupId: String,
    internal val generationId: String,
    internal val pageSize: Int,
    internal val lastDocument: DocumentSnapshot
)

data class GroupPostsPage(
    val posts: List<GroupPost>,
    val nextCursor: GroupPostCursor?,
    val hasMore: Boolean
)

/** A comment cursor is scoped to one authenticated conversation and its group generation. */
class GroupPostCommentCursor internal constructor(
    internal val userId: String,
    internal val postId: String,
    internal val groupId: String,
    internal val generationId: String,
    internal val parentCommentId: String,
    internal val pageSize: Int,
    internal val lastDocument: DocumentSnapshot
)

data class GroupPostCommentsPage(
    val comments: List<GroupPostComment>,
    val nextCursor: GroupPostCommentCursor?,
    val hasMore: Boolean
)

internal fun mergeGroupPostPages(
    recentPosts: List<GroupPost>,
    olderPosts: List<GroupPost>
): List<GroupPost> {
    val uniqueById = linkedMapOf<String, GroupPost>()
    (recentPosts + olderPosts).forEach { post ->
        if (post.id.isNotBlank()) uniqueById.putIfAbsent(post.id, post)
    }
    return uniqueById.values.sortedWith(
        compareByDescending<GroupPost> { it.createdAt?.seconds ?: Long.MIN_VALUE }
            .thenByDescending { it.createdAt?.nanoseconds ?: 0 }
            .thenByDescending { it.id }
    )
}

internal fun mergeGroupPostCommentPages(
    recentComments: List<GroupPostComment>,
    olderComments: List<GroupPostComment>
): List<GroupPostComment> {
    val uniqueById = linkedMapOf<String, GroupPostComment>()
    (recentComments + olderComments).forEach { comment ->
        if (comment.id.isNotBlank()) uniqueById.putIfAbsent(comment.id, comment)
    }
    return uniqueById.values.sortedWith(
        compareByDescending<GroupPostComment> { it.createdAt?.seconds ?: Long.MIN_VALUE }
            .thenByDescending { it.createdAt?.nanoseconds ?: 0 }
            .thenByDescending { it.id }
    )
}

internal fun GroupMember.belongsToActiveGroup(userId: String, group: SocialGroup): Boolean =
    userId.isNotBlank() &&
        this.userId == userId &&
        group.id.isNotBlank() &&
        group.generationId.matches(Regex("^[a-f0-9]{32}$")) &&
        groupId == group.id &&
        groupGenerationId == group.generationId

enum class GroupFeedStatus { SIGNED_OUT, LOADING, READY, EMPTY, ERROR }

enum class GroupPostLikeStatus { LOADING, READY, ERROR }

enum class GroupPostCommentsStatus { LOADING, READY, ERROR }

data class GroupFeedState(
    val status: GroupFeedStatus = GroupFeedStatus.SIGNED_OUT,
    val posts: List<GroupPost> = emptyList(),
    val message: String? = null,
    val isPublishing: Boolean = false,
    val deletingPostIds: Set<String> = emptySet(),
    val actionMessage: String? = null,
    val publishSuccessToken: Long = 0L,
    val publishSuccessGroupId: String? = null,
    val hasMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    val loadMoreMessage: String? = null,
    val hasNewerPosts: Boolean = false,
    val postLikeStates: Map<String, GroupPostLikeState> = emptyMap()
)

data class GroupPostEditState(
    val postId: String? = null,
    val groupId: String? = null,
    val groupGenerationId: String? = null,
    val originalText: String = "",
    val draft: String = "",
    val isSaving: Boolean = false,
    val message: String? = null,
    val sessionGeneration: Long = 0L
) {
    val isOpen: Boolean
        get() = postId != null && groupId != null && groupGenerationId != null
}

data class GroupPostLikeState(
    val status: GroupPostLikeStatus = GroupPostLikeStatus.LOADING,
    val isLiked: Boolean = false,
    val isSaving: Boolean = false,
    val message: String? = null
)

data class GroupPostCommentsState(
    val status: GroupPostCommentsStatus = GroupPostCommentsStatus.LOADING,
    val parentComment: GroupPostComment? = null,
    val comments: List<GroupPostComment> = emptyList(),
    val nextCursor: GroupPostCommentCursor? = null,
    val hasMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    val isPublishing: Boolean = false,
    val deletingCommentIds: Set<String> = emptySet(),
    val draft: String = "",
    val editingCommentId: String? = null,
    val editingDraft: String = "",
    val isSavingEdit: Boolean = false,
    val message: String? = null,
    val publishSuccessToken: Long = 0L
)

object GroupFeedPaging {
    const val PAGE_SIZE = 20
    const val MAX_QUERY_SIZE = PAGE_SIZE + 1
}

object GroupPostCommentsPaging {
    const val PAGE_SIZE = 20
    const val MAX_QUERY_SIZE = PAGE_SIZE + 1
    const val MAX_TEXT_LENGTH = 1000
}
